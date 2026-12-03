-- An older failed delivery must not revoke a subsequent request.
if redis.call('GET', KEYS[2]) == ARGV[1] then
    return redis.call('DEL', KEYS[1], KEYS[2], KEYS[3])
end
return 0
