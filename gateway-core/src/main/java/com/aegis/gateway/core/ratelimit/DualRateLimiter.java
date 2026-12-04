package com.aegis.gateway.core.ratelimit;

import com.aegis.gateway.core.config.GatewayProperties;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.ObjectProvider;
import org.springframework.core.io.ClassPathResource;
import org.springframework.data.redis.core.ReactiveStringRedisTemplate;
import org.springframework.data.redis.core.script.DefaultRedisScript;
import org.springframework.stereotype.Component;
import reactor.core.publisher.Mono;

import java.time.Duration;
import java.util.List;
import java.util.concurrent.ConcurrentHashMap;

/**
 * RPM + TPM 双维度令牌桶限流器：
 * - 生产模式：通过 ReactiveStringRedisTemplate 原子执行 Lua 脚本（预扣 + 结束异步校准）
 * - 降级/本地单测模式：支持切换或自动降级至内存双令牌桶，保证无 Redis 依赖时可本地验证
 */
@Slf4j
@Component
public class DualRateLimiter {

    private final GatewayProperties gatewayProperties;
    private final ReactiveStringRedisTemplate redisTemplate;
    private final DefaultRedisScript<List> acquireScript;
    private final DefaultRedisScript<Long> reconcileScript;

    private final ConcurrentHashMap<Long, LocalBucket> localBuckets = new ConcurrentHashMap<>();

    public DualRateLimiter(GatewayProperties gatewayProperties,
                           ObjectProvider<ReactiveStringRedisTemplate> redisTemplateProvider) {
        this.gatewayProperties = gatewayProperties;
        this.redisTemplate = redisTemplateProvider.getIfAvailable();

        this.acquireScript = new DefaultRedisScript<>();
        this.acquireScript.setLocation(new ClassPathResource("lua/rpm_tpm_rate_limit.lua"));
        this.acquireScript.setResultType(List.class);

        this.reconcileScript = new DefaultRedisScript<>();
        this.reconcileScript.setLocation(new ClassPathResource("lua/tpm_reconcile.lua"));
        this.reconcileScript.setResultType(Long.class);
    }

    public Mono<RateLimitDecision> tryAcquire(GatewayProperties.TenantConfig tenant, int estimatedTokens) {
        if (!gatewayProperties.getRateLimit().isEnabled()) {
            return Mono.just(RateLimitDecision.ok(tenant.getRpmLimit(), tenant.getTpmLimit()));
        }

        boolean useRedis = "redis".equalsIgnoreCase(gatewayProperties.getRateLimit().getMode())
                && redisTemplate != null;

        if (!useRedis) {
            return Mono.fromSupplier(() -> acquireLocal(tenant, estimatedTokens));
        }

        String rpmKey = "aegis:rl:rpm:" + tenant.getTenantId();
        String tpmKey = "aegis:rl:tpm:" + tenant.getTenantId();
        String nowMs = String.valueOf(System.currentTimeMillis());

        return redisTemplate.execute(
                        acquireScript,
                        List.of(rpmKey, tpmKey),
                        List.of(
                                String.valueOf(tenant.getRpmLimit()),
                                String.valueOf(tenant.getTpmLimit()),
                                String.valueOf(estimatedTokens),
                                nowMs
                        ))
                .next()
                .timeout(Duration.ofMillis(500))
                .map(this::parseRedisDecision)
                .onErrorResume(ex -> {
                    if (gatewayProperties.getRateLimit().isFallbackToMemoryOnError()) {
                        log.warn("Redis rate limiter unavailable ({}), falling back to in-memory bucket", ex.getMessage());
                        return Mono.fromSupplier(() -> acquireLocal(tenant, estimatedTokens));
                    }
                    return Mono.error(ex);
                });
    }

