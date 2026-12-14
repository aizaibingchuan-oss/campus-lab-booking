-- KEYS[1] 是练习库存 key，ARGV[1] 是要扣减的名额数量。
if #KEYS ~= 1 or #ARGV ~= 1 then
    return redis.error_reply("expected one stock key and one quantity")
end

local max_quota = 2147483647
local quantity = tonumber(ARGV[1])
if not quantity or quantity < 1 or quantity > max_quota or quantity % 1 ~= 0 then
    return {"INVALID_QUANTITY"}
end

local stock = redis.call("GET", KEYS[1])
if stock == false then
    return {"STOCK_NOT_READY"}
end

-- DECRBY 要求 key 的值是十进制整数字符串，例如 "0" 或 "12"。
if #stock > 10 or (stock ~= "0" and not stock:match("^[1-9]%d*$")) then
    return {"INVALID_STOCK"}
end
local remaining = tonumber(stock)
if remaining > max_quota then
    return {"INVALID_STOCK"}
end

-- Redis 执行这段脚本时，其他客户端的命令不会插进检查和扣减之间。
if remaining < quantity then
    return {"SOLD_OUT", remaining}
end

-- DECRBY 返回扣减后的值，并保留这个 key 原有的过期时间。
local remaining_after = redis.call("DECRBY", KEYS[1], quantity)
return {"RESERVED", remaining_after}
