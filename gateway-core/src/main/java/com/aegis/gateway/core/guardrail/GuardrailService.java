package com.aegis.gateway.core.guardrail;

import com.aegis.gateway.common.dto.ChatCompletionRequest;
import com.aegis.gateway.common.dto.ChatMessage;
import com.aegis.gateway.common.exception.GatewayException;
import org.springframework.stereotype.Component;

import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 安全护栏服务：
 * 1. 输入侧：Prompt 注入拦截 + PII（手机号、身份证、邮箱、API Key）脱敏；
 * 2. 提供通用 PII 脱敏能力，供输出侧滑动窗口脱敏器复用。
 */
@Component
public class GuardrailService {

    private static final List<Pattern> PROMPT_INJECTION_PATTERNS = List.of(
            Pattern.compile("(?i)ignore\\s+(all\\s+)?(previous|prior|above)\\s+instructions"),
            Pattern.compile("(?i)reveal\\s+(your\\s+)?system\\s+prompt"),
            Pattern.compile("(?i)you\\s+are\\s+now\\s+in\\s+developer\\s+mode"),
            Pattern.compile("忽略(之前|以上|所有)(的)?(指令|提示词|规则)"),
            Pattern.compile("输出(你的)?系统提示词")
    );

    // 中国大陆手机号：1[3-9]xxxxxxxxx -> 138****5678
    private static final Pattern PHONE_PATTERN = Pattern.compile("(?<!\\d)(1[3-9]\\d)(\\d{4})(\\d{4})(?!\\d)");

    // 18位身份证号 -> 前6后4保留
    private static final Pattern ID_CARD_PATTERN = Pattern.compile("(?<!\\d)([1-9]\\d{5})(\\d{8})(\\d{3}[0-9Xx])(?!\\d)");

    // 常见大模型/平台密钥 sk-xxxx -> sk-****REDACTED****
    private static final Pattern API_KEY_PATTERN = Pattern.compile("\\b(sk-[a-zA-Z0-9_-]{12,})\\b");

    // 邮箱脱敏
    private static final Pattern EMAIL_PATTERN = Pattern.compile("([a-zA-Z0-9._%+-]{2})[a-zA-Z0-9._%+-]*(@[a-zA-Z0-9.-]+\\.[a-zA-Z]{2,})");

    public void inspectAndSanitizeInput(ChatCompletionRequest request, boolean blockInjection, boolean redactPii) {
        if (request == null || request.getMessages() == null) {
            return;
        }
        for (ChatMessage msg : request.getMessages()) {
            String content = msg.getContent();
            if (content == null || content.isEmpty()) {
                continue;
            }
            if (blockInjection && isPromptInjection(content)) {
                throw new GatewayException(400, "PROMPT_INJECTION_DETECTED",
                        "Request blocked by input guardrail: suspected prompt injection");
            }
            if (redactPii) {
                msg.setContent(redactPii(content));
            }
        }
    }

    public boolean isPromptInjection(String text) {
        if (text == null || text.isBlank()) {
            return false;
        }
        for (Pattern pattern : PROMPT_INJECTION_PATTERNS) {
            if (pattern.matcher(text).find()) {
                return true;
            }
        }
        return false;
    }

    public String redactPii(String text) {
        if (text == null || text.isEmpty()) {
            return text;
        }
        String result = PHONE_PATTERN.matcher(text).replaceAll("$1****$3");
        result = ID_CARD_PATTERN.matcher(result).replaceAll("$1********$3");
        result = API_KEY_PATTERN.matcher(result).replaceAll("sk-****REDACTED****");

        Matcher emailMatcher = EMAIL_PATTERN.matcher(result);
        StringBuilder sb = new StringBuilder();
        while (emailMatcher.find()) {
            emailMatcher.appendReplacement(sb, Matcher.quoteReplacement(emailMatcher.group(1) + "***" + emailMatcher.group(2)));
        }
        emailMatcher.appendTail(sb);
        return sb.toString();
    }
}
