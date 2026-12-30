package com.aegis.gateway.core.guardrail;

import com.aegis.gateway.common.dto.ChatCompletionRequest;
import com.aegis.gateway.common.dto.ChatMessage;
import com.aegis.gateway.common.exception.GatewayException;
import org.springframework.stereotype.Component;

import java.util.ArrayList;
import java.util.Comparator;
import java.util.List;
import java.util.Optional;
import java.util.function.Function;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * 安全护栏服务：
 * 1. 全量/静态与流式共用同一套「复合容器优先（API_KEY > EMAIL > ID_CARD > PHONE）」单遍非重叠扫描器，
 *    杜绝密钥或邮箱内部嵌套的手机/身份证子串被抢先改写引发密钥泄露或错乱脱敏；
 * 2. 流式中间态采用「整词元（Whole-Token）右边界封口判定」，仅当匹配末尾之后出现非 ASCII 词元分隔符
 *    （空格、标点、中文、换行等）时才原地替换，防止 "13812345678@"、"user.138...dev" 等未完结词元被提前破坏。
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

    // 常见大模型/平台密钥 sk-xxxx -> sk-****REDACTED****
    private static final String API_KEY_CHAR = "[a-zA-Z0-9_-]";
    private static final String API_KEY = "\\bsk-" + API_KEY_CHAR + "{12,}";
    private static final String MASKED_API_KEY = "sk-****REDACTED****";
    private static final Pattern API_KEY_PATTERN = Pattern.compile(API_KEY + "\\b");
    private static final Pattern OPEN_API_KEY = Pattern.compile(API_KEY + "\\z");
    private static final Pattern API_KEY_CONTINUATION = Pattern.compile(API_KEY_CHAR + "+");

    // 强制推进时也要等 sk- 后的第 12 个字符或身份证第 18 位，避免嵌套手机号先被替换。
    private static final Pattern PARTIAL_KEY_OR_NUMBER = Pattern.compile(
            "(?:\\b(?:s|sk|sk-" + API_KEY_CHAR + "{0,11})|(?<!\\d)[1-9]\\d{0,17})\\z");

    // 邮箱脱敏
    private static final Pattern EMAIL_PATTERN = Pattern.compile("([a-zA-Z0-9._%+-]{2})[a-zA-Z0-9._%+-]*(@[a-zA-Z0-9.-]+\\.[a-zA-Z]{2,})");

    // 18位身份证号 -> 前6后4保留（优先级高于11位手机号）
    private static final Pattern ID_CARD_PATTERN = Pattern.compile("(?<!\\d)([1-9]\\d{5})(\\d{8})(\\d{3}[0-9Xx])(?!\\d)");

    // 中国大陆手机号：1[3-9]xxxxxxxxx -> 138****5678
    private static final Pattern PHONE_PATTERN = Pattern.compile("(?<!\\d)(1[3-9]\\d)(\\d{4})(\\d{4})(?!\\d)");

    // 整词元连续 ASCII 字符集：只要匹配末尾到缓冲区右边界全属该字符集，说明词元尚未遇到真正分隔符
    private static final Pattern TOKEN_TAIL_PATTERN = Pattern.compile("^[a-zA-Z0-9._%+@-]*$");

    // 缓冲区最右端尚未遇到分隔符的疑似敏感词前缀（数字/密钥/邮箱统一词元边界）
    private static final Pattern TRAILING_CANDIDATE_PREFIX = Pattern.compile("[a-zA-Z0-9._%+@-]+$");

    /**
     * 严格遵循「复合容器优先 → 长基础类型优先」：
     * API_KEY > EMAIL > ID_CARD (18位) > PHONE (11位)。
     */
    private enum RuleType {
        API_KEY(API_KEY_PATTERN, m -> MASKED_API_KEY),
        EMAIL(EMAIL_PATTERN, m -> m.group(1) + "***" + m.group(2)),
        ID_CARD(ID_CARD_PATTERN, m -> m.group(1) + "********" + m.group(3)),
        PHONE(PHONE_PATTERN, m -> m.group(1) + "****" + m.group(3));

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

    // 超过滞留上限时，分片末尾的 '-' 也可能是密钥的一部分，不能当作单词边界放行。
    Optional<String> maskOpenApiKey(String text) {
        Matcher key = OPEN_API_KEY.matcher(text);
        return key.find() ? Optional.of(text.substring(0, key.start()) + MASKED_API_KEY) : Optional.empty();
    }

    String skipApiKeyContinuation(String text) {
        Matcher continuation = API_KEY_CONTINUATION.matcher(text);
        return continuation.lookingAt() ? text.substring(continuation.end()) : text;
    }

    SettledRedactionResult redactOverflow(String text) {
        Matcher partial = PARTIAL_KEY_OR_NUMBER.matcher(text);
        int split = partial.find() ? partial.start() : text.length();
        String safe = redactPii(text.substring(0, split));
        return new SettledRedactionResult(safe + text.substring(split), safe.length());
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
     * 全量文本脱敏（用于输入护栏、非流式响应及流式 [DONE] 最终 flush）：
     * 与流式共用单遍非重叠扫描器（API_KEY > EMAIL > ID_CARD > PHONE），避免串行替换互相破坏。
     */
    public String redactPii(String text) {
        if (text == null || text.isEmpty()) {
            return text;
        }
        List<MatchSpan> accepted = collectNonOverlappingMatches(text);
        if (accepted.isEmpty()) {
            return text;
        }

        StringBuilder rebuilt = new StringBuilder(text.length());
        int cursor = 0;
        for (MatchSpan span : accepted) {
            rebuilt.append(text, cursor, span.start());
            rebuilt.append(span.replacement());
            cursor = span.end();
        }
        rebuilt.append(text, cursor, text.length());
        return rebuilt.toString();
    }

    /**
     * 流式中间态脱敏（整词元右边界封口判定）：
     * 仅对右边界之后已出现非词元分隔符的完整命中执行原地脱敏；
     * 紧贴缓冲区末尾的未决匹配或未封口词元保持原样不替换，并返回其在结果串中的冻结起点 holdIndex。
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
        String tail = fullText.substring(span.end());
        return !TOKEN_TAIL_PATTERN.matcher(tail).matches();
    }
}
