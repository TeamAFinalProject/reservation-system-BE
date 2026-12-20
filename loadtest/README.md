# 부하 테스트 (k6)

대기열 진입부터 예약 확정까지의 사용자 흐름을 부하 상황에서 측정합니다.
같은 스크립트를 **서비스 분리 전**과 **분리 후**에 같은 조건으로 실행해 결과를 비교합니다.

## 시나리오

| 프로필 | 동작 |
| --- | --- |
| `smoke` | 한 계정으로 예약 흐름을 기본 1회 확인 |
| `load` | 가상 사용자(VU)를 점진적으로 늘리며 예약 흐름 반복 |
| `prepare` | 동시 진입에 사용할 계정 준비 |
| `burst` | 미리 로그인한 VU가 같은 시각에 대기열 진입을 시도하고 각자 1회 예약 |

동시 진입 테스트는 [prepare와 burst 실행 방법](#동시-진입-테스트)부터 확인합니다.
아래는 `smoke`와 `load`의 사용자 흐름입니다.

1. 회원가입(최초 1회, 이미 있으면 건너뜀) → CSRF 토큰 조회 → 로그인
2. `POST /api/queue` 대기열 진입 (반복마다 새 `X-Browser-Id`)
3. `GET /api/queue`를 `POLL_INTERVAL`초마다 호출해 입장 토큰을 받을 때까지 대기
4. `GET /api/slots/dates` → `GET /api/slots?date=` 로 예약 가능한 시간대 선택
5. `POST /api/reservations` 예약 확정
6. 정리: 확정한 예약은 바로 취소하고(`CLEANUP=true`), 예약하지 못하면 대기열을 취소해 입장 자리를 반납

1인 1예약 정책 때문에 예약을 취소하지 않으면 같은 계정이 다시 예약할 수 없습니다. 그래서 기본값은 예약 직후 취소입니다.
예약 취소에 실패하면 그 예약 ID를 기억해 두었다가 다음 반복에서 대기열에 진입하기 전에 다시 취소합니다. 복구되기 전에는 새로 진입하지 않습니다.

## 준비

- [k6 설치](https://grafana.com/docs/k6/latest/set-up/install-k6/) (macOS: `brew install k6`, Windows: `winget install k6 --source winget` 후 터미널 다시 열기)
- 로컬에서는 Valkey를 띄웁니다: `docker compose up -d` (확인: `docker compose exec valkey valkey-cli ping` → `PONG`)
- 대상 DB에 **예약 가능한 미래 시간대**가 있어야 합니다. 아래 예시는 내일부터 3일간 10~16시에 1시간짜리 시간대 18개(정원 10명)를 만듭니다.
  `local` 프로필이 만든 테이블에는 `is_available` 기본값이 없으므로 값을 직접 넣습니다.

```sql
INSERT INTO reservation_slot (start_at, end_at, capacity, is_available)
SELECT d + h * interval '1 hour', d + (h + 1) * interval '1 hour', 10, true
FROM generate_series(current_date + 1, current_date + 3, interval '1 day') d,
  generate_series(10, 15) h;
```

## 실행

먼저 `smoke`로 흐름이 끝까지 통과하는지 확인한 뒤 `load`를 실행합니다.
`ITERATIONS=2`로 두 번 반복하면 "예약 → 취소 → 다시 대기열 진입"까지 확인할 수 있습니다.

```sh
# 흐름 확인 (1명, 2회 반복)
k6 run -e BASE_URL=http://localhost:8080 -e PROFILE=smoke -e ITERATIONS=2 loadtest/reservation-flow.js

# 부하 테스트
k6 run -e BASE_URL=http://localhost:8080 -e PROFILE=load -e VUS=100 -e LABEL=before loadtest/reservation-flow.js
```

결과는 콘솔 요약과 함께 `loadtest/results/<LABEL>-<PROFILE>-<시각>.json`에 저장됩니다. 이 폴더의 결과 파일은 git에 올리지 않습니다.

**대기열이 실제로 쌓이려면 `VUS`가 입장 정원(`QUEUE_ADMISSION_CAPACITY`, 기본 50)보다 커야 합니다.**
정원보다 적으면 모두 바로 입장해 `queue_wait_ms`가 입장 주기(약 1초)에 머뭅니다.

### 로컬에서 분리 전·후 실행

이미지는 하나이고 Spring 프로필로 역할을 나눕니다. `local` 프로필 환경변수(`DB_URL` 등)는 루트 README를 따릅니다.

```sh
# macOS / Linux / Git Bash
./gradlew bootJar
JAR=build/libs/project-0.0.1-SNAPSHOT.jar

# 분리 전: 모든 API와 스케줄러를 한 프로세스에서 실행
SPRING_PROFILES_ACTIVE=local java -jar $JAR --server.port=8080

# 분리 후: Queue(대기열 API + 입장 스케줄러)와 Booking(인증·슬롯·예약)을 터미널을 나눠 따로 실행
SPRING_PROFILES_ACTIVE=local,queue   java -jar $JAR --server.port=8081
SPRING_PROFILES_ACTIVE=local,booking java -jar $JAR --server.port=8082
k6 run -e BASE_URL=http://localhost:8082 -e QUEUE_URL=http://localhost:8081 -e PROFILE=load -e LABEL=after-local loadtest/reservation-flow.js
```

```powershell
# Windows PowerShell (DB 환경변수는 각 터미널에서 먼저 설정)
./gradlew bootJar
$JAR = "build/libs/project-0.0.1-SNAPSHOT.jar"

# 분리 후 - 터미널 1 (Queue)
$env:SPRING_PROFILES_ACTIVE = "local,queue"; java -jar $JAR --server.port=8081
# 분리 후 - 터미널 2 (Booking)
$env:SPRING_PROFILES_ACTIVE = "local,booking"; java -jar $JAR --server.port=8082
```

IntelliJ에서 실행한다면 실행 설정의 Active profiles에 `local,queue` 등을 넣고 Program arguments에 `--server.port=8081`을 지정합니다.

세션 쿠키는 포트와 관계없이 `localhost`에 저장되므로 두 프로세스가 같은 로그인 세션을 씁니다.
ALB 환경에서는 경로 기반 라우팅이 요청을 나눠 주므로 `BASE_URL` 하나만 지정합니다.

## 동시 진입 테스트

저장소 루트에서 Git Bash로 아래 세 단계를 순서대로 실행합니다.
예시는 AWS에 실제 계정과 예약 이력을 생성하므로 팀과 테스트 시간 및 대상 주소를 확인합니다.
기존 슬롯 중 예약 가능한 미래 시간대가 있으면 그대로 사용합니다. 같은 계정으로 다른 테스트를 동시에 실행하지 마세요.

### 1. 대상과 인원 설정

첫 실행은 `N=5`로 두 모드를 끝까지 확인합니다. 이후 같은 터미널에서 `N=1000`, `N=5000`으로 차례로 변경하고 각 단계마다 2~3단계를 실행합니다.
아래 예시는 기존 Smoke·Load 테스트와 같은 스크립트 기본 비밀번호를 사용하므로 별도 입력이 필요 없습니다.
이전에 다른 비밀번호로 계정을 만들었다면 아래 설정 후 두 모드에 동일한 `LOADTEST_PASSWORD`를 지정합니다.

```bash
k6 version
BASE_URL=https://d1bocbc1l12vyx.cloudfront.net
N=5
unset USER_PREFIX QUEUE_URL LOADTEST_PASSWORD
```

기본 계정 순서는 아래와 같습니다. 별도 계정만 쓰려면 2단계 전에 `export USER_PREFIX=lt_team_burst_`를 실행합니다.
두 단계에서 주소, 인원, 접두사, 비밀번호를 동일하게 유지합니다.

| 사용자 번호 | 계정 |
| --- | --- |
| 1~200 | `lt_aws_load200_01_1` ~ `lt_aws_load200_01_200` |
| 201~300 | `lt_aws_load100_01_1` ~ `lt_aws_load100_01_100` |
| 301~350 | `lt_aws_load50_01_1` ~ `lt_aws_load50_01_50` |
| 351 | `lt_aws_smoke01_1` |
| 352~5,000 | `lt_aws_burst_1` ~ `lt_aws_burst_4649` |

### 2. prepare — 계정 준비

최대 4개 VU가 총 `N`개 아이디로 가입을 요청합니다. 신규 가입(201)과 기존 아이디(409, `MEMBER_409_1`)를 모두 준비 완료로 집계합니다.
기존 비밀번호 검증과 로그인은 3단계에서 진행합니다. 이 단계에서는 대기열에 진입하지 않습니다.

```bash
k6 run -e BASE_URL="${BASE_URL:?}" -e PROFILE=prepare -e VUS="${N:?}" \
  -e LABEL="aws-${N}" loadtest/reservation-flow.js
```

**`accounts_ready`가 N과 같고 `checks`가 100%인지 확인한 뒤** 다음 단계로 넘어갑니다.
중간에 멈췄다면 같은 설정으로 다시 실행할 수 있습니다. 이미 계정을 모두 준비했다면 이후 같은 인원으로 재실행할 때는 3단계만 실행해도 됩니다.

### 3. burst — 사전 로그인 후 동시 진입

```bash
k6 run -e BASE_URL="${BASE_URL:?}" -e PROFILE=burst -e VUS="${N:?}" \
  -e LOGIN_RATE=5 -e LOGIN_BUFFER=30 \
  -e POLL_INTERVAL=3 -e QUEUE_TIMEOUT=2400 \
  -e STAY_MIN=5 -e STAY_MAX=15 -e CLEANUP=true \
  -e LABEL="aws-${N}" loadtest/reservation-flow.js
```

1. VU마다 별도 계정으로 로그인하고 세션과 CSRF 토큰을 유지합니다. 기본적으로 초당 5명씩 로그인을 시작합니다.
2. 공통 진입 시각은 시나리오 시작 후 `ceil(VUS / LOGIN_RATE) + LOGIN_BUFFER`초입니다.
   **5,000명 기준 17분 10초 후** 대기열 요청을 시작합니다. 이때까지 로그인을 마치지 못한 VU는 실패로 기록하고 진입을 건너뜁니다.
3. 입장까지 3초마다 상태를 조회합니다. 입장 후 예약 가능한 시간대를 선택하고 5~15초간 무작위로 체류합니다.
4. 예약을 한 번 확정하고 바로 취소한 뒤 로그아웃합니다. 계정과 예약 이력은 남습니다.

### 결과 확인 및 재실행

콘솔과 `loadtest/results/aws-<N>-burst-<시각>.json`에서 아래 항목을 확인합니다.

| 확인할 내용 | 지표와 해석 |
| --- | --- |
| 목표 인원이 진입을 시도했는가 | `entry_attempts`가 N과 일치하는지 확인합니다. 실제 진입 응답은 `queue_enter 200` 체크로 확인합니다. |
| 진입 요청이 얼마나 모였는가 | `burst`는 목표 시각부터 각 VU의 진입 시도 직전까지 지연의 95백분위가 5초 이하여야 통과합니다(`entry_lag_ms`의 `p(95)<=5000`). 서버 도착 시각은 별도로 측정해야 합니다. |
| 로그인 이후 HTTP 성능 | `http_req_duration{phase:queue_flow}`, `http_req_failed{phase:queue_flow}`를 확인합니다. 전체 HTTP 통계에는 로그인과 로그아웃도 포함됩니다. |
| 대기와 예약 결과 | `queue_wait_ms`, `queue_timeout`, `flow_success`를 확인합니다. `flow_duration_ms`에는 체류 시간도 포함됩니다. |
| 정리 여부 | `reservation_confirm 201`과 `reservation_cancel 200` 성공 건수, `auth_logout 204` 체크를 확인합니다. |

- 로그인 준비 시간은 30분 미만이어야 합니다. 준비가 늦으면 `LOGIN_BUFFER`를 늘리고, 로그인 요청이 몰리면 `LOGIN_RATE`를 낮춘 뒤 전체 준비 시간을 다시 계산합니다.
- 강제 종료나 취소 실패 후에는 남은 확정 예약과 활성 세션을 확인합니다. 기본 계정을 재사용했다면 아래 정리 SQL의 단일 접두사 조건을 위 계정 범위에 맞춰 조회하고, 공유 계정은 삭제하지 않습니다.
- 인원을 늘리기 전에 k6 실행 PC의 CPU·메모리 여유와 `entry_lag_ms`를 확인합니다. 진입 시도가 목표보다 적거나 요청 시작이 크게 분산되면 원인을 확인한 뒤 다시 측정합니다.

## 환경변수

| 변수 | 기본값 | 설명 |
| --- | --- | --- |
| `BASE_URL` | `http://localhost:8080` | 인증·슬롯·예약 API 주소 |
| `QUEUE_URL` | `BASE_URL` | 대기열 API 주소 (로컬 분리 실행에서만 지정) |
| `PROFILE` | `smoke` | `smoke`, `load`, `prepare`, `burst` |
| `VUS` | `50` | 준비할 계정 수(`prepare`) 또는 목표 동시 사용자 수(`load`, `burst`) |
| `LOGIN_RATE` / `LOGIN_BUFFER` | `5` / `30` | 초당 로그인 시작 수 / 로그인 완료 여유 시간(초, `burst`) |
| `STAY_MIN` / `STAY_MAX` | `5` / `15` | 시간대 선택 후 예약 확정 전 최소·최대 체류 시간(초, `burst`) |
| `RAMP_UP` / `DURATION` / `RAMP_DOWN` | `1m` / `5m` / `30s` | 증가·유지·감소 시간 (`load`) |
| `LABEL` | `run` | 결과 파일 이름 앞부분 (`before`, `after` 등) |
| `USER_PREFIX` | `smoke`·`load`는 `lt_user_`, 나머지는 위 계정 표 | 지정하면 접두사 + 사용자 번호. `prepare`와 `burst`는 같은 값 사용 |
| `LOADTEST_PASSWORD` | 스크립트 기본값 | 테스트 전용 계정에 다른 비밀번호를 사용할 때만 지정 |
| `POLL_INTERVAL` | `1` (`burst`는 `3`) | 대기열 상태 조회 간격(초) |
| `QUEUE_TIMEOUT` | `600` (`burst`는 `2400`) | 입장까지 기다리는 최대 시간(초) |
| `SLOT_PICK` | `random` | `random`: 시간대 분산 / `first`: 첫 시간대에 몰아 마감 경쟁 유도 |
| `CLEANUP` | `true` | 확정한 예약을 바로 취소 |
| `THINK_TIME` | `1` | 반복 사이 쉬는 시간(초). 실패한 반복 뒤에도 쉼 |
| `ITERATIONS` | `1` | `smoke`에서 반복할 횟수 |
| `LOG_FAILURES` | `3` | VU마다 예상하지 못한 응답을 콘솔에 출력할 최대 횟수 |

## 지표

k6 기본 지표(`http_req_duration`, `http_req_failed`, `iterations` 등)에 아래 지표를 추가합니다.
요청마다 `name` 태그(`queue_enter`, `queue_status`, `slot_dates`, `slot_list`, `reservation_confirm` 등)가 붙어 API별 응답 시간을 볼 수 있습니다.

| 지표 | 의미 |
| --- | --- |
| `queue_wait_ms` | 대기열 진입부터 입장 토큰을 받기까지 걸린 시간 |
| `flow_duration_ms` | 대기열 진입부터 예약 확정 응답까지 걸린 시간 |
| `flow_success` | 예약 확정까지 성공한 반복의 비율 |
| `sold_out` | 시간대 마감 또는 예약 가능한 시간대 없음 (정상 경쟁) |
| `queue_timeout` | `QUEUE_TIMEOUT` 안에 입장하지 못한 횟수 |
| `unexpected_response` | 예상하지 못한 상태 코드. `name`, `status`, `code` 태그로 원인 확인 |
| `confirm_unknown` | 예약 확정 결과를 알 수 없는 횟수(응답 유실·5xx). 서버에 예약이 남았을 수 있어 발생하면 실행을 중단함 |

`409`(중복 가입, 시간대 마감)는 시나리오상 정상 응답이라 `http_req_failed`에서 제외합니다.
스크립트의 thresholds는 참고용 기준이며, 넘으면 k6가 0이 아닌 종료 코드를 반환합니다.
`max>=0` 기준은 항상 통과하는 값으로, API별 응답 시간을 요약에 표시하려고 넣은 것입니다.

## 실패 원인 찾기

- 예상하지 못한 응답이 오면 요약 위에 `WARN ... [VU 1] queue_enter → 403 COMMON_403 {...}` 형태로 API, 상태 코드, 에러 코드가 출력됩니다.
- 헤더까지 보려면 `--http-debug`를 붙여 1명으로 실행하고 파일로 저장합니다. 세션 쿠키와 CSRF 토큰이 들어 있으므로 커밋하지 않고 확인 후 지웁니다.

```powershell
k6 run --http-debug -e PROFILE=smoke -e ITERATIONS=2 loadtest/reservation-flow.js 2>&1 | Out-File -Encoding utf8 http-debug.txt
```

- k6는 기본적으로 반복마다 쿠키를 지웁니다. 이 스크립트는 로그인 세션을 유지하려고 `noCookiesReset: true`를 씁니다.
  이 옵션이 빠지면 2번째 반복부터 세션 쿠키 없이 요청해 `403 COMMON_403`(CSRF 검증 실패)이 납니다.
- 세션이 만료되어 CSRF 검사에서 `403 COMMON_403`이 나면 스크립트가 다음 반복에서 다시 로그인합니다.

## 분리 전후 비교

비교가 의미 있으려면 아래 조건을 같게 맞춥니다.

- `VUS`, `RAMP_UP`, `DURATION`, `POLL_INTERVAL`, `SLOT_PICK`
- 대기열 설정(`QUEUE_ADMISSION_CAPACITY`, `QUEUE_ADMIT_INTERVAL` 등)과 태스크 CPU·메모리, 태스크 수
- 슬롯 데이터(개수, 정원)와 실행 시간대

### 로컬 측정 결과 (2026-12-11)

같은 PC에서 서버 구성만 바꿔 측정했습니다. 두 서버가 같은 CPU를 나눠 쓰므로 처리 능력이 늘어나는지가 아니라 **분리로 인한 추가 지연이나 오류가 생기는지**를 확인하는 비교입니다.

| 항목 | 분리 전 | 분리 후 | 비고 |
| --- | --- | --- | --- |
| 실행 환경 / 구성 | 로컬, 통합 서버 1개 (8080) | 로컬, Queue (8081) + Booking (8082) | Valkey·PostgreSQL 공용, 설정 기본값 |
| VUS / 유지 시간 | 100 / 2분 (전체 3분 30초) | 100 / 2분 (전체 3분 30초) | `RAMP_UP` 1m, `RAMP_DOWN` 30s |
| 전체 요청 p95 | 54.52ms | 55.49ms | |
| `auth_login` p95 | 191.17ms | 248.22ms | 표본 100건이라 편차가 큼 |
| `queue_enter` p95 | 48.52ms | 51.08ms | |
| `queue_status` p95 | 40.41ms | 42.79ms | |
| `slot_dates` p95 | 49.63ms | 53.11ms | |
| `slot_list` p95 | 48.64ms | 50.48ms | |
| `reservation_confirm` p95 | 72.12ms | 72.61ms | |
| `reservation_cancel` p95 | 38.95ms | 36.85ms | |
| `queue_wait_ms` p95 | 2.10s | 2.11s | |
| `flow_duration_ms` p95 | 2.21s | 2.22s | |
| `flow_success` | 100% (7,286건) | 100% (7,185건) | |
| `http_req_failed` | 0% | 0% | |
| 초당 요청 수 (`http_reqs`) | 245.0/s | 242.7/s | |

**결론**: 분리 후에도 실패가 없고, API별 p95 차이는 대부분 0~4ms 안쪽입니다. 세션과 입장 토큰을 Valkey로 공유하는 구조가 눈에 띄는 지연을 만들지 않습니다.
초당 입장 처리량(최대 50명)보다 초당 흐름 수(약 34건)가 적어 대기 줄은 거의 생기지 않았습니다. 대기 시간 약 1~2초는 입장 스케줄러 실행 간격(1초)에서 옵니다.

### 다중 Queue·재시작 검증 (로컬, 2026-12-11)

같은 PC에서 Queue 2개(8081, 8083)와 Booking 1개(8082)를 띄우고 부하를 걸었습니다.
두 Queue 모두 입장 스케줄러를 실행하고, 정원 초과를 쉽게 확인하려고 `QUEUE_ADMISSION_CAPACITY=10`으로 낮췄습니다.
부하는 모두 `VUS=100`, `DURATION=2m`(전체 3분 30초)이고, 테스트 내내 아래 명령으로 입장 인원(`admitted` 크기)을 0.2~0.5초마다 기록했습니다.

```powershell
docker compose exec -T valkey valkey-cli ZCARD "asbg:queue:{q}:admitted"
```

| 시나리오 | 한 일 | 결과 |
| --- | --- | --- |
| 다중 Queue | Queue 2개가 동시에 입장 처리 | 두 Queue 로그에 모두 입장 처리가 찍힘. 입장 인원 최대 **10** (정원 초과 없음). 요청 실패 0%, 흐름 1,995건 모두 성공 |
| Queue 재시작 | 시작 약 75초 뒤 Queue 2(8083)를 끄고 30초 뒤 다시 켬 | 꺼져 있는 동안 8081 혼자 입장 처리를 이어감. 8083은 켜진 지 1초 만에 다시 입장 처리 시작. 입장 인원 최대 10, 요청 실패 0%, 흐름 1,956건 모두 성공 |
| Booking 재시작 | 시작 약 76초 뒤 Booking(8082)을 끄고 바로 다시 켬 (꺼져 있던 시간 약 14초) | 꺼져 있던 동안의 `slot_dates` 170건만 연결 거부로 실패. 다시 켜진 뒤 `slot_list`·`reservation_confirm`·`reservation_cancel`은 1,908건 모두 성공. `auth_login`은 처음 100건뿐이라 **재로그인 없이** 세션이 유지됨. `QUEUE_409_2`로 멈춘 사용자 없음 |

Booking 재시작 테스트는 `flow_success`가 91.8%라 임계값(95%)을 넘었다는 `ERRO`가 나오지만, 일부러 서버를 끈 시간만큼 실패한 것이라 정상입니다.

### AWS 측정용 표

| 항목 | 분리 전 | 분리 후 | 비고 |
| --- | --- | --- | --- |
| 실행 환경 / 태스크 구성 | | | |
| VUS / 유지 시간 | | | |
| `queue_status` p95 | | | |
| `queue_enter` p95 | | | |
| `slot_list` p95 | | | |
| `reservation_confirm` p95 | | | |
| `queue_wait_ms` p95 | | | |
| `flow_duration_ms` p95 | | | |
| `flow_success` | | | |
| `http_req_failed` | | | |
| 초당 요청 수 (`http_reqs`) | | | |
| `unexpected_response` | | | |

## 주의 사항

- **운영 환경에서 실행하기 전에 팀과 시간대·요청량을 합의합니다.** 운영 RDS와 Valkey에 부하가 걸리고 테스트 계정과 예약 행이 남습니다.
- CloudFront나 WAF에 요청 제한이 있으면 측정 결과가 왜곡될 수 있습니다.
- **테스트 계정은 실행 단위로 구분하고, 예약 취소로 상태를 정리한 뒤 DB 데이터를 삭제합니다.**
  SQL로 `reservation`을 먼저 지우면 예약 취소 로직이 실행되지 않습니다. 그러면 정원이 차서 마감된 슬롯의 `is_available`이 복구되지 않고,
  취소 이벤트로 지워지는 Valkey의 예약 완료 표시(`asbg:queue:{q}:reserved:<memberId>`)도 남을 수 있습니다.
  아래 예시의 `lt_run1_`은 실행마다 정하는 `USER_PREFIX`입니다. 실행 때 쓴 값으로 바꿔 사용합니다.

  1. **실행마다 `USER_PREFIX`를 다르게 지정합니다.** 이번 실행의 계정만 정리할 수 있습니다. (예: `-e USER_PREFIX=lt_run1_`)
  2. **테스트 종료 후 취소되지 않은 예약(`CONFIRMED`)을 확인합니다.** 정상 종료하면 `CLEANUP=true`가 예약을 바로 취소합니다.
     중간에 중단했거나 `confirm_unknown`이 발생했다면 아래 조회에서 남은 예약이 나옵니다.

     ```sql
     SELECT r.reservation_id, m.username, r.slot_id, r.reservation_number
     FROM reservation r
     JOIN member m ON m.member_id = r.member_id
     WHERE m.username LIKE 'lt\_run1\_%'
       AND r.status = 'CONFIRMED';
     ```

  3. **남은 예약은 해당 계정으로 로그인해 `DELETE /api/reservations/{reservationId}`로 취소합니다.** 이 API가 슬롯 복구와 취소 이벤트(Valkey 예약 완료 표시 삭제)를 처리합니다.
     취소는 슬롯 시작 전에만 가능합니다(`CANCEL_NOT_ALLOWED`). 시작이 지난 슬롯의 예약은 API로 취소할 수 없으니, 테스트는 미래 슬롯으로 진행하고 시작 전에 정리합니다.
  4. **정리가 끝났는지 확인합니다.** (5번 삭제 전에 합니다.)

    - 슬롯: 마감 표시(`is_available = false`)인데 확정 예약 수가 정원보다 적은 슬롯이 없어야 합니다. 0건이면 정상입니다.
      직접 닫아 둔 슬롯이 있다면 결과에 함께 나오므로, 테스트용 슬롯 기간(`start_at`)으로 범위를 좁혀 봅니다.

      ```sql
      SELECT s.slot_id, s.capacity,
             count(r.reservation_id) FILTER (WHERE r.status = 'CONFIRMED') AS confirmed
      FROM reservation_slot s
      LEFT JOIN reservation r ON r.slot_id = s.slot_id
      WHERE s.is_available = false
      GROUP BY s.slot_id, s.capacity
      HAVING count(r.reservation_id) FILTER (WHERE r.status = 'CONFIRMED') < s.capacity;
      ```

    - Valkey: 테스트 계정의 예약 완료 표시 키가 남아 있지 않아야 합니다. 결과가 `0`만 나오면 정상입니다.
      원격 Valkey라면 `valkey-cli`에 엔드포인트(`-h`, TLS면 `--tls`)를 붙이고, 로컬 Docker라면 `docker compose exec -T valkey valkey-cli ...`로 실행합니다.

      ```sh
      psql -t -A -c "SELECT member_id FROM member WHERE username LIKE 'lt\_run1\_%'" \
        | while read id; do valkey-cli EXISTS "asbg:queue:{q}:reserved:$id"; done | sort | uniq -c
      ```

      `1`이 나온 계정은 `valkey-cli DEL "asbg:queue:{q}:reserved:<memberId>"`로 지웁니다.
      취소 후 표시 해제가 실패하면 서버 로그에 `예약 취소 후 예약 완료 표시 해제에 실패했습니다`가 남으므로 함께 확인합니다.

  5. **확인 후에만 테스트 데이터를 삭제합니다.** 취소된 예약 행이 남아 있어 회원 탈퇴 API로는 계정을 지울 수 없으므로 이 단계만 SQL로 합니다.

     ```sql
     BEGIN;
     DELETE FROM reservation WHERE member_id IN (SELECT member_id FROM member WHERE username LIKE 'lt\_run1\_%');
     DELETE FROM member WHERE username LIKE 'lt\_run1\_%';
     COMMIT;
     ```
