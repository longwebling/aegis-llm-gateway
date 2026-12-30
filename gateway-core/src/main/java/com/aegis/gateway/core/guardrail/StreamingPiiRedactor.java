package com.aegis.gateway.core.guardrail;

import com.aegis.gateway.common.constant.GatewayConstants;
import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import org.springframework.http.codec.ServerSentEvent;
import reactor.core.publisher.Flux;

import java.util.List;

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
    // 至少容纳完整身份证号，也覆盖手机号和 sk- 加 12 位密钥的识别长度。
    private static final int MIN_HOLD_SIZE = 18;
    private static final List<String> CHUNK_IDENTIFIERS = List.of(
            "id", "object", "created", "model", "system_fingerprint", "service_tier");

    private final GuardrailService guardrailService;
    private final ObjectMapper objectMapper;
    private final int windowSize;
    private final int maxHoldSize;

    private static final class StreamState {
        String pending = "";
        boolean skippingKey;
        ObjectNode template;
    }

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
        this.maxHoldSize = Math.max(MIN_HOLD_SIZE, Math.max(this.windowSize, maxHoldSize));
    }

    public Flux<ServerSentEvent<String>> apply(Flux<ServerSentEvent<String>> upstream) {
        return Flux.defer(() -> {
            StreamState state = new StreamState();
            return upstream.concatMapIterable(event -> processEvent(state, event));
        });
    }

    private List<ServerSentEvent<String>> processEvent(StreamState state, ServerSentEvent<String> event) {
        String data = event.data();
        if (data == null || data.isBlank()) {
            return List.of(event);
        }
        if (GatewayConstants.SSE_DONE.equals(data.trim())) {
            return flushBefore(state, event);
        }

        JsonNode root;
        try {
            root = objectMapper.readTree(data);
        } catch (JsonProcessingException e) {
            return List.of(event);
        }
        if (!(root instanceof ObjectNode chunk) || !(root.path("choices").path(0) instanceof ObjectNode choice)) {
            return List.of(event);
        }

        boolean finished = !choice.path("finish_reason").asText("").isEmpty();
        if (!(choice.path("delta") instanceof ObjectNode delta)
                || !delta.path("content").isTextual() || delta.path("content").asText().isEmpty()) {
            return finished ? flushBefore(state, event) : List.of(event);
        }

        String safe = redactContent(state, delta.path("content").asText(), finished);
        if (!state.pending.isEmpty()) {
            state.template = contentTemplate(chunk, choice);
        }
        if (!safe.isEmpty() || finished) {
            // 正文与 finish_reason 同帧时，即便这一帧全是密钥续段也必须保留结束原因。
            delta.put("content", safe);
        } else {
            // 只暂扣正文，role、工具、推理等增量按原顺序立即透传一次。
            delta.remove("content");
            if (delta.isEmpty() && !choice.hasNonNull("logprobs") && !chunk.hasNonNull("usage")
                    && chunk.path("choices").size() == 1) {
                return List.of();
            }
        }
        return List.of(serialize(chunk, event));
    }

    private String redactContent(StreamState state, String content, boolean finished) {
        if (state.skippingKey) {
            content = guardrailService.skipApiKeyContinuation(content);
            if (content.isEmpty() && !finished) {
                return "";
            }
            state.skippingKey = false;
        }

        String text = state.pending + content;
        if (finished) {
            state.pending = "";
            return guardrailService.redactPii(text);
        }

        // 到达上限时先将仍在延伸的密钥替换为一个占位符。后续只记状态，直到密钥字符结束。
        if (text.length() > maxHoldSize) {
            var masked = guardrailService.maskOpenApiKey(text);
            state.skippingKey = masked.isPresent();
            text = masked.orElse(text);
        }

        var settled = guardrailService.redactSettledPii(text);
        if (settled.text().length() - settled.holdIndex() > maxHoldSize) {
            settled = guardrailService.redactOverflow(settled.text());
        }
        text = settled.text();
        int emitLen = Math.max(0, Math.min(text.length() - windowSize, settled.holdIndex()));
        // 以完整码点为界，避免两个独立编码的 SSE 帧各带半个 UTF-16 代理对。
        if (emitLen > 0 && Character.isSurrogatePair(text.charAt(emitLen - 1), text.charAt(emitLen))) {
            emitLen++;
        }
        state.pending = text.substring(emitLen);
        return text.substring(0, emitLen);
    }

    private ObjectNode contentTemplate(ObjectNode chunk, ObjectNode choice) {
        ObjectNode template = objectMapper.createObjectNode();
        for (String field : CHUNK_IDENTIFIERS) {
            if (chunk.has(field)) {
                template.set(field, chunk.get(field));
            }
        }
        ObjectNode tail = template.putArray("choices").addObject();
        if (choice.has("index")) {
            tail.set("index", choice.get("index"));
        }
        tail.putObject("delta");
        return template;
    }

    private List<ServerSentEvent<String>> flushBefore(StreamState state, ServerSentEvent<String> event) {
        state.skippingKey = false;
        if (state.pending.isEmpty()) {
            return List.of(event);
        }
        state.template.withObject("/choices/0/delta").put("content", guardrailService.redactPii(state.pending));
        state.pending = "";
        return List.of(serialize(state.template, null), event);
    }

    private ServerSentEvent<String> serialize(ObjectNode chunk, ServerSentEvent<String> original) {
        try {
            var builder = ServerSentEvent.builder(objectMapper.writeValueAsString(chunk));
            if (original != null) {
                builder.id(original.id()).event(original.event()).comment(original.comment()).retry(original.retry());
            }
            return builder.build();
        } catch (JsonProcessingException e) {
            throw new IllegalStateException("Failed to serialize redacted SSE chunk", e);
        }
    }
}
