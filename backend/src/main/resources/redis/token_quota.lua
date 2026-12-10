-- Atomic Redis Lua daily tenant token quota check & consume
-- KEYS[1]: daily quota counter key
-- ARGV[1]: daily limit (int)
-- ARGV[2]: delta tokens to consume (0 = read-only pre-check)
-- ARGV[3]: TTL in seconds (e.g. 90000)
local key = KEYS[1]
local daily_limit = tonumber(ARGV[1])
local delta = tonumber(ARGV[2])
local ttl_seconds = tonumber(ARGV[3])

local current = tonumber(redis.call('GET', key) or '0')
if delta == 0 then
    if current >= daily_limit then
        return -1
    end
    return daily_limit - current
end

local updated = redis.call('INCRBY', key, delta)
if redis.call('TTL', key) < 0 then
    redis.call('EXPIRE', key, ttl_seconds)
end
if updated > daily_limit then
    return 0
end
return daily_limit - updated
