-- 热门时段原子预占脚本（与 RocketMQ 本地事务绑定执行）。
-- KEYS: [1] meta, [2] remaining, [3] buyers, [4] request:{requestId}, [5] pending
-- ARGV: [1] requestId, [2] userId, [3] submittedAt, [4] nowMs
local existing = redis.call('HGET', KEYS[4], 'state')
if existing then
    if redis.call('HGET', KEYS[4], 'user') ~= ARGV[2] then
        return 'REJECTED:REQUEST_SCOPE_MISMATCH'
    end
    return existing
end

local snapshot = redis.call('HMGET', KEYS[1], 'opens', 'ends', 'expires')
local opens = tonumber(snapshot[1])
local ends = tonumber(snapshot[2])
local due = tonumber(snapshot[3])
local stock = redis.call('GET', KEYS[2])
if not opens or not ends or not due or opens >= ends or due <= ends or not stock
        or (stock ~= '0' and not stock:match('^[1-9]%d*$')) or #stock > 10 then
    return 'NOT_WARM'
end

-- 写前校验键类型：Lua 中途报错不会自动回滚已执行写命令。
local buyerType = redis.call('TYPE', KEYS[3]).ok
local pendingType = redis.call('TYPE', KEYS[5]).ok
if (buyerType ~= 'none' and buyerType ~= 'hash') or (pendingType ~= 'none' and pendingType ~= 'zset') then
    return 'NOT_WARM'
end

-- 业务拒绝不再写入长 TTL Hash，防止抢号峰值或脚本刷接口在 noeviction 策略下撑爆 Redis 内存。
local now = tonumber(ARGV[4])
if tonumber(ARGV[3]) < opens or now >= ends then
    return 'REJECTED:BOOKING_WINDOW_CLOSED'
end
if redis.call('HEXISTS', KEYS[3], ARGV[2]) == 1 then
    return 'REJECTED:ALREADY_BOOKED'
end
if tonumber(stock) <= 0 then
    return 'REJECTED:SOLD_OUT'
end

redis.call('DECR', KEYS[2])
redis.call('HSET', KEYS[3], ARGV[2], ARGV[1])
redis.call('PEXPIREAT', KEYS[3], due)
redis.call('ZADD', KEYS[5], ARGV[3], ARGV[1] .. ':' .. ARGV[2])
redis.call('PEXPIREAT', KEYS[5], due)
redis.call('HSET', KEYS[4], 'state', 'PENDING', 'user', ARGV[2])
redis.call('PEXPIREAT', KEYS[4], due)
return 'PENDING'
