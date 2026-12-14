-- KEYS: 时段快照、剩余名额。只能在开放前初始化，重复预热不覆盖库存。
local present = redis.call('EXISTS', KEYS[1], KEYS[2])
if present == 2 then
    return 0
end
if present == 1 then
    return -1
end
redis.call('HSET', KEYS[1], 'opens', ARGV[1], 'ends', ARGV[2], 'expires', ARGV[4])
redis.call('PEXPIREAT', KEYS[1], ARGV[4])
redis.call('SET', KEYS[2], ARGV[3], 'PXAT', ARGV[4])
return 1
