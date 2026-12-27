local tempKey = KEYS[1]
local zsetKey = KEYS[2]
local totalKey = KEYS[3]
local total = ARGV[1]

-- 다른 서버가 먼저 복원했으면 최신 할당을 덮어쓰지 않는다
if redis.call('EXISTS', zsetKey) == 1 then
    redis.call('DEL', tempKey)
    return 0
end

if redis.call('EXISTS', tempKey) == 1 then
    redis.call('RENAME', tempKey, zsetKey)
    redis.call('EXPIRE', zsetKey, 604800)
    redis.call('SET', totalKey, total, 'EX', 604800)
    return 1
end

return 0
