package com.aegis.gateway.core.ratelimit;

import com.aegis.gateway.common.dto.ChatCompletionRequest;
import com.aegis.gateway.common.dto.ChatMessage;
import com.aegis.gateway.common.dto.EmbeddingRequest;
import com.knuddels.jtokkit.Encodings;
import com.knuddels.jtokkit.api.Encoding;
import com.knuddels.jtokkit.api.EncodingRegistry;
import com.knuddels.jtokkit.api.EncodingType;
import org.springframework.stereotype.Component;

import java.util.Collection;

/**
 * 基于 jtokkit (cl100k_base) 的本地快速 Token 估算器，用于请求前预扣 TPM（支持 Chat、Tool Calling 及 Embeddings）。
 */
@Component
public class TokenEstimator {

    private final Encoding encoding;

    public TokenEstimator() {
        EncodingRegistry registry = Encodings.newDefaultEncodingRegistry();
        this.encoding = registry.getEncoding(EncodingType.CL100K_BASE);
    }

    public int estimatePromptTokens(ChatCompletionRequest request) {
        if (request == null || request.getMessages() == null) {
            return 0;
        }
        int total = 3; // reply priming overhead
        for (ChatMessage msg : request.getMessages()) {
            total += 4; // per-message framing overhead
            if (msg.getRole() != null) {
                total += encoding.countTokensOrdinary(msg.getRole());
            }
            if (msg.getContent() != null) {
                total += encoding.countTokensOrdinary(msg.getContent());
            }
            if (msg.getToolCalls() != null && !msg.getToolCalls().isEmpty()) {
                total += encoding.countTokensOrdinary(msg.getToolCalls().toString());
            }
        }
        if (request.hasTools()) {
            total += encoding.countTokensOrdinary(request.getTools().toString());
        }
        return total;
    }

    public int estimateTextTokens(String text) {
        if (text == null || text.isEmpty()) {
            return 0;
        }
        return encoding.countTokensOrdinary(text);
    }

    public int estimateTotalPreDeductTokens(ChatCompletionRequest request, int defaultCompletionEstimate) {
        int promptTokens = estimatePromptTokens(request);
        int completionEstimate = request.getMaxTokens() != null && request.getMaxTokens() > 0
                ? Math.min(request.getMaxTokens(), 4096)
                : defaultCompletionEstimate;
        return promptTokens + completionEstimate;
    }

    public int estimateEmbeddingTokens(EmbeddingRequest request) {
        if (request == null || request.getInput() == null) {
            return 1;
        }
        Object input = request.getInput();
        int total = 0;
        if (input instanceof String s) {
            total = estimateTextTokens(s);
        } else if (input instanceof Collection<?> col) {
            for (Object item : col) {
                if (item != null) {
                    total += estimateTextTokens(item.toString());
                }
            }
        } else {
            total = estimateTextTokens(input.toString());
        }
        return Math.max(1, total);
    }
}
