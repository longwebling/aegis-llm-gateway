-- Post-response TPM Token Bucket Reconciliation (多退少补)
-- KEYS[1]: tpm bucket hash key
-- ARGV[1]: tpm_capacity
-- ARGV[2]: delta_tokens (estimated - actual; positive = refund, negative = deduct extra)
-- ARGV[3]: now_ms

local tpm_key = KEYS[1]
local tpm_cap = tonumber(ARGV[1])
local delta = tonumber(ARGV[2])
local now_ms = tonumber(ARGV[3])

local data = redis.call('HMGET', tpm_key, 'tokens', 'ts')
local tokens = tonumber(data[1])
local last_ts = tonumber(data[2])

if tokens == nil or last_ts == nil then
    return tpm_cap
end

local elapsed = math.max(0, now_ms - last_ts)
local refilled = math.min(tpm_cap, tokens + elapsed * (tpm_cap / 60000.0))
local adjusted = math.max(0, math.min(tpm_cap, refilled + delta))

redis.call('HMSET', tpm_key, 'tokens', adjusted, 'ts', now_ms)
redis.call('PEXPIRE', tpm_key, 120000)

return math.floor(adjusted)
