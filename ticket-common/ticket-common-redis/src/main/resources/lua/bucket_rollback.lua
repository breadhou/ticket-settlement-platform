-- KEYS[1]: stock:{tierId_bucketNo}
-- KEYS[2]: resv:{tierId_bucketNo}:{orderNo}

local status = redis.call('HGET', KEYS[2], 'status')
if not status then
    return 0
end

if status == 'RELEASED' then
    return 1
end

local count = tonumber(redis.call('HGET', KEYS[2], 'count'))
redis.call('HSET', KEYS[2], 'status', 'RELEASED')
redis.call('INCRBY', KEYS[1], count)
return 1
