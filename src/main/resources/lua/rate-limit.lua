-- 令牌桶原子限流脚本（O(1) 内存与时间复杂度，支持突发流量平滑控制）。
-- KEYS[1]: 限流桶 Key（Hash：tokens, ts）
-- ARGV[1]: capacity（桶容量）
-- ARGV[2]: refillPerSec（每秒补充令牌数，可为小数）
-- ARGV[3]: nowMs（当前毫秒时间戳）
-- ARGV[4]: ttlMs（桶空闲过期时间）
local capacity = tonumber(ARGV[1])
local refillPerSec = tonumber(ARGV[2])
local nowMs = tonumber(ARGV[3])
local ttlMs = tonumber(ARGV[4])

local data = redis.call('HMGET', KEYS[1], 'tokens', 'ts')
local tokens = tonumber(data[1])
local lastTs = tonumber(data[2])

if not tokens or not lastTs then
    tokens = capacity
    lastTs = nowMs
else
    local elapsed = math.max(0, nowMs - lastTs)
    tokens = math.min(capacity, tokens + (elapsed / 1000.0) * refillPerSec)
    lastTs = nowMs
end

if tokens < 1.0 then
    redis.call('HSET', KEYS[1], 'tokens', tostring(tokens), 'ts', tostring(lastTs))
    redis.call('PEXPIRE', KEYS[1], ttlMs)
    return 0
end

tokens = tokens - 1.0
redis.call('HSET', KEYS[1], 'tokens', tostring(tokens), 'ts', tostring(lastTs))
redis.call('PEXPIRE', KEYS[1], ttlMs)
return 1
