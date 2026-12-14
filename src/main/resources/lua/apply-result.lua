-- 只推进当前预占的状态。旧确认事件到达时，已取消的预约不会变回确认。
local current = redis.call('HGET', KEYS[4], 'state')
if not current then
    return 0
end
local target = ARGV[3]
if target == 'CONFIRMED' or target == 'CHECKED_IN' then
    if current == 'PENDING' or (current == 'CONFIRMED' and target == 'CHECKED_IN') then
        redis.call('HSET', KEYS[4], 'state', target)
        redis.call('ZREM', KEYS[5], ARGV[1] .. ':' .. ARGV[2])
        return 1
    end
    return 0
end
if (current == 'PENDING' or current == 'CONFIRMED')
        and redis.call('HGET', KEYS[3], ARGV[2]) == ARGV[1] then
    -- Redis 整体数据缺失时由运维核对数据库，再恢复热时段；这里不会凭空创建库存。
    if redis.call('EXISTS', KEYS[2]) == 1 then
        redis.call('INCR', KEYS[2])
    end
    redis.call('HDEL', KEYS[3], ARGV[2])
    redis.call('HSET', KEYS[4], 'state', target)
    redis.call('ZREM', KEYS[5], ARGV[1] .. ':' .. ARGV[2])
    return 1
end
return 0
