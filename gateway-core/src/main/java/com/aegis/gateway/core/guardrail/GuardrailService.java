package com.aegis.gateway.core.guardrail;

import com.aegis.gateway.common.dto.ChatCompletionRequest;
import com.aegis.gateway.common.dto.ChatMessage;
import com.aegis.gateway.common.exception.GatewayException;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.function.Function;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 安全护栏服务：
 * 1. 输入侧：Prompt 注入拦截 + PII（身份证、手机号、API Key、邮箱）脱敏；
 * 2. 输出流式侧：提供「右边界封口判定（Right-Boundary Settling）」分段脱敏能力，
 *    防止 13/14/15 开头 18 位身份证在前 11 位到达窗口右边界时被误判为手机号，或变长密钥/邮箱提前截断泄露。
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

    // 18位身份证号 -> 前6后4保留（优先级高于11位手机号，防止前缀重叠误伤）
    private static final Pattern ID_CARD_PATTERN = Pattern.compile("(?<!\\d)([1-9]\\d{5})(\\d{8})(\\d{3}[0-9Xx])(?!\\d)");

    // 中国大陆手机号：1[3-9]xxxxxxxxx -> 138****5678
    private static final Pattern PHONE_PATTERN = Pattern.compile("(?<!\\d)(1[3-9]\\d)(\\d{4})(\\d{4})(?!\\d)");

    // 常见大模型/平台密钥 sk-xxxx -> sk-****REDACTED****
    private static final Pattern API_KEY_PATTERN = Pattern.compile("\\b(sk-[a-zA-Z0-9_-]{12,})\\b");

    // 邮箱脱敏
    private static final Pattern EMAIL_PATTERN = Pattern.compile("([a-zA-Z0-9._%+-]{2})[a-zA-Z0-9._%+-]*(@[a-zA-Z0-9.-]+\\.[a-zA-Z]{2,})");

    // 邮箱右边界悬空连接符（例如刚流式输出到 "alice@company.com."，等待后续 "cn"）
    private static final Pattern DANGLING_DOMAIN_TAIL = Pattern.compile("^[.-][a-zA-Z0-9.-]*$");

    // 缓冲区最右端尚未完结的疑似敏感词前缀（未满18位的连续数字、未满长度的 sk- 前缀或潜在邮箱串）
    private static final Pattern TRAILING_CANDIDATE_PREFIX = Pattern.compile("[a-zA-Z0-9._%+-]+(@[a-zA-Z0-9.-]*)?$");

    private enum RuleType {
        ID_CARD(ID_CARD_PATTERN, m -> m.group(1) + "********" + m.group(3)),
        PHONE(PHONE_PATTERN, m -> m.group(1) + "****" + m.group(3)),
        API_KEY(API_KEY_PATTERN, m -> "sk-****REDACTED****"),
        EMAIL(EMAIL_PATTERN, m -> m.group(1) + "***" + m.group(2));

        final Pattern pattern;
        final Function<Matcher, String> replacer;

        RuleType(Pattern pattern, Function<Matcher, String> replacer) {
            this.pattern = pattern;
            this.replacer = replacer;
        }
    }

    public record SettledRedactionResult(String text, int holdIndex) {
    }

    private record MatchSpan(int start, int end, RuleType rule, String replacement) {
    }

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

    /**
     * 全量文本脱敏（用于非流式请求、输入侧脱敏以及流式结束 [DONE] 时的最终 flush）。
     * 严格遵循长模式（18位身份证）优先于短模式（11位手机号）。
     */
    public String redactPii(String text) {
        if (text == null || text.isEmpty()) {
            return text;
        }
        String result = ID_CARD_PATTERN.matcher(text).replaceAll("$1********$3");
        result = PHONE_PATTERN.matcher(result).replaceAll("$1****$3");
        result = API_KEY_PATTERN.matcher(result).replaceAll("sk-****REDACTED****");

        Matcher emailMatcher = EMAIL_PATTERN.matcher(result);
        StringBuilder sb = new StringBuilder();
        while (emailMatcher.find()) {
            emailMatcher.appendReplacement(sb, Matcher.quoteReplacement(emailMatcher.group(1) + "***" + emailMatcher.group(2)));
        }
        emailMatcher.appendTail(sb);
        return sb.toString();
    }

    /**
     * 流式中间态脱敏（右边界封口判定）：
     * 仅对右边界已确认完结（end < text.length() 且非悬空域名连接符）的匹配执行原地脱敏；
     * 任何紧贴缓冲区末尾的未决匹配或疑似敏感词前缀均保持原样不替换，并返回其在结果串中的冻结起点 holdIndex。
     */
    public SettledRedactionResult redactSettledPii(String text) {
        if (text == null || text.isEmpty()) {
            return new SettledRedactionResult("", 0);
        }

        List<MatchSpan> accepted = collectNonOverlappingMatches(text);

        StringBuilder rebuilt = new StringBuilder(text.length());
        int cursor = 0;
        int earliestUnsettledInRebuilt = -1;

        for (MatchSpan span : accepted) {
            rebuilt.append(text, cursor, span.start());
            if (isRightBoundarySettled(span, text)) {
                rebuilt.append(span.replacement());
            } else {
                if (earliestUnsettledInRebuilt < 0) {
                    earliestUnsettledInRebuilt = rebuilt.length();
                }
                rebuilt.append(text, span.start(), span.end());
            }
            cursor = span.end();
        }
        rebuilt.append(text, cursor, text.length());

        String out = rebuilt.toString();
        int holdIndex = earliestUnsettledInRebuilt >= 0 ? earliestUnsettledInRebuilt : out.length();

        Matcher tailMatcher = TRAILING_CANDIDATE_PREFIX.matcher(out);
        if (tailMatcher.find()) {
            holdIndex = Math.min(holdIndex, tailMatcher.start());
        }

        return new SettledRedactionResult(out, holdIndex);
    }

    private List<MatchSpan> collectNonOverlappingMatches(String text) {
        List<MatchSpan> accepted = new ArrayList<>();
        for (RuleType rule : RuleType.values()) {
            Matcher matcher = rule.pattern.matcher(text);
            while (matcher.find()) {
                int s = matcher.start();
                int e = matcher.end();
                if (!overlapsAny(accepted, s, e)) {
                    accepted.add(new MatchSpan(s, e, rule, rule.replacer.apply(matcher)));
                }
            }
        }
        accepted.sort(Comparator.comparingInt(MatchSpan::start));
        return accepted;
    }

    private boolean overlapsAny(List<MatchSpan> spans, int start, int end) {
        for (MatchSpan existing : spans) {
            if (start < existing.end() && end > existing.start()) {
                return true;
            }
        }
        return false;
    }

    private boolean isRightBoundarySettled(MatchSpan span, String fullText) {
        if (span.end() >= fullText.length()) {
            return false;
        }
        if (span.rule() == RuleType.EMAIL) {
            String tail = fullText.substring(span.end());
            return !DANGLING_DOMAIN_TAIL.matcher(tail).matches();
        }
        return true;
    }
}
