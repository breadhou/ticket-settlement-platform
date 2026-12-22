-- KEYS[1]: stock:{tierId_bucketNo}
-- KEYS[2]: resv:{tierId_bucketNo}:{orderNo}
-- ARGV[1]: buyCount
-- ARGV[2]: userId
-- ARGV[3]: ttlSeconds (default 86400)

if redis.call('EXISTS', KEYS[2]) == 1 then
    return 1
end

local stockStr = redis.call('GET', KEYS[1])
if not stockStr then
    return -1
end

local stock = tonumber(stockStr)
local buyCount = tonumber(ARGV[1])
if stock < buyCount then
    return 0
end

redis.call('DECRBY', KEYS[1], buyCount)
redis.call('HSET', KEYS[2], 'count', buyCount, 'userId', ARGV[2], 'status', 'RESERVED')
redis.call('EXPIRE', KEYS[2], tonumber(ARGV[3]))
return 1
