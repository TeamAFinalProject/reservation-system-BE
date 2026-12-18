# 서비스 간 연동 규격

Queue와 Booking으로 서비스를 나눈 뒤, 두 서비스가 **무엇을 공유하고 어떤 약속을 지켜야 하는지** 정리합니다.

두 서비스는 서로 HTTP로 호출하지 않습니다. 대신 **같은 Valkey(세션, 대기열 키)와 같은 PostgreSQL**을 함께 쓰고,
클라이언트가 Queue에서 받은 **입장 토큰**을 Booking에 들고 가는 방식으로 연결됩니다.
그래서 이 문서의 "규격"은 API 호출 규격보다 **공유 상태와 헤더에 대한 약속**에 가깝습니다.

Valkey 키의 세부 규칙과 Lua 스크립트 동작은 [queue 도메인 협업 문서](../src/main/java/com/asbg/backend/domain/queue/README.md)가 기준입니다.

## 1. 서비스 구성

이미지와 Spring Boot 진입점은 하나이고, **Spring 프로필로 역할을 나눕니다.**

| 역할 | 프로필 | 담당 | 스케줄러 |
| --- | --- | --- | --- |
| Queue | `queue` | 대기열 진입·상태 조회·취소, 입장 처리, 하트비트 만료 정리 | 켜짐 (`QUEUE_SCHEDULER_ENABLED`로 끌 수 있음) |
| Booking | `booking` | 회원·인증, 예약 가능 날짜·시간대 조회, 예약 확정·취소·조회 | 설정값과 관계없이 항상 꺼짐 |
| 통합 실행 | 역할 프로필 없음 | 위 기능 전부 (분리 전 구성, 로컬 개발용) | 켜짐 |

역할별로 열리는 API와 등록되는 빈은 `ServiceRoleTest`가 검증합니다.

운영(AWS)에서는 `prod` 프로필과 역할 프로필을 함께 씁니다.

| 환경 | `SPRING_PROFILES_ACTIVE` | 설명 |
| --- | --- | --- |
| 로컬 | `local,queue` / `local,booking` | 역할 프로필 없이 `local`만 쓰면 통합 실행 |
| 운영 Queue 서비스 | `prod,queue` | Queue API와 Admission Worker(스케줄러)를 **하나의 ECS 서비스**에서 운영 |
| 운영 Booking 서비스 | `prod,booking` | Queue 라우팅 전환 후 적용(그 전에는 통합 `prod`로 실행). `prod,booking`에서는 스케줄러가 꺼짐 |

Worker를 별도 ECS 서비스로 분리하지 않으므로, Queue 태스크가 여러 개면 **각 태스크에서 스케줄러가 함께 실행됩니다.**
입장 처리는 Valkey에서 원자적으로 실행되어 중복 입장이 생기지 않고, 모든 태스크가 같은 정원 설정을 쓰면 정원 초과도 생기지 않습니다(7번, 8번 참고).

최종 ECS 분리 배포가 완료되었습니다(인프라 담당 확인). Queue와 Booking 서비스 모두 `desired_count=2`로 AZ A·C에 하나씩, 총 4개 태스크가 정상 실행 중입니다.
Queue는 `route_api=true`, `QUEUE_SCHEDULER_ENABLED=true`이고, 양쪽 자동 배포(CD)와 Target Health, 두 서비스에 같은 값으로 적용한 CORS 허용 Origin 설정도 확인되었습니다.

```mermaid
flowchart LR
    C[클라이언트] -->|"/api/queue, /api/queue/*"| ALB
    C -->|그 외 /api/*| ALB
    ALB -->|대기열 경로| Q[Queue 서비스]
    ALB -->|기본 경로| B[Booking 서비스]
    Q <--> V[(Valkey<br/>세션 · 대기열 · 입장 토큰)]
    B <--> V
    B <--> P[(PostgreSQL<br/>회원 · 시간대 · 예약)]
    Q -.->|같은 애플리케이션이라 연결 설정만 필요| P
```

