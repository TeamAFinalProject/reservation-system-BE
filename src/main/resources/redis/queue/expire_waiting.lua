-- 하트비트가 만료된 대기자를 한 번에 최대 batchSize명까지 정리

-- KEYS[1]=line  KEYS[2]=heartbeat
-- ARGV[1]=heartbeatTimeout(ms)  ARGV[2]=batchSize  ARGV[3]=waiting 키 접두사

-- 반환: 이번에 대기 줄에서 제거한 회원 수

local now = redis.call('time')
local nowMillis = tonumber(now[1]) * 1000 + math.floor(tonumber(now[2]) / 1000)
local cutoff = nowMillis - tonumber(ARGV[1])

-- 마지막 조회 시각이 만료 기준 이하인 회원을 오래된 순서로 조회
local candidates = redis.call('zrangebyscore', KEYS[2], '-inf', cutoff, 'LIMIT', 0, ARGV[2])
local removed = 0

for _, memberId in ipairs(candidates) do
    -- 줄에서 제거된 경우에만 대기 기록을 삭제해 입장한 회원의 기록을 보호
    if redis.call('zrem', KEYS[1], memberId) == 1 then
        redis.call('del', ARGV[3] .. memberId)
        removed = removed + 1
    end

    -- 줄에 없는 회원에게 남은 하트비트도 정리
    redis.call('zrem', KEYS[2], memberId)
end

return removed