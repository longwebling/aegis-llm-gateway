package com.aegis.gateway.core.guardrail;

import com.aegis.gateway.common.constant.GatewayConstants;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.springframework.http.codec.ServerSentEvent;
import reactor.core.publisher.Flux;

import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.atomic.AtomicReference;

/**
 * 流式输出滑动窗口 PII 脱敏器（含「右边界封口判定」状态机）：
 * 1. 解决手机号、身份证、API Key、邮箱在 SSE 流式吐字时被拆分到多个 Chunk 导致逐块正则漏检的问题；
 * 2. 通过右边界封口判定（Right-Boundary Settling），防止 13/14/15 开头的 18 位身份证在前 11 位刚抵达缓冲区末尾时
 *    被误判为手机号提前替换（导致后 7 位泄露），同时防止变长 sk- 密钥与多级域名邮箱被提前截断；
 * 3. 通过 maxHoldSize（默认 128 字符）限制单次最大滞留长度，保证任何极端无分隔符长串下内存严格 O(1)。
 */
public class StreamingPiiRedactor {

    private static final int DEFAULT_WINDOW_SIZE = 24;
    private static final int DEFAULT_MAX_HOLD_SIZE = 128;

    private final GuardrailService guardrailService;
    private final ObjectMapper objectMapper;
    private final int windowSize;
    private final int maxHoldSize;

    private final StringBuilder buffer = new StringBuilder();
    private final AtomicReference<ObjectNode> lastTemplateChunk = new AtomicReference<>();

    public StreamingPiiRedactor(GuardrailService guardrailService, ObjectMapper objectMapper) {
        this(guardrailService, objectMapper, DEFAULT_WINDOW_SIZE, DEFAULT_MAX_HOLD_SIZE);
    }

    public StreamingPiiRedactor(GuardrailService guardrailService, ObjectMapper objectMapper, int windowSize) {
        this(guardrailService, objectMapper, windowSize, Math.max(DEFAULT_MAX_HOLD_SIZE, windowSize * 2));
    }

    public StreamingPiiRedactor(GuardrailService guardrailService,
                                ObjectMapper objectMapper,
                                int windowSize,
                                int maxHoldSize) {
        this.guardrailService = guardrailService;
        this.objectMapper = objectMapper;
        this.windowSize = Math.max(1, windowSize);
        this.maxHoldSize = Math.max(this.windowSize, maxHoldSize);
    }

    public Flux<ServerSentEvent<String>> apply(Flux<ServerSentEvent<String>> upstream) {
        return upstream.concatMapIterable(this::processEvent);
    }

    private List<ServerSentEvent<String>> processEvent(ServerSentEvent<String> event) {
        String data = event.data();
        if (data == null || data.isBlank()) {
            return List.of(event);
        }

        // 结束标志：先全量 flush 尾部缓冲再转发 [DONE]
        if (GatewayConstants.SSE_DONE.equals(data.trim())) {
            List<ServerSentEvent<String>> out = new ArrayList<>();
            flushRemainingInto(out);
            out.add(event);
            return out;
        }

        try {
            JsonNode root = objectMapper.readTree(data);
            if (!(root instanceof ObjectNode objNode)) {
                return List.of(event);
            }

            JsonNode choices = objNode.path("choices");
            if (!choices.isArray() || choices.isEmpty()) {
                return List.of(event);
            }

            JsonNode firstChoice = choices.get(0);
            JsonNode delta = firstChoice.path("delta");
            JsonNode contentNode = delta.path("content");
            String finishReason = firstChoice.path("finish_reason").asText(null);

            // 若遇到 finish_reason 且没有新内容，先全量 flush 再放行尾帧
            if (finishReason != null && !finishReason.isEmpty() && contentNode.asText("").isEmpty()) {
                List<ServerSentEvent<String>> out = new ArrayList<>();
                flushRemainingInto(out);
                out.add(event);
                return out;
            }

            if (contentNode.isTextual() && !contentNode.asText().isEmpty()) {
                // 最后一帧同时含正文和结束原因时，只替换正文，保留原始结束原因。
                if (finishReason != null && !finishReason.isEmpty()) {
                    String safe = guardrailService.redactPii(buffer.append(contentNode.asText()).toString());
                    buffer.setLength(0);
                    return List.of(buildChunkEvent(objNode, safe));
                }
                lastTemplateChunk.set(objNode.deepCopy());
                buffer.append(contentNode.asText());

                // 仅对右边界已封口的完整命中执行脱敏，未决尾部冻结在 buffer 内等待后续 Chunk
                GuardrailService.SettledRedactionResult settled = guardrailService.redactSettledPii(buffer.toString());
                buffer.setLength(0);
                buffer.append(settled.text());

                int windowLimit = buffer.length() - windowSize;
                int emitLen = Math.min(windowLimit, settled.holdIndex());

                // O(1) 内存上界兜底：极端超长连续无分隔符串超过 maxHoldSize 时强制推进并做一次兜底脱敏
                if (buffer.length() - Math.max(0, emitLen) > maxHoldSize) {
                    String forced = guardrailService.redactPii(buffer.toString());
                    buffer.setLength(0);
                    buffer.append(forced);
                    emitLen = Math.max(0, buffer.length() - windowSize);
                }

                if (emitLen <= 0) {
                    return List.of();
                }

                String safePrefix = buffer.substring(0, emitLen);
                buffer.delete(0, emitLen);

                return List.of(buildChunkEvent(objNode, safePrefix));
            }

            return List.of(event);
        } catch (Exception e) {
            return List.of(event);
        }
    }

    private void flushRemainingInto(List<ServerSentEvent<String>> out) {
        if (buffer.isEmpty()) {
            return;
        }
        String finalSafe = guardrailService.redactPii(buffer.toString());
        buffer.setLength(0);

        ObjectNode template = lastTemplateChunk.get();
        if (template != null && !finalSafe.isEmpty()) {
            ObjectNode copy = template.deepCopy();
            ObjectNode firstChoice = (ObjectNode) copy.path("choices").get(0);
            firstChoice.remove("finish_reason");
            out.add(buildChunkEvent(copy, finalSafe));
        }
    }

    private ServerSentEvent<String> buildChunkEvent(ObjectNode chunkNode, String content) {
        ObjectNode firstChoice = (ObjectNode) chunkNode.path("choices").get(0);
        ObjectNode delta = (ObjectNode) firstChoice.path("delta");
        delta.put("content", content);
        try {
            return ServerSentEvent.<String>builder()
                    .data(objectMapper.writeValueAsString(chunkNode))
                    .build();
        } catch (Exception e) {
            throw new IllegalStateException("Failed to serialize redacted SSE chunk", e);
        }
    }
}
