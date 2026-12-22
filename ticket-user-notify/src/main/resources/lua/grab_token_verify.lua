-- Atomically compare and delete one-time grab token.
-- KEYS[1]: grab:token:{eventId}:{userId}
-- ARGV[1]: expected grabToken
-- Returns: 1 if matched and deleted, 0 otherwise.
local current = redis.call('GET', KEYS[1])
if current and current == ARGV[1] then
    redis.call('DEL', KEYS[1])
    return 1
end
return 0
