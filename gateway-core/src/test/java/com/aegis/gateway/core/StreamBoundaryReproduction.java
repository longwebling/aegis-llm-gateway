package com.aegis.gateway.core;

import com.aegis.gateway.core.guardrail.GuardrailService;
import com.aegis.gateway.core.guardrail.StreamingPiiRedactor;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.http.codec.ServerSentEvent;
import reactor.core.publisher.Flux;

import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;

/** 检查缓冲区拆分、合并和强制推进后，客户端能否还原正确的增量。 */
class StreamBoundaryReproduction {
    private static final ObjectMapper JSON = new ObjectMapper();

    private static List<JsonNode> deltas(Map<String, ?> first, Map<String, ?> second) throws IOException {
        var data = Flux.just(first, second)
                .map(delta -> JSON.valueToTree(Map.of("choices", List.of(Map.of("delta", delta)))))
                .map(chunk -> ServerSentEvent.builder(chunk.toString()).build())
                .concatWithValues(ServerSentEvent.builder("[DONE]").build());
        var out = new ArrayList<JsonNode>();
        for (var event : new StreamingPiiRedactor(new GuardrailService(), JSON).apply(data).toIterable()) {
            if (!"[DONE]".equals(event.data())) {
                out.add(JSON.readTree(event.data()).at("/choices/0/delta"));
            }
        }
        return out;
    }

    private static String content(List<JsonNode> deltas) {
        return deltas.stream().map(d -> d.path("content").asText("")).collect(Collectors.joining());
    }

    @Test
    void splitPhoneShouldBeRedacted() throws IOException {
        assertEquals("电话 138****5678", content(deltas(Map.of("content", "电话 138"), Map.of("content", "12345678"))));
    }

    @Test
    void longSyntheticKeyShouldStayRedactedPastTheHoldLimit() throws IOException {
        var frames = deltas(Map.of("content", "sk-" + "a".repeat(126)), Map.of("content", "bbbbbbbbbbbb。"));
        assertEquals("sk-****REDACTED****。", content(frames));
    }

    @Test
    void aShortMixedDeltaShouldKeepItsToolCallWhenTheNextFrameReplacesTheTemplate() throws IOException {
        var call = Map.of("index", 0, "id", "call_1", "function", Map.of("name", "lookup", "arguments", "{}"));
        var frames = deltas(Map.of("content", "查", "tool_calls", List.of(call)), Map.of("content", "询"));
        assertEquals("查询", content(frames));
        assertEquals(List.of("call_1"), frames.stream().filter(d -> d.has("tool_calls"))
                .map(d -> d.at("/tool_calls/0/id").asText()).toList());
    }

    @Test
    void flushingTheTailShouldNotRepeatReasoning() throws IOException {
        String text = "文".repeat(25);
        var frames = deltas(Map.of("role", "assistant"), Map.of("content", text, "reasoning_content", "思考"));
        assertEquals(text, content(frames));
        assertEquals("思考", frames.stream().map(d -> d.path("reasoning_content").asText("")).collect(Collectors.joining()));
    }
}
