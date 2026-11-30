# queue 도메인 협업 문서

대기열 진입부터 입장 토큰 검증까지를 다루는 queue 도메인의 담당 범위와 공유 규칙을 정리한다.
같은 Valkey 키를 여러 사람이 각자의 Lua 스크립트로 다루므로 이 문서의 "계약"은 모든 스크립트가 지켜야 한다.

## 1. 전체 흐름

1. 로그인한 사용자가 대기열에 진입한다(POST /api/queue). 응답은 항상 "대기 중"이고 내 앞 대기 인원을 준다.
2. 프론트는 상태 조회(GET /api/queue)를 주기적으로 호출한다. 이 폴링이 하트비트 역할도 한다.
3. 입장 스케줄러가 1초마다 빈 자리만큼 줄 앞에서 꺼내 입장 토큰을 발급한다.
4. 상태 조회가 토큰을 돌려주면 프론트는 X-Admission-Token 헤더로 슬롯 조회와 예약 API를 호출한다.
5. 토큰은 5분 동안 유효하다. 예약을 마치거나 대기열을 떠나면 입장 슬롯이 반납된다.

대기열은 전역 1개이고 회원당 대기 기록은 1개다. 다시 진입하면 기존 순번과 토큰을 잃고 맨 뒤로 간다.

## 2. 담당 범위

| 기능                                                    | 담당                | 상태 |
|---------------------------------------------------------|---------------------|------|
| 대기열 진입 API, 단일 세션 정책, 세션 교체 시 기록 삭제 | 진입 담당           | 완료 |
| 입장 스케줄러와 토큰 발급                               | 진입 담당           | 완료 |
| 입장 토큰 검증기(AdmissionTokenVerifier), 슬롯 API 연동 | 진입 담당           | 완료 |
| 대기열 상태 조회 API (heartbeat 갱신 포함)              | 상태 조회·취소 담당 | 예정 |
| 대기열 취소 API                                         | 상태 조회·취소 담당 | 예정 |
| 로그아웃에 따른 대기열 정리                             | 상태 조회·취소 담당 | 예정 |
| 하트비트 만료에 따른 대기열 정리 (5분)                  | 상태 조회·취소 담당 | 예정 |
| 예약 확정, 예약 조회, 예약 취소                         | 예약 담당           | 예정 |

공유 파일은 QueueController, QueueService, QueueRepository, QueueRedisKeys, QueueErrorCode, QueueStatusResponse다.
각자 메서드를 추가하는 방식으로 작업하고 다른 사람이 만든 메서드의 동작을 바꿀 때는 먼저 알린다.

## 3. Valkey 키 계약

모든 키는 asbg:queue:{q}: 접두사를 쓴다. {q} 해시태그 덕분에 클러스터에서도 모든 큐 키가 같은 슬롯에 놓인다.
Lua 스크립트가 ARGV로 받은 접두사에 memberId나 token을 붙여 키를 직접 만들기 때문에 이 해시태그를 바꾸면 클러스터에서 깨진다.
키 이름은 QueueRedisKeys의 상수와 메서드로만 만든다.

| 키                          | 타입   | 내용                                                         | TTL                                 |
|-----------------------------|--------|--------------------------------------------------------------|-------------------------------------|
| seq                         | String | 진입 순서 카운터 (INCR)                                      | 없음                                |
| line                        | ZSET   | 대기 줄. member = memberId, score = seq                      | 없음                                |
| heartbeat                   | ZSET   | 대기자의 마지막 폴링 시각. score = Valkey TIME 기준 epoch ms | 없음                                |
| admitted                    | ZSET   | 입장 중인 회원. score = 토큰 만료 시각(expiresAt, epoch ms)  | 없음                                |
| waiting:{memberId}          | Hash   | sid, browserId                                               | 대기 중에는 없음. 입장 시 keepUntil |
| admission:{token}           | Hash   | memberId, expiresAt(epoch ms)                                | keepUntil                           |
| admission:member:{memberId} | String | token                                                        | keepUntil                           |
| reserved:{memberId}         | String | 예약 완료 표시 (예약 담당이 기록)                            | 예약 담당이 정함                    |

keepUntil은 expiresAt + grace(10분)다. 토큰이 만료된 뒤에도 키를 남겨 두어야 위조 토큰과 만료 토큰을 구분해 TOKEN_EXPIRED를 줄 수 있다.

### 반드시 지켜야 할 규칙