## 2. API 라우팅

ALB 경로 기반 라우팅(PR #50)은 대기열 경로(`/api/queue`, `/api/queue/*`)만 Queue로 보내고, 나머지는 기본 규칙으로 Booking에 보냅니다.
Terraform의 `queue.route_api`는 기본값이 `false`이고, `true`일 때만 Queue로 라우팅됩니다. 운영에서는 최종 배포에서 `true`로 전환되어 있습니다.

| 경로 | 메서드 | 라우팅 대상 | 비고 |
| --- | --- | --- | --- |
| `/api/queue` | `POST` `GET` `DELETE` | **Queue** | 대기열 진입, 상태 조회(하트비트 겸용), 취소 |
| `/api/auth/csrf`, `/api/auth/login`, `/api/auth/logout` | | Booking | Queue에도 같은 API가 열려 있지만 라우팅되지 않음 |
| `/api/members`, `/api/members/me` | `POST` `DELETE` | Booking | 회원가입, 탈퇴. Queue에도 열려 있지만 라우팅되지 않음 |
| `/api/slots/dates`, `/api/slots` | `GET` | Booking | 예약 가능 날짜, 날짜별 시간대. 입장 토큰 필요 |
| `/api/reservations` | `POST` | Booking | 예약 확정. 입장 토큰 필요 |
| `/api/reservations/me` | `GET` | Booking | 내 예약 조회 |
| `/api/reservations/{id}` | `DELETE` | Booking | 예약 취소 |
| `/actuator/health` | `GET` | 각 Target Group | ALB 헬스 체크 |

Queue 역할에는 슬롯·예약 API가 없고, Booking 역할에는 대기열 API가 없습니다. 잘못 라우팅되면 `404`가 납니다.

프론트엔드용 OpenAPI 명세와 운영 Swagger UI는 **Booking 서비스에서만** 제공됩니다(`SWAGGER_ENABLED=true`일 때). 요청 순서와 헤더 사용법은 [프론트엔드 OpenAPI 문서](frontend-openapi.md)를 참고하세요.

## 3. 클라이언트가 두 서비스 사이에서 들고 다니는 값

| 값 | 위치 | 발급 | 사용 | 설명 |
| --- | --- | --- | --- | --- |
| `ASBG_SESSION` | 쿠키 | Booking (로그인) | 두 서비스 전부 | Spring Session 세션 ID. 로그인 정보(인증 결과)가 세션에 담겨 Valkey에 저장되므로, Queue는 DB 조회 없이도 같은 로그인으로 인식 |
| `X-CSRF-TOKEN` | 헤더 | Booking (`GET /api/auth/csrf`) | 두 서비스의 쓰기 요청 (`POST`, `DELETE`) | 세션에 저장되므로 Booking에서 받은 토큰을 Queue에서도 그대로 사용. **로그인 직후 다시 받아야 함** |
| `X-Browser-Id` | 헤더 | 클라이언트 (탭마다 UUID, sessionStorage) | Queue | 대기 기록을 탭 단위로 묶음. 상태 조회(`GET /api/queue`)·취소(`DELETE /api/queue`)가 다른 탭의 값이면 `QUEUE_409_3`. 같은 세션의 다른 탭에서 **진입(`POST /api/queue`)** 하면 충돌 응답 없이 기존 순번과 입장 토큰을 회수하고 새 탭을 맨 뒤에 등록하며 `browserId`를 덮어씀. 이후 이전 탭의 조회·취소는 `QUEUE_409_3`. 순번을 잃을 수 있으므로 **진입 요청은 자동으로 재시도하지 않음** |
| `X-Admission-Token` | 헤더 | Queue (`GET /api/queue` 응답의 `admissionToken`) | Booking (슬롯 조회, 예약 확정) | **두 서비스를 잇는 핵심 값.** 발급은 Queue, 검증은 Booking |

## 4. 전체 흐름

```mermaid
sequenceDiagram
    participant C as 클라이언트
    participant B as Booking
    participant Q as Queue
    participant V as Valkey
    participant P as PostgreSQL

    C->>B: GET /api/auth/csrf, POST /api/auth/login
    B->>V: 세션 저장, 활성 세션 등록
    C->>B: GET /api/auth/csrf (로그인 후 재발급)

    C->>Q: POST /api/queue (X-Browser-Id, X-CSRF-TOKEN)
    Q->>V: enter.lua - 줄 맨 뒤에 등록
    loop 입장할 때까지 폴링
        C->>Q: GET /api/queue
        Q->>V: status.lua - 하트비트 갱신, 순번 또는 토큰 반환
    end
    Note over Q,V: 입장 스케줄러(Queue)가 1초마다 admit.lua로 토큰 발급

    C->>B: GET /api/slots/dates, /api/slots (X-Admission-Token)
    B->>V: 토큰 검증 (AdmissionTokenVerifier)
    C->>B: POST /api/reservations (X-Admission-Token, X-CSRF-TOKEN)
    B->>V: 토큰 검증
    B->>P: 예약 저장 (슬롯 행 잠금)
    B->>V: 커밋 후 - 예약 완료 표시, 대기·입장 기록 정리
```

## 5. Booking이 대기열 데이터를 직접 다루는 지점

서비스를 나눠도 **Booking은 Valkey의 대기열 키를 읽고 씁니다.** 이 부분은 Queue를 거치지 않으므로 두 서비스가 같은 키 규칙을 지켜야 합니다.

| 시점 | Booking의 동작 | 사용하는 키 | 구현 |
| --- | --- | --- | --- |
| 슬롯 조회, 예약 확정 요청 | 입장 토큰 검증 (읽기) | `admission:{token}` | `AdmissionTokenVerifier` |
| 예약 확정 커밋 후 | 예약 완료 표시, 해당 세션의 대기·입장 기록 삭제 | `reserved:{memberId}`, `waiting:*`, `line`, `heartbeat`, `admitted`, `admission:*` | `QueueReservationEventListener` |
| 예약 취소 커밋 후 | 예약 완료 표시 삭제 (다시 대기열 진입 가능) | `reserved:{memberId}` | `QueueReservationEventListener` |
| 새 로그인으로 기존 세션 교체 | 교체된 세션의 대기·입장 기록 회수 | `leave.lua` 대상 키 | `QueueSessionEventListener` |
| 로그아웃 | 종료된 세션의 대기·입장 기록 회수 | `leave.lua` 대상 키 | `QueueSessionEventListener` |

모든 대기열 키는 `asbg:queue:{q}:` 접두사를 씁니다. 키 이름은 `QueueRedisKeys`로만 만듭니다.

정리 작업이 실패해도 원래 요청(예약, 로그아웃)은 성공으로 끝나고 경고 로그만 남습니다. 남은 기록은 아래처럼 회수됩니다.

- 남은 입장 토큰: 유효 시간(5분)이 지나면 만료되고, 유효 시간 + grace(10분) 뒤 키가 삭제됨
- 남은 대기 기록: 하트비트 만료 정리(Queue 스케줄러)가 5분 뒤 회수
- 예약 완료 표시가 안 남은 경우: DB의 회원당 확정 예약 1건 제약(`uk_reservation_confirmed_member`)이 중복 예약을 막음
- 예약 취소 후 표시가 안 지워진 경우: 대기열 진입이 `QUEUE_409_2`로 막힐 수 있으므로 로그로 확인

## 6. 공유 Valkey 키

| 키 | 쓰는 서비스 | 읽는 서비스 | 내용 |
| --- | --- | --- | --- |
| `asbg:auth:session:*` | Booking (로그인), 두 서비스 (세션 갱신) | 두 서비스 | Spring Session 세션 (보안 컨텍스트, CSRF 토큰 포함) |
| `asbg:auth:active:{memberId}` | Booking | 두 서비스 | 회원의 현재 활성 세션 ID. 다르면 요청이 `MEMBER_401_3`으로 거부됨 |
| `asbg:auth:pending:{memberId}` | Booking | Booking | 로그인 진행 중 표시 (10초) |
| `asbg:queue:{q}:seq`, `line`, `heartbeat`, `waiting:{memberId}` | Queue, Booking (정리) | Queue | 대기 순서와 대기 기록 |
| `asbg:queue:{q}:admitted`, `admission:{token}`, `admission:member:{memberId}` | Queue (발급), Booking (회수) | 두 서비스 | 입장 인원과 입장 토큰 |
| `asbg:queue:{q}:reserved:{memberId}` | Booking | Queue | 예약 완료 표시. 있으면 대기열 진입 거부 |

시각 판정(토큰 만료, 하트비트 만료)은 각 서버의 시계가 아니라 **Valkey의 `TIME`** 을 기준으로 합니다. 그래서 여러 태스크 사이의 시계 차이에 영향을 받지 않습니다.

## 7. 두 서비스가 반드시 맞춰야 하는 설정

| 설정 | 이유 |
| --- | --- |
| 같은 Valkey (`VALKEY_HOST`, `VALKEY_PORT`, `VALKEY_TLS`, IAM 인증 설정) | 세션과 대기열 키를 공유해야 같은 로그인, 같은 대기열로 동작 |
| 같은 PostgreSQL (`DB_URL` 등) | Booking이 회원·예약 데이터를 사용. Queue는 대기열 API에서 DB를 읽지 않지만, 같은 애플리케이션이라 시작할 때 DB 연결 설정이 필요 |
| `AUTH_IDLE_TIMEOUT`, `AUTH_ABSOLUTE_TIMEOUT` | 세션 만료 기준이 서비스마다 다르면 같은 세션이 한쪽에서만 만료될 수 있음 |
| `CORS_ALLOWED_ORIGINS` | 프론트가 두 서비스에 같은 출처로 요청 |
| Valkey 쓰기 권한 | Booking도 대기열 키에 써야 하므로 읽기 전용 권한으로는 부족 |

Queue 서비스(ECS)에만 따로 필요한 값은 아래와 같습니다.

| 설정 | 값 | 설명 |
| --- | --- | --- |
| `SPRING_PROFILES_ACTIVE` | `prod,queue` | `prod`만 쓰면 통합 실행이 되어 Booking 기능까지 열림 |
| `QUEUE_SCHEDULER_ENABLED` | 최초 `false`, 인계 후 `true` | 처음에는 끈 채로 기동과 연결을 확인하고, Booking의 Worker를 멈춘 뒤 켬 |
| Valkey 접속 설정 | Booking 태스크와 같은 값 | 다르면 세션과 대기열을 공유하지 못함 |

입장 관련 설정(`QUEUE_ADMISSION_CAPACITY`, `QUEUE_ADMISSION_TTL`, `QUEUE_ADMISSION_GRACE`, `QUEUE_ADMIT_INTERVAL`)과 하트비트 설정의 **실행 동작은 스케줄러가 도는 Queue 쪽 값만 적용**됩니다.
Booking도 기동 시 이 값을 검증하므로 잘못된 값이면 기동에 실패합니다. 다만 Booking은 토큰에 기록된 만료 시각으로 만료를 판정하므로, 두 서비스에 값을 같게 맞출 필요는 없습니다.

### 입장 정원(`QUEUE_ADMISSION_CAPACITY`)을 바꾸는 배포

정원 보장은 **모든 Queue 태스크가 같은 `QUEUE_ADMISSION_CAPACITY`를 쓸 때만** 성립합니다.
각 태스크의 스케줄러가 자기 설정값을 `admit.lua`에 넘기고, `admit.lua`는 `정원 - 현재 입장 인원(admitted)`으로 빈 자리를 계산하기 때문입니다.
따라서 정원을 바꾸는 롤링 배포 중에는 이전 태스크가 이전 정원까지 입장시킬 수 있습니다. 예를 들어 50에서 10으로 낮추면 이전 태스크는 입장 인원이 50이 될 때까지 입장시킵니다.
새 태스크는 입장 인원이 이미 새 정원을 넘으면 입장을 시키지 않습니다.

새 정원은 이전 태스크를 종료하는 것만으로 완전히 적용되지 않습니다.
이전 태스크가 멈춘 뒤에도 입장 인원이 새 정원 이하로 줄어야 하고, 입장자는 토큰 만료 시각이 지나야 `admitted`에서 제거됩니다.
이 시간은 토큰 유효 시간(`QUEUE_ADMISSION_TTL`, 기준 5분)만큼 걸릴 수 있습니다. 기존 입장자는 정원을 낮춰도 제거되지 않습니다.

정원을 바꾸는 배포 순서는 아래와 같습니다.

1. 변경 전에 `admitted` 인원을 확인합니다.
   ```sh
   valkey-cli ZCARD "asbg:queue:{q}:admitted"
   ```
2. 새 정원으로 Queue 서비스를 배포하고, 이전 태스크가 모두 종료됐는지 확인합니다.
3. `admitted` 인원이 새 정원 이하가 될 때까지 기다린 뒤(최대 토큰 유효 시간) 새 정원이 적용됐는지 다시 확인합니다.

## 8. 다중 인스턴스 동작

| 상황 | 동작 | 근거 |
| --- | --- | --- |
| Queue 태스크 여러 개가 동시에 입장 처리 (모든 태스크가 같은 `QUEUE_ADMISSION_CAPACITY`일 때) | 정원을 넘지 않고, 한 회원에게 토큰이 하나만 발급됨 | `admit.lua`가 Valkey 안에서 원자적으로 실행. `QueueAdmissionIntegrationTest`의 동시 실행 테스트. 정원을 바꾸는 배포는 7번 참고 |
| 진입·상태 조회가 서로 다른 Queue 태스크로 감 | 문제 없음 | 상태가 모두 Valkey에 있고 태스크는 상태를 들고 있지 않음 |
| Booking 태스크 여러 개가 같은 시간대에 동시 예약 | 정원을 넘지 않음 | 예약 확정 시 슬롯 행을 잠금. `ReservationPostgresConcurrencyTest` |
| 태스크가 종료되거나 재시작됨 | 꺼져 있는 동안 그 서비스로 가는 요청만 실패하고, 다시 켜지면 재로그인 없이 이어짐 | 세션·대기열·토큰이 모두 Valkey에 있음. 로컬 재시작 검증 (`loadtest/README.md`의 다중 Queue·재시작 검증) |

## 9. 서비스별 에러 코드

| 코드 | 상태 | 발생 서비스 | 의미 |
| --- | --- | --- | --- |
| `COMMON_401` | 401 | 두 서비스 | 로그인하지 않음 |
| `COMMON_403` | 403 | 두 서비스 | CSRF 토큰 없음 또는 불일치 |
| `COMMON_503` | 503 | 두 서비스 | Valkey 등 저장소 이용 불가 |
| `MEMBER_401_3` | 401 | 두 서비스 | 다른 곳에서 로그인해 현재 세션이 종료됨 |
| `MEMBER_409_2` | 409 | Booking | 로그인 처리 중 충돌 |
| `QUEUE_404_1` | 404 | Queue | 대기 기록 없음 |
| `QUEUE_409_2` | 409 | Queue (진입), Booking (확정) | 이미 예약 완료. Queue는 Valkey의 예약 완료 표시로, Booking은 DB의 확정 예약으로 판단 |
| `QUEUE_409_3` | 409 | Queue (상태 조회, 취소) | 다른 탭에서 대기 중. 진입(`POST`)은 이 오류 없이 기존 기록을 회수하고 새 탭으로 교체함 |
| `QUEUE_403_1` | 403 | Booking | 입장 토큰 없음, 형식 오류, 다른 회원의 토큰 |
| `QUEUE_403_2` | 403 | Queue (상태 조회), Booking (토큰 검증) | 입장 토큰 만료. 대기열에 다시 진입해야 함 |
| `RESERVATION_409_1` | 409 | Booking | 시간대 마감 |

## 10. 운영(ECS) 전환 순서

실제 운영 전환은 아래 순서로 진행했습니다. 세부 절차와 롤백, Terraform 변수는 [`infra/ecs/README.md`](../infra/ecs/README.md)(#62에서 갱신)가 기준입니다.

1. Booking·Queue 양쪽 CD를 중단하고 실행 중인 Job이 끝났는지 확인합니다. 기존 통합 `prod` Booking의 Worker는 계속 실행합니다.
2. Queue Task 2개를 기동하고(Worker OFF: `prod,queue`, `QUEUE_SCHEDULER_ENABLED=false`, `route_api=false`) ECS 안정 상태, Target Health, DB·Valkey 연결을 확인합니다. 이때까지 Queue API는 Booking이 처리합니다.
3. Booking Worker를 중단합니다. Booking은 통합 `prod`를 유지하면서 스케줄러만 끈 리비전을 적용하고, 이전 Worker Task가 모두 종료됐는지 확인합니다.
4. Queue Worker를 활성화합니다(`QUEUE_SCHEDULER_ENABLED=true`). `route_api=false`인 채로 Worker와 Target Health를 확인합니다.
5. ALB 라우팅을 전환합니다(`route_api=true`). `/api/queue`, `/api/queue/*`가 Queue로 갑니다.
6. Booking에 전용 프로필(`prod,booking`)을 적용하고, 세션·CSRF·입장 토큰이 끊기지 않는지 확인합니다. 인증·회원 API는 Booking에 남습니다.
7. 두 서비스가 안정되면 CD를 다시 켭니다.

Booking과 Queue는 전환 중에도 각각 Desired Count 2를 유지합니다. Worker는 3번에서 Booking이 멈춘 뒤 4번에서 Queue가 켜지므로 인계 구간에 한쪽에서만 돕니다. 여러 Queue 태스크에서 스케줄러가 함께 돌아도 입장 처리는 Valkey에서 원자적으로 실행되며, 모든 태스크가 같은 정원 설정을 쓰면 정원도 넘지 않습니다.
이후 입장 정원을 바꾸는 배포는 7번의 "입장 정원을 바꾸는 배포"를 따릅니다.

## 11. 검증 현황

| 항목 | 방법 | 상태 |
| --- | --- | --- |
| 역할별 API·스케줄러 분리 | `ServiceRoleTest` | 완료 (CI) |
| 동시 입장 처리 정원·토큰 중복 | `QueueAdmissionIntegrationTest` | 완료 (CI, 단일 프로세스 내 동시 실행) |
| 예약 확정·취소 후 대기열 정리 | `ReservationQueueCleanupIntegrationTest` | 완료 (CI) |
| 대기열부터 예약 완료까지 (통합 실행) | k6 smoke, 부하 테스트 (`loadtest/`) | 완료 (로컬) |
| 대기열부터 예약 완료까지 (분리 실행: Booking에서 받은 세션·CSRF·토큰이 Queue와 오가는지) | k6 smoke, 부하 테스트 (`QUEUE_URL` 지정) | 완료 (로컬) |
| 다중 Queue 인스턴스에서 중복 입장 | Queue 프로세스 2개 + 부하 테스트, 입장 인원 감시 | 완료 (로컬) |
| 태스크 종료·재시작 | 부하 중 Queue 1개, Booking을 각각 종료 후 재시작 | 완료 (로컬) |
| 최종 ECS 분리 배포 | 인프라 담당 확인: Queue·Booking 각 2태스크(AZ A·C), `route_api=true`, 양쪽 CD, Target Health, 공통 CORS | 완료 (운영) |
| 위 항목들을 AWS(ECS)에서 | 배포 후 같은 시나리오 | 예정 (최종 분리 배포 완료. 측정 시간대와 요청량은 팀과 조율한 뒤 진행) |