    /**
     * 响应完成后执行 TPM 真实校准（delta = 预估 - 真实；正数返还，负数补扣）。
     */
    public Mono<Void> reconcileTpm(GatewayProperties.TenantConfig tenant, int estimatedTokens, int actualTokens) {
        if (!gatewayProperties.getRateLimit().isEnabled() || actualTokens <= 0) {
            return Mono.empty();
        }
        int delta = estimatedTokens - actualTokens;
        if (delta == 0) {
            return Mono.empty();
        }

        boolean useRedis = "redis".equalsIgnoreCase(gatewayProperties.getRateLimit().getMode())
                && redisTemplate != null;

        if (!useRedis) {
            reconcileLocal(tenant, delta);
            return Mono.empty();
        }

        String tpmKey = "aegis:rl:tpm:" + tenant.getTenantId();
        return redisTemplate.execute(
                        reconcileScript,
                        List.of(tpmKey),
                        List.of(
                                String.valueOf(tenant.getTpmLimit()),
                                String.valueOf(delta),
                                String.valueOf(System.currentTimeMillis())
                        ))
                .next()
                .timeout(Duration.ofMillis(500))
                .doOnNext(rem -> log.debug("Reconciled TPM for tenant {}: delta={}, remaining={}",
                        tenant.getTenantId(), delta, rem))
                .onErrorResume(ex -> {
                    if (gatewayProperties.getRateLimit().isFallbackToMemoryOnError()) {
                        reconcileLocal(tenant, delta);
                    }
                    return Mono.empty();
                })
                .then();
    }

    private RateLimitDecision parseRedisDecision(List<?> result) {
        long allowed = ((Number) result.get(0)).longValue();
        long reasonCode = ((Number) result.get(1)).longValue();
        long remRpm = ((Number) result.get(2)).longValue();
        long remTpm = ((Number) result.get(3)).longValue();
        if (allowed == 1L) {
            return RateLimitDecision.ok(remRpm, remTpm);
        }
        String reason = reasonCode == 1L ? "RPM_LIMIT_EXCEEDED" : "TPM_LIMIT_EXCEEDED";
        return RateLimitDecision.rejected(reason, remRpm, remTpm);
    }

    private RateLimitDecision acquireLocal(GatewayProperties.TenantConfig tenant, int estimatedTokens) {
        LocalBucket bucket = localBuckets.computeIfAbsent(tenant.getTenantId(),
                id -> new LocalBucket(tenant.getRpmLimit(), tenant.getTpmLimit()));
        return bucket.tryAcquire(tenant.getRpmLimit(), tenant.getTpmLimit(), estimatedTokens);
    }

    private void reconcileLocal(GatewayProperties.TenantConfig tenant, int delta) {
        LocalBucket bucket = localBuckets.get(tenant.getTenantId());
        if (bucket != null) {
            bucket.reconcile(tenant.getTpmLimit(), delta);
        }
    }

    public void resetLocalBuckets() {
        localBuckets.clear();
    }

    private static final class LocalBucket {
        private double rpmTokens;
        private double tpmTokens;
        private long lastRefillMs;

        LocalBucket(int rpmCap, long tpmCap) {
            this.rpmTokens = rpmCap;
            this.tpmTokens = tpmCap;
            this.lastRefillMs = System.currentTimeMillis();
        }

        synchronized RateLimitDecision tryAcquire(int rpmCap, long tpmCap, int reqTokens) {
            long now = System.currentTimeMillis();
            refill(rpmCap, tpmCap, now);
            if (rpmTokens < 1.0) {
                return RateLimitDecision.rejected("RPM_LIMIT_EXCEEDED", (long) rpmTokens, (long) tpmTokens);
            }
            if (tpmTokens < reqTokens) {
                return RateLimitDecision.rejected("TPM_LIMIT_EXCEEDED", (long) rpmTokens, (long) tpmTokens);
            }
            rpmTokens -= 1.0;
            tpmTokens -= reqTokens;
            return RateLimitDecision.ok((long) rpmTokens, (long) tpmTokens);
        }

        synchronized void reconcile(long tpmCap, int delta) {
            long now = System.currentTimeMillis();
            long elapsed = Math.max(0L, now - lastRefillMs);
            tpmTokens = Math.min(tpmCap, tpmTokens + elapsed * (tpmCap / 60000.0));
            tpmTokens = Math.max(0.0, Math.min(tpmCap, tpmTokens + delta));
            lastRefillMs = now;
        }

        private void refill(int rpmCap, long tpmCap, long now) {
            long elapsed = Math.max(0L, now - lastRefillMs);
            rpmTokens = Math.min(rpmCap, rpmTokens + elapsed * (rpmCap / 60000.0));
            tpmTokens = Math.min(tpmCap, tpmTokens + elapsed * (tpmCap / 60000.0));
            lastRefillMs = now;
        }
    }
}
