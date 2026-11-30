-- 대기열 진입 조건: 예약 완료 회원은 거부, 그 외에는 기존 기록 회수한 후 맨 뒤로 보내기

-- KEYS[1]=seq  KEYS[2]=line  KEYS[3]=heartbeat  KEYS[4]=waiting:{m}
-- KEYS[5]=reserved:{m}  KEYS[6]=admission:member:{m}  KEYS[7]=admitted

-- ARGV[1]=memberId  ARGV[2]=sid  ARGV[3]=browserId  ARGV[4]=admission 키 접두사
-- ARGV[5]=덮어써도 되는 기존 sid ('' 이면 기록이 없거나 내 sid일 때만 진행)

-- 반환: {-1, -1} 예약 완료로 거부
--      {1, rank} 등록 성공(rank = 내 앞 대기 인원)
--      {-2, -1, 기존 sid} 다른 세션의 기록이라 아무것도 쓰지 않음

-- ------------------------------------------------------------------------

-- 이미 예약 완료한 경우
if redis.call('exists', KEYS[5]) == 1 then -- 키 있으면 1, 없으면 0
    return { -1, -1 }
end

-- 다른 세션의 기록은 덮어써도 된다고 지정받은 경우에만 교체
local owner = redis.call('hget', KEYS[4], 'sid') -- 없으면 false
if owner and owner ~= ARGV[2] and owner ~= ARGV[5] then
    return { -2, -1, owner }
end

-- 이미 대기열 진입 됐는데 또 진입한 경우 맨 뒤로 보내기
local token = redis.call('get', KEYS[6]) -- 키 없으면 false
if token then
    redis.call('del', ARGV[4] .. token, KEYS[6]) -- 토큰으로 회원을 찾는 키와 회원으로 토큰을 찾는 키를 함께 지움
end
redis.call('zrem', KEYS[7], ARGV[1]) -- 입장 슬롯 반납
-- 대기 기록 회수 (대기 중이었다면 줄에서 뺌)
redis.call('zrem', KEYS[2], ARGV[1])

-- 대기 순서 판별을 위한 Valkey 시각 [1]=타임스탬프(초), [2]=현재 초 안의 마이크로초
local now = redis.call('time')
local nowMillis = tonumber(now[1]) * 1000 + math.floor(tonumber(now[2]) / 1000) -- 밀리초 변환

-- 순서 값 (카운터) 증가
local seq = redis.call('incr', KEYS[1])

-- 맨 뒤에 대기 등록
redis.call('zadd', KEYS[2], seq, ARGV[1]) -- key=line, score=seq, member=memberId
redis.call('zadd', KEYS[3], nowMillis, ARGV[1]) -- key=heartbeat, score=진입시각(ms), member=memberId
redis.call('hset', KEYS[4], 'sid', ARGV[2], 'browserId', ARGV[3]) -- waiting 키에 sid, browserId 저장
redis.call('persist', KEYS[4]) -- 입장 때 걸린 TTL 제거 (다시 대기 중인 기록이 옛 만료 시각에 사라지지 않게)

-- line에서 내 앞에 몇 명 있는지 반환
return { 1, redis.call('zrank', KEYS[2], ARGV[1]) }
