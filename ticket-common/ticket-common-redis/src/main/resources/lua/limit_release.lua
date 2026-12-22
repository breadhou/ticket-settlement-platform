-- KEYS[1]: limit:{eventId_userId}
-- ARGV[1]: idempotencyKey (or orderNo)

if redis.call('HEXISTS', KEYS[1], ARGV[1]) == 0 then
    return 0
end

redis.call('HDEL', KEYS[1], ARGV[1])
return 1
