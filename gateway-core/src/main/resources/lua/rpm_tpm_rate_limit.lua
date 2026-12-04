-- Atomic RPM + TPM Dual Token Bucket Rate Limiter
-- KEYS[1]: rpm bucket hash key (e.g. aegis:rl:rpm:{tenantId})
-- KEYS[2]: tpm bucket hash key (e.g. aegis:rl:tpm:{tenantId})
-- ARGV[1]: rpm_capacity (per minute)
-- ARGV[2]: tpm_capacity (per minute)
-- ARGV[3]: estimated_tokens (prompt + estimated completion)
-- ARGV[4]: now_ms (current epoch milliseconds)
-- Returns: {allowed (1|0), reason (0=OK, 1=RPM_EXCEEDED, 2=TPM_EXCEEDED), remaining_rpm, remaining_tpm}

local rpm_key = KEYS[1]
local tpm_key = KEYS[2]

local rpm_cap = tonumber(ARGV[1])
local tpm_cap = tonumber(ARGV[2])
local req_tokens = tonumber(ARGV[3])
local now_ms = tonumber(ARGV[4])

local rpm_rate_per_ms = rpm_cap / 60000.0
local tpm_rate_per_ms = tpm_cap / 60000.0

local function refill(key, cap, rate_per_ms)
    local data = redis.call('HMGET', key, 'tokens', 'ts')
    local tokens = tonumber(data[1])
    local last_ts = tonumber(data[2])
    if tokens == nil or last_ts == nil then
        return cap
    end
    local delta = math.max(0, now_ms - last_ts)
    return math.min(cap, tokens + delta * rate_per_ms)
end

local cur_rpm = refill(rpm_key, rpm_cap, rpm_rate_per_ms)
local cur_tpm = refill(tpm_key, tpm_cap, tpm_rate_per_ms)

if cur_rpm < 1 then
    return {0, 1, math.floor(cur_rpm), math.floor(cur_tpm)}
end

if cur_tpm < req_tokens then
    return {0, 2, math.floor(cur_rpm), math.floor(cur_tpm)}
end

local next_rpm = cur_rpm - 1
local next_tpm = cur_tpm - req_tokens

redis.call('HMSET', rpm_key, 'tokens', next_rpm, 'ts', now_ms)
redis.call('PEXPIRE', rpm_key, 120000)

redis.call('HMSET', tpm_key, 'tokens', next_tpm, 'ts', now_ms)
redis.call('PEXPIRE', tpm_key, 120000)

return {1, 0, math.floor(next_rpm), math.floor(next_tpm)}
