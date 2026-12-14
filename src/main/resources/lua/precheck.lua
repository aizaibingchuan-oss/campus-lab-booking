-- 只读前置快速预检：在发送 RocketMQ 半消息之前，单次 RTT 过滤幂等命中、未预热、未开放、已预约、已售罄。
-- KEYS: [1] meta, [2] remaining, [3] buyers, [4] request:{requestId}
-- ARGV: [1] userId, [2] nowMs
local existing = redis.call('HGET', KEYS[4], 'state')
if existing then
    if redis.call('HGET', KEYS[4], 'user') ~= ARGV[1] then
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

local now = tonumber(ARGV[2])
if now < opens or now >= ends then
    return 'REJECTED:BOOKING_WINDOW_CLOSED'
end
if redis.call('HEXISTS', KEYS[3], ARGV[1]) == 1 then
    return 'REJECTED:ALREADY_BOOKED'
end
if tonumber(stock) <= 0 then
    return 'REJECTED:SOLD_OUT'
end
return 'ALLOW'
