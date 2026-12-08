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
 * 流式输出滑动窗口 PII 脱敏器（核心面试亮点）：
 * 解决手机号、身份证、API Key 在 SSE 流式吐字时被拆分到多个 Chunk 导致逐块正则漏检的问题。
 *
 * 原理：
 * - 维护一个固定长度的尾缓冲窗口（默认 24 字符，覆盖手机号 11 位与身份证 18 位）；
 * - 每次收到新 Chunk 文本后拼接到窗口末尾，先对整个窗口执行 PII 脱敏；
 * - 仅释放超出窗口长度的安全前缀，保留尾部窗口等待后续字符拼接；
 * - 收到 finish_reason 或 [DONE] 时 flush 剩余缓冲并输出。
 */
public class StreamingPiiRedactor {

    private static final int DEFAULT_WINDOW_SIZE = 24;

    private final GuardrailService guardrailService;
    private final ObjectMapper objectMapper;
    private final int windowSize;

    private final StringBuilder buffer = new StringBuilder();
    private final AtomicReference<ObjectNode> lastTemplateChunk = new AtomicReference<>();

    public StreamingPiiRedactor(GuardrailService guardrailService, ObjectMapper objectMapper) {
        this(guardrailService, objectMapper, DEFAULT_WINDOW_SIZE);
    }

    public StreamingPiiRedactor(GuardrailService guardrailService, ObjectMapper objectMapper, int windowSize) {
        this.guardrailService = guardrailService;
        this.objectMapper = objectMapper;
        this.windowSize = windowSize;
    }

    public Flux<ServerSentEvent<String>> apply(Flux<ServerSentEvent<String>> upstream) {
        return upstream.concatMapIterable(this::processEvent);
    }

    private List<ServerSentEvent<String>> processEvent(ServerSentEvent<String> event) {
        String data = event.data();
        if (data == null || data.isBlank()) {
            return List.of(event);
        }

        // 结束标志：先 flush 尾部缓冲再转发 [DONE]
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

            // 若遇到 finish_reason 且没有新内容，先 flush 再放行尾帧
            if (finishReason != null && !finishReason.isEmpty() && (contentNode.isMissingNode() || contentNode.isNull())) {
                List<ServerSentEvent<String>> out = new ArrayList<>();
                flushRemainingInto(out);
                out.add(event);
                return out;
            }

            if (contentNode.isTextual()) {
                lastTemplateChunk.set(objNode.deepCopy());
                buffer.append(contentNode.asText());

                // 对当前整个窗口做一次脱敏
                String redacted = guardrailService.redactPii(buffer.toString());
                buffer.setLength(0);
                buffer.append(redacted);

                if (buffer.length() <= windowSize) {
                    // 仍在安全窗口内，暂不释放，等待后续字符拼合
                    return List.of();
                }

                int emitLen = buffer.length() - windowSize;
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
            out.add(buildChunkEvent(template.deepCopy(), finalSafe));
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
