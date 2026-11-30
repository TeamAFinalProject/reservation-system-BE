-- 입장 토큰 조회: 토큰 정보와 Valkey 기준 현재 시각을 함께 반환

-- KEYS[1]=admission:{token}

-- 반환: {memberId, expiresAt(ms), now(ms)}. 토큰이 없거나 필드가 빠졌으면 빈 배열

local fields = redis.call('hmget', KEYS[1], 'memberId', 'expiresAt')
if not fields[1] or not fields[2] then
    return {}
end

local time = redis.call('time')
local now = tonumber(time[1]) * 1000 + math.floor(tonumber(time[2]) / 1000)

return { fields[1], fields[2], now }