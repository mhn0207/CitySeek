redis.call(
        'hset',
        KEYS[1],
        'status', 'SUCCESS',
        'userId', ARGV[1],
        'voucherId', ARGV[2],
        'persistedOrderId', ARGV[3],
        'error', '',
        'updatedAt', ARGV[4]
)
local ttl = tonumber(ARGV[5])
if redis.call('get', KEYS[2]) == ARGV[6] then
    redis.call('expire', KEYS[2], ttl)
end
return redis.call('expire', KEYS[1], ttl)
