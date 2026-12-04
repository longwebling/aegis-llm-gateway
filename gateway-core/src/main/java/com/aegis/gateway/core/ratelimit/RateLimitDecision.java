package com.aegis.gateway.core.ratelimit;

public record RateLimitDecision(
        boolean allowed,
        String reason,
        long remainingRpm,
        long remainingTpm
) {
    public static RateLimitDecision ok(long remainingRpm, long remainingTpm) {
        return new RateLimitDecision(true, "OK", remainingRpm, remainingTpm);
    }

    public static RateLimitDecision rejected(String reason, long remainingRpm, long remainingTpm) {
        return new RateLimitDecision(false, reason, remainingRpm, remainingTpm);
    }
}
