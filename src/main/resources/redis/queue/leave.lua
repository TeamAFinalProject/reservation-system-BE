-- 대기열 이탈: 해당 세션의 대기, 입장 기록을 모두 제거 (세션 교체, 로그아웃, 대기 취소 공용)

-- KEYS[1]=waiting:{m}  KEYS[2]=line  KEYS[3]=heartbeat  KEYS[4]=admitted  KEYS[5]=admission:member:{m}

-- ARGV[1]=memberId  ARGV[2]=sid  ARGV[3]=admission 키 접두사

-- 반환: 1 제거함 / 0 내 세션의 기록이 아니라 무시함

-- ------------------------------------------------------------------------

-- 다른 세션(이미 새로 진입한 세션)의 기록은 건드리지 않음
if redis.call('hget', KEYS[1], 'sid') ~= ARGV[2] then
    return 0
end

-- 입장 토큰 회수 (토큰으로 찾는 키와 회원으로 찾는 키를 함께 삭제)
local token = redis.call('get', KEYS[5])
if token then
    redis.call('del', ARGV[3] .. token, KEYS[5])
end

redis.call('zrem', KEYS[2], ARGV[1])
redis.call('zrem', KEYS[3], ARGV[1])
redis.call('zrem', KEYS[4], ARGV[1])
redis.call('del', KEYS[1])
return 1