1. 입장 상태인지는 admission:member:{memberId}가 있는지로 판정한다. admitted로 판정하지 않는다.
   입장 스케줄러가 만료된 회원을 admitted에서 먼저 빼기 때문에 admitted를 기준으로 삼으면 만료자가 "기록 없음"으로 처리된다.
2. admission:member가 있는 회원의 waiting은 지우지 않는다. waiting과 토큰 키 두 개는 keepUntil에 함께 사라진다.
3. waiting에 HSET만 하면 기존 TTL이 그대로 남는다(browserId 바인딩 등은 이대로 괜찮다).
   waiting을 새로 만들거나 입장 상태에서 대기 상태로 되돌리는 스크립트는 HSET 뒤에 PERSIST해야 한다.
4. heartbeat 갱신은 ZADD XX로 한다. 줄에서 이미 빠진 회원을 다시 살려 내지 않기 위해서다.
   시각은 Lua 안에서 redis.call('time')으로 구한다. 여러 ECS 인스턴스의 시계 차이와 무관하게 Valkey 시계 하나를 기준으로 삼는다.
5. 입장한 회원은 heartbeat에서 빠진다. 하트비트 정리는 대기자만 대상으로 하고 입장자는 토큰 TTL이 정리한다.
6. waiting의 sid가 내 세션이 아니면 기록을 건드리지 않는다. 세션이 교체된 뒤 늦게 도착한 요청이 새 세션의 기록을 지우지 못하게 하기 위해서다.

## 4. 상태 조회 판정 순서

아래에서 2번과 3번의 순서는 3장의 규칙 1, 2 때문에 바꾸면 안 된다. 나머지(에러 코드, 응답 문구, 스크립트 구성)는 자유롭게 정한다.

1. waiting이 없으면 NOT_IN_QUEUE(404)
2. sid가 다르거나 browserId가 다르면 ANOTHER_TAB_ACTIVE(409). 저장된 browserId가 빈 값이면 요청 값으로 바인딩한다.
3. line에 있으면 대기 중이다. heartbeat를 갱신하고 내 앞 대기 인원을 응답한다.
4. line에 없고 admission:member가 있으면 입장 상태다. admission:{token}의 expiresAt을 보고 지금이 그 전이면 canEnter=true와 토큰, 만료 시각을 응답하고 지났으면
   TOKEN_EXPIRED(403)를 응답한다. heartbeat는 갱신하지 않는다.
5. 둘 다 없으면(정리 도중 등) 남은 waiting을 지우고 NOT_IN_QUEUE

응답 형식은 QueueStatusResponse(aheadCount, canEnter, admissionToken, admissionExpiresAt)다. 진입 API가 먼저 만들었지만 필드와 팩토리 추가는 상태
조회 담당이 소유한다.

## 5. 이미 있는 스크립트

| 스크립트  | 하는 일                                                                                                                                        |
|-----------|------------------------------------------------------------------------------------------------------------------------------------------------|
| enter.lua | 예약 완료 회원은 거부한다. 다른 세션의 기록이면 쓰지 않고 그 sid를 돌려준다. 그 외에는 기존 토큰과 입장 슬롯을 회수하고 맨 뒤에 다시 등록한다. |
| admit.lua | 만료된 입장자를 admitted에서 뺀다. 빈 자리(정원 − 현재 입장 인원)만큼 줄 앞에서 꺼내 토큰을 발급한다.                                          |
| leave.lua | waiting의 sid가 주어진 sid와 같을 때만 그 회원의 대기, 입장 기록을 모두 지운다. 다르면 아무것도 하지 않고 0을 돌려준다.                        |

leave.lua는 QueueRepository.leave(memberId, sessionId)로 호출한다. 세션 교체 때 이미 쓰고 있고 취소, 로그아웃, 하트비트 정리에도 재사용할 수 있다.
다만 sid만 확인하고 browserId는 보지 않는다. 취소 API에서 재사용한다면 탭 검사는 API 쪽에서 해야 한다.

## 6. 대기열 취소 작업 메모

### 로그아웃에 따른 정리

1. 현재 로그아웃은 MemberSessionService.logout이 처리하고 대기열에는 아무것도 하지 않는다.
2. 세션 교체와 같은 방식을 권한다. member 도메인에서 로그아웃 이벤트(예: memberId, sessionId)를 발행하고 queue 쪽 QueueSessionEventListener에 리스너를 추가해
   leave를 호출한다.
   member 도메인이 queue를 직접 의존하지 않게 하기 위해서다. SessionReplacementEvent와 그 발행 코드가 참고 예시다.
