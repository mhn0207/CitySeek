-- KEYS: code, cooldown. ARGV: request token, code, cooldown seconds, code seconds.
if not redis.call('SET', KEYS[2], ARGV[1], 'EX', ARGV[3], 'NX') then
    return 0
end
redis.call('SET', KEYS[1], ARGV[2], 'EX', ARGV[4])
return 1
