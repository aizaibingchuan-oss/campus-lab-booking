-- KEYS: 快照、余量、用户索引、当前请求记录、待确认队列。
-- ARGV: requestId、userId、请求到达与当前的毫秒。检查与预扣同脚本完成。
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

-- 先检查后续要写的键。Lua 中后面的命令报错时，已经执行的扣减不会自动回滚。
local buyerType = redis.call('TYPE', KEYS[3]).ok
local pendingType = redis.call('TYPE', KEYS[5]).ok
if (buyerType ~= 'none' and buyerType ~= 'hash') or (pendingType ~= 'none' and pendingType ~= 'zset') then
    return 'NOT_WARM'
end
local function save(state)
    redis.call('HSET', KEYS[4], 'state', state, 'user', ARGV[2])
    redis.call('PEXPIREAT', KEYS[4], due)
    return state
end
local now = tonumber(ARGV[4])
if tonumber(ARGV[3]) < opens or now >= ends then
    return save('REJECTED:BOOKING_WINDOW_CLOSED')
end
if redis.call('HEXISTS', KEYS[3], ARGV[2]) == 1 then
    return save('REJECTED:ALREADY_BOOKED')
end
if tonumber(stock) <= 0 then
    return save('REJECTED:SOLD_OUT')
end
redis.call('DECR', KEYS[2])
redis.call('HSET', KEYS[3], ARGV[2], ARGV[1])
redis.call('PEXPIREAT', KEYS[3], due)
redis.call('ZADD', KEYS[5], ARGV[3], ARGV[1] .. ':' .. ARGV[2])
redis.call('PEXPIREAT', KEYS[5], due)
return save('PENDING')
