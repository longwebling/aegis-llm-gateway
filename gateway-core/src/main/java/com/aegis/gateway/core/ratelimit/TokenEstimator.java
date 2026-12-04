package com.aegis.gateway.core.ratelimit;

import com.aegis.gateway.common.dto.ChatCompletionRequest;
import com.aegis.gateway.common.dto.ChatMessage;
import com.knuddels.jtokkit.Encodings;
import com.knuddels.jtokkit.api.Encoding;
import com.knuddels.jtokkit.api.EncodingRegistry;
import com.knuddels.jtokkit.api.EncodingType;
import org.springframework.stereotype.Component;

/**
 * 基于 jtokkit (cl100k_base) 的本地快速 Token 估算器，用于请求前预扣 TPM。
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
}
