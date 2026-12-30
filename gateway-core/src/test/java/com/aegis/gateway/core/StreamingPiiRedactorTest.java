package com.aegis.gateway.core;

import com.aegis.gateway.core.guardrail.GuardrailService;
import com.aegis.gateway.core.guardrail.StreamingPiiRedactor;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import org.junit.jupiter.api.Test;
import org.springframework.http.codec.ServerSentEvent;
import reactor.core.publisher.Flux;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Collectors;

import static org.junit.jupiter.api.Assertions.assertEquals;

class StreamingPiiRedactorTest {
    private static final ObjectMapper JSON = new ObjectMapper();
    private final StreamingPiiRedactor redactor = new StreamingPiiRedactor(new GuardrailService(), JSON);

    @Test
    void tinyHoldLimitCannotReleasePartialKeysIdCardsOrPhones() throws IOException {
        var tiny = new StreamingPiiRedactor(new GuardrailService(), JSON, 4, 8);
        String message = "sk-" + "x".repeat(90) + " 130102199901011234 13812345678";
        String[] frames = message.chars().mapToObj(c -> text(Character.toString(c))).toArray(String[]::new);
        assertEquals("sk-****REDACTED**** 130102********1234 138****5678", content(redact(tiny, frames)));
    }

    @Test
    void forcedAdvanceKeepsPhoneShapedPrefixOfLongerKey() throws IOException {
        String prefix = "a".repeat(114) + ".";
        var chunks = redact(text(prefix + "sk-13812345678"), text("xyz" + "q".repeat(128)), text(".后续"));
        assertEquals(prefix + "sk-****REDACTED****.后续", content(chunks));
    }

    @Test
    void overlongKeyStopsAtFirstDelimiterEvenInFinalDelta() throws IOException {
        var chunks = redact(
                text("密钥 sk-" + "a".repeat(125) + "-"),
                text("_9-x".repeat(70)),
                """
                {"choices":[{"delta":{"content":"end.后续 13812345678"},"finish_reason":"length"}],
                 "usage":{"total_tokens":42}}""");

        assertEquals("密钥 sk-****REDACTED****.后续 138****5678", content(chunks));
        assertEquals("length", chunks.getLast().at("/choices/0/finish_reason").asText());
        assertEquals(42, chunks.getLast().at("/usage/total_tokens").asInt());
    }

    @Test
    void mixedDeltasKeepTheirOrderWhilePhoneIsBuffered() throws IOException {
        var chunks = redact("""
                {"choices":[{"delta":{"role":"assistant","content":"138","reasoning_content":"一",
                  "tool_calls":[{"index":0,"id":"call_1"}]}}]}""", """
                {"choices":[{"delta":{"content":"12345678","reasoning_content":"二",
                  "tool_calls":[{"index":1,"id":"call_2"}]}}]}""");

        assertEquals("138****5678", content(chunks));
        assertEquals(List.of("一", "二"), chunks.stream().map(n -> n.at("/choices/0/delta/reasoning_content"))
                .filter(JsonNode::isTextual).map(JsonNode::asText).toList());
        assertEquals(List.of("call_1", "call_2"), chunks.stream().map(n -> n.at("/choices/0/delta/tool_calls/0/id"))
                .filter(JsonNode::isTextual).map(JsonNode::asText).toList());
        assertEquals("assistant", chunks.getFirst().at("/choices/0/delta/role").asText());
    }

    @Test
    void syntheticTailKeepsIdentifiersWithoutRepeatingUsageOrLogprobs() throws IOException {
        var chunks = redact("""
                {"id":"chat-1","model":"m","choices":[{"index":0,"delta":{"content":"%s"},"logprobs":{}}],
                 "usage":{"total_tokens":8}}""".formatted("文".repeat(30)));

        assertEquals(1, chunks.stream().filter(n -> n.has("usage")).count());
        assertEquals(1, chunks.stream().filter(n -> n.at("/choices/0").has("logprobs")).count());
        assertEquals("chat-1", chunks.getLast().path("id").asText());
        assertEquals("m", chunks.getLast().path("model").asText());
        assertEquals(0, chunks.getLast().at("/choices/0/index").asInt(-1));
        assertEquals("文".repeat(30), content(chunks));
    }

    @Test
    void emojiAtWindowBoundarySurvivesPerEventUtf8Encoding() throws IOException {
        String message = "文😀" + "字".repeat(23);
        assertEquals(message, content(redact(text(message))));
    }

    private static String text(String content) {
        return """
                {"choices":[{"delta":{"content":"%s"}}]}""".formatted(content);
    }

    private List<JsonNode> redact(String... frames) throws IOException {
        return redact(redactor, frames);
    }

    private static List<JsonNode> redact(StreamingPiiRedactor redactor, String... frames) throws IOException {
        var upstream = Flux.fromArray(frames).concatWithValues("[DONE]").map(s -> ServerSentEvent.builder(s).build());
        var result = new ArrayList<JsonNode>();
        for (var event : redactor.apply(upstream).toIterable()) {
            if (!"[DONE]".equals(event.data())) {
                result.add(JSON.readTree(event.data().getBytes(StandardCharsets.UTF_8)));
            }
        }
        return result;
    }

    private static String content(List<JsonNode> chunks) {
        return chunks.stream().map(n -> n.at("/choices/0/delta/content").asText("")).collect(Collectors.joining());
    }
}
