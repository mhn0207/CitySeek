local cachedCode = redis.call('get', KEYS[1])
if not cachedCode then
    return 0
end

if cachedCode ~= ARGV[1] then
    local ttl = redis.call('PTTL', KEYS[1])
    if redis.call('INCR', KEYS[2]) >= tonumber(ARGV[2]) or ttl <= 0 then
        redis.call('DEL', KEYS[1], KEYS[2])
    else
        redis.call('PEXPIRE', KEYS[2], ttl)
    end
    return 0
end

redis.call('DEL', KEYS[1], KEYS[2])
return 1
