-- Atomic Redis Lua sliding-window rate limiter
-- KEYS[1]: rate limit ZSET key
-- ARGV[1]: current timestamp in ms
-- ARGV[2]: window duration in ms
-- ARGV[3]: max allowed requests in window
-- ARGV[4]: unique member id for this request
local key = KEYS[1]
local now_ms = tonumber(ARGV[1])
local window_ms = tonumber(ARGV[2])
local max_requests = tonumber(ARGV[3])
local member = ARGV[4]

local window_start = now_ms - window_ms
redis.call('ZREMRANGEBYSCORE', key, '-inf', window_start)
local current_count = redis.call('ZCARD', key)

if current_count >= max_requests then
    return 0
end

redis.call('ZADD', key, now_ms, member)
redis.call('PEXPIRE', key, window_ms + 1000)
return 1