3. 이벤트 발행은 세션 해제 뒤에 일어나므로 리스너가 실패해도 로그아웃을 되돌리면 안 된다. 실패하면 경고 로그만 남긴다. 남은 기록은 하트비트 정리가 회수한다.
4. 탈퇴는 내부에서 logout을 호출하므로 로그아웃 이벤트로 함께 처리된다.
5. 옛 세션의 로그아웃이 새 세션의 대기를 지우면 안 된다. leave가 sid를 확인하므로 그대로 쓰면 지켜진다.

### 하트비트 만료에 따른 정리

1. 5분 동안 폴링이 없는 대기자를 정리하는 스케줄러다. 설정값은 app.queue.heartbeat-timeout: 5m를 제안한다.
2. heartbeat에서 score가 (지금 − 5분) 이하인 회원을 찾아 line, heartbeat에서 빼고 waiting을 지운다. 기준 시각은 Lua 안의 Valkey TIME이다.
3. 한 번에 처리할 인원에 상한을 두는 것을 권한다(ZRANGEBYSCORE ... LIMIT). 많이 쌓였을 때 스크립트 하나가 Valkey를 오래 붙잡지 않게 하기 위해서다.
4. 입장 스케줄러와 같은 패턴을 쓰면 된다. QueueAdmissionScheduler와 SchedulingConfig(app.queue.scheduler.enabled로 테스트에서 끔)를 참고한다.
5. 로그아웃 이벤트 처리가 실패했거나 세션이 유휴 시간 만료로 사라진 경우도 이 정리가 최종적으로 회수한다.

## 7. 입장 토큰 검증 메모

AdmissionTokenVerifier.verify(memberId, token)를 컨트롤러에서 호출한다. 통과하면 아무것도 반환하지 않고 실패하면 BusinessException을 던진다.

| 상황                                    | 응답                             |
|-----------------------------------------|----------------------------------|
| 토큰 없음, 공백, 발급되지 않은 토큰     | NOT_ADMITTED (403, QUEUE_403_1)  |
| 다른 회원의 토큰 (만료 여부와 관계없이) | NOT_ADMITTED (403, QUEUE_403_1)  |
| 본인 토큰인데 유효 시간이 지남          | TOKEN_EXPIRED (403, QUEUE_403_2) |
| Valkey 장애                             | 전역 처리로 503                  |

TOKEN_EXPIRED는 기존 명세의 410(SLOT_410_1)을 대체한다. 토큰은 리소스가 아니라 접근 자격이라 403이 맞다고 판단했다.
예약 확정 후에는 입장 슬롯을 바로 반납해야 다음 대기자가 들어온다(admitted에서 ZREM). 필요한 메서드는 예약 담당과 맞춰 queue 쪽에 추가한다.

## 8. 에러 코드 (QueueErrorCode)

| 코드                           | 상태 | 의미                |
|--------------------------------|------|---------------------|
| QUEUE_403_1 NOT_ADMITTED       | 403  | 입장 허가 없음      |
| QUEUE_403_2 TOKEN_EXPIRED      | 403  | 입장 토큰 만료      |
| QUEUE_409_2 ALREADY_RESERVED   | 409  | 이미 예약 완료      |
| QUEUE_409_3 ANOTHER_TAB_ACTIVE | 409  | 다른 탭에서 대기 중 |

NOT_IN_QUEUE(404)는 상태 조회와 취소에서만 쓰므로 해당 담당이 추가한다. QUEUE_409_1은 삭제된 ALREADY_WAITING의 번호라 다시 쓰지 않는다.
세션 중복(MEMBER_401_3 DUPLICATE_SESSION)은 인증 도메인이라 MemberErrorCode에 있다.

## 9. 설정값 (application.yml의 app.queue)

| 키                 | 기본값 | 의미                                       |
|--------------------|--------|--------------------------------------------|
| admission-capacity | 50     | 동시에 입장할 수 있는 최대 인원            |
| admission-ttl      | 5m     | 입장 토큰 유효 시간                        |
| admission-grace    | 10m    | 만료 후 토큰 키를 남겨 두는 시간           |
| admit-interval     | 1s     | 입장 스케줄러 실행 간격                    |
| scheduler.enabled  | true   | 스케줄러 사용 여부 (테스트 프로필은 false) |
