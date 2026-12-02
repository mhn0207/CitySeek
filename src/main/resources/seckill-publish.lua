-- A retry must preserve reservations accepted since the first publication.
redis.call('set', KEYS[1], ARGV[1], 'NX')
redis.call('mset', KEYS[2], ARGV[2], KEYS[3], ARGV[3])
return 1
