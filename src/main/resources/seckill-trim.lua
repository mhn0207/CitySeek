-- This service owns a single consumer group. Leave multi-group streams untouched.
if redis.call('exists', KEYS[1]) == 0 then return 0 end
local groups = redis.call('xinfo', 'groups', KEYS[1])
if #groups ~= 1 then return 0 end
local info = {}
for i = 1, #groups[1], 2 do info[groups[1][i]] = groups[1][i+1] end
if info.name ~= ARGV[1] then return 0 end
local pending = redis.call('xpending', KEYS[1], ARGV[1])
local boundary = info['last-delivered-id']
if pending[1] > 0 then boundary = pending[2] end
-- Keep the boundary itself and every unread or pending message. Limit work per tick.
return redis.call('xtrim', KEYS[1], 'minid', '~', boundary, 'limit', 2000)
