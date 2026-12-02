-- 대기열 조회

-- KEYS[1]=waiting:{memberId} KEYS[2]=line KEYS[3]=heartbeat KEYS[4]=admission:member:{memberId}

-- ARGV[1]=memberId ARGV[2]=sid ARGV[3]=browserId ARGV[4]=입장 토큰 키 접두사 (asbg:queue:{q}:admission:)

-- 반환: {-1, -1} 대기 기록 없음 또는 토큰 만료 시각을 읽을 수 없음
--       {-2, -1} 세션 또는 탭 불일치
--       {-3, -1} 입장 토큰 만료
--       {1, rank} 대기 중 (rank = 내 앞 대기 인원)
--       {2, token, expiresAt} 입장 가능 (expiresAt = epoch ms)

-- ------------------------------------------------------------------------

-- waiting 키가 있는지 확인
if redis.call('exists', KEYS[1]) == 0 then -- 키가 있으면 1, 없으면 0
    return {-1, -1} -- 대기 기록 없음
end

-- 저장된 세션 ID와 사용자 세션 ID 같은지 확인
local owner = redis.call('hget', KEYS[1], 'sid')
if owner ~= ARGV[2] then
    return {-2, -1}
end

-- 같은 세션에서 탭 ID가 비어 있으면 요청 탭에 연결하고, 다른 탭이면 거부
local savedBrowserId = redis.call('hget', KEYS[1], 'browserId')
if not savedBrowserId or savedBrowserId == '' then -- 빈문자열 or 비어있으면 새 browserId 저장
    redis.call('hset', KEYS[1], 'browserId', ARGV[3])
elseif savedBrowserId ~= ARGV[3] then -- 기존값이 있고 요청 값과 다르면
    return {-2, -1}
end

-- 내 앞 대기 인원 확인
local rank = redis.call('zrank', KEYS[2], ARGV[1])
if rank ~= false then
    local now = redis.call('time')
    local nowMillis = tonumber(now[1]) * 1000 + math.floor(tonumber(now[2]) / 1000)
    redis.call('zadd', KEYS[3], 'XX', nowMillis, ARGV[1]) -- 이미 존재하는 하트비트만 갱신
    return {1, rank}
end

-- 줄에서 빠졌으면 회원별 토큰 기록으로 입장 여부 확인
-- 만료된 회원은 admitted에서 먼저 빠져도 토큰 기록은 유예 기간 동안 남음
local token = redis.call('get', KEYS[4])
if not token then -- 줄과 토큰 기록에 모두 없으면
    redis.call('del', KEYS[1]) -- 남은 waiting 삭제
    return {-1, -1}
end

-- 토큰 해시에서 만료 시각 읽기
local admissionKey = ARGV[4] .. token
local expiresAt = tonumber(redis.call('hget', admissionKey, 'expiresAt'))
if not expiresAt then
    -- 회원별 토큰 기록이 남아 있으므로 waiting은 유지
    return {-1, -1}
end

-- Valkey 현재 시각과 토큰 만료 시각 비교
local now = redis.call('time')
local nowMillis = tonumber(now[1]) * 1000 + math.floor(tonumber(now[2]) / 1000)
if nowMillis >= expiresAt then
    return {-3, -1}
end

return {2, token, expiresAt}