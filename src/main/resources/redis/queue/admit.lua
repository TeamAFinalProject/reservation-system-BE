-- 입장 처리: 만료된 입장자를 정리하고, 빈 자리만큼 대기열 앞에서 꺼내 입장 토큰을 발급

-- KEYS[1]=line  KEYS[2]=admitted  KEYS[3]=heartbeat

-- ARGV[1]=capacity  ARGV[2]=ttl(ms)  ARGV[3]=grace(ms)
-- ARGV[4]=admission: 접두사  ARGV[5]=admission:member: 접두사  ARGV[6]=waiting: 접두사
-- ARGV[7..]=Java가 미리 만든 토큰 (최대 capacity개)

-- 반환: {이번에 입장시킨 인원, 이번에 정리한 만료 인원}

-- ------------------------------------------------------------------------

-- ARGV[6]까지 설정/접두사, ARGV[7]부터 토큰
local TOKEN_OFFSET = 6

local time = redis.call('time')
local now = tonumber(time[1]) * 1000 + math.floor(tonumber(time[2]) / 1000)

-- 만료된 입장자 정리
local expired = redis.call('zrangebyscore', KEYS[2], '-inf', now) -- admitted 중 score가 지금 이하인 회원
for _, memberId in ipairs(expired) do
    redis.call('zrem', KEYS[2], memberId)
end

-- 빈 자리 계산 (넘겨받은 토큰 수를 넘지 않게)
local free = tonumber(ARGV[1]) - redis.call('zcard', KEYS[2])
local tokenCount = #ARGV - TOKEN_OFFSET
if free > tokenCount then
    free = tokenCount
end
if free <= 0 then
    return { 0, #expired }
end

-- LINE의 맨 앞부터 입장 토큰 발급
local popped = redis.call('zpopmin', KEYS[1], free)
local expiresAt = string.format('%.0f', now + tonumber(ARGV[2]))
local keepUntil = string.format('%.0f', now + tonumber(ARGV[2]) + tonumber(ARGV[3]))
local admitted = 0

for i = 1, #popped, 2 do
    local memberId = popped[i]
    admitted = admitted + 1
    local token = ARGV[TOKEN_OFFSET + admitted]
    local tokenKey = ARGV[4] .. token

    redis.call('hset', tokenKey, 'memberId', memberId, 'expiresAt', expiresAt)
    redis.call('pexpireat', tokenKey, keepUntil)
    redis.call('set', ARGV[5] .. memberId, token, 'pxat', keepUntil)
    redis.call('zadd', KEYS[2], expiresAt, memberId)
    redis.call('zrem', KEYS[3], memberId)
    redis.call('pexpireat', ARGV[6] .. memberId, keepUntil) -- 대기 기록도 토큰 키와 함께 사라지게
end

return { admitted, #expired }
