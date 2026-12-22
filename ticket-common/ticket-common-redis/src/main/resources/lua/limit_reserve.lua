-- KEYS[1]: limit:{eventId_userId}
-- ARGV[1]: idempotencyKey (or orderNo)
-- ARGV[2]: buyCount
-- ARGV[3]: maxLimit
-- ARGV[4]: ttlSeconds (default 86400)

if redis.call('HEXISTS', KEYS[1], ARGV[1]) == 1 then
    return -1
end

local vals = redis.call('HVALS', KEYS[1])
local currentTotal = 0
for i = 1, #vals do
    currentTotal = currentTotal + tonumber(vals[i])
end

local buyCount = tonumber(ARGV[2])
if currentTotal + buyCount > tonumber(ARGV[3]) then
    return -2
end

redis.call('HSET', KEYS[1], ARGV[1], buyCount)
redis.call('EXPIRE', KEYS[1], tonumber(ARGV[4]))
return 1
