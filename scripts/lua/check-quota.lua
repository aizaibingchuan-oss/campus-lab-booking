-- 在 Redis 中读取练习库存，判断本次申请能不能满足。
-- KEYS[1] 是库存 key，ARGV[1] 是本次申请的名额数量。
if #KEYS ~= 1 or #ARGV ~= 1 then
    return redis.error_reply("expected one stock key and one quantity")
end

-- 名额范围与 MySQL 的 INT 列一致。比较前先把字符串转成数字。
local max_quota = 2147483647
local quantity = tonumber(ARGV[1])
if not quantity or quantity < 1 or quantity > max_quota or quantity % 1 ~= 0 then
    return {"INVALID_QUANTITY"}
end

local stock = redis.call("GET", KEYS[1])
if stock == false then
    -- Redis 的 GET 查不到 key 时，在 Lua 中返回 false。
    return {"STOCK_NOT_READY"}
end

local remaining = tonumber(stock)
if not remaining or remaining < 0 or remaining > max_quota or remaining % 1 ~= 0 then
    return {"INVALID_STOCK"}
end

if remaining < quantity then
    return {"SOLD_OUT", remaining}
end
return {"AVAILABLE", remaining}
