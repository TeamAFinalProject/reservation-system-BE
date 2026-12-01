-- 대기열 직접 취소: 세션과 탭을 확인하고 대기, 입장 기록 제거

-- KEYS[1]=waiting:{m}  KEYS[2]=line  KEYS[3]=heartbeat
-- KEYS[4]=admitted  KEYS[5]=admission:member:{m}

-- ARGV[1]=memberId ARGV[2]=sid ARGV[3]=admission 키 접두사 ARGV[4]=browserId

-- 반환
--      1: 취소 성공
--      -1: 대기 기록 없음
--      -2: 세션 또는 탭 불일치

-- 대기 기록 없으면 종료
if redis.call('exists', KEYS[1]) == 0 then
    return -1
end

-- 저장된 세션과 탭이 요청과 모두 일치할 때만 삭제
local owner = redis.call('hget', KEYS[1], 'sid')
local savedBrowserId = redis.call('hget', KEYS[1], 'browserId')
if owner ~= ARGV[2] or savedBrowserId ~= ARGV[4] then
    return -2
end

-- 입장 토큰이 있으면 토큰 해시와 회원별 토큰 키를 함께 삭제
local token = redis.call('get', KEYS[5])
if token then
    redis.call('del', ARGV[3] .. token, KEYS[5])
end

-- 대기 줄과 하트비트에서 제거하고 입장 자리를 반환
redis.call('zrem', KEYS[2], ARGV[1])
redis.call('zrem', KEYS[3], ARGV[1])
redis.call('zrem', KEYS[4], ARGV[1])
redis.call('del', KEYS[1])
return 1
