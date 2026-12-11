# 부하 테스트 (k6)

대기열 진입부터 예약 확정까지의 사용자 흐름을 부하 상황에서 측정합니다.
같은 스크립트를 **서비스 분리 전**과 **분리 후**에 같은 조건으로 실행해 결과를 비교합니다.

## 시나리오

각 가상 사용자(VU)는 자기 계정 하나로 아래 흐름을 반복합니다.

1. 회원가입(최초 1회, 이미 있으면 건너뜀) → CSRF 토큰 조회 → 로그인
2. `POST /api/queue` 대기열 진입 (반복마다 새 `X-Browser-Id`)
3. `GET /api/queue`를 `POLL_INTERVAL`초마다 호출해 입장 토큰을 받을 때까지 대기
4. `GET /api/slots/dates` → `GET /api/slots?date=` 로 예약 가능한 시간대 선택
5. `POST /api/reservations` 예약 확정
6. 정리: 확정한 예약은 바로 취소하고(`CLEANUP=true`), 예약하지 못하면 대기열을 취소해 입장 자리를 반납

1인 1예약 정책 때문에 예약을 취소하지 않으면 같은 계정이 다시 예약할 수 없습니다. 그래서 기본값은 예약 직후 취소입니다.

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

## 환경변수

| 변수 | 기본값 | 설명 |
| --- | --- | --- |
| `BASE_URL` | `http://localhost:8080` | 인증·슬롯·예약 API 주소 |
| `QUEUE_URL` | `BASE_URL` | 대기열 API 주소 (로컬 분리 실행에서만 지정) |
| `PROFILE` | `smoke` | `smoke`: 1명 1회 / `load`: `VUS`까지 늘린 뒤 유지 |
| `VUS` | `50` | 동시 사용자 수 (`load`) |
| `RAMP_UP` / `DURATION` / `RAMP_DOWN` | `1m` / `5m` / `30s` | 증가·유지·감소 시간 (`load`) |
| `LABEL` | `run` | 결과 파일 이름 앞부분 (`before`, `after` 등) |
| `USER_PREFIX` | `lt_user_` | 테스트 계정 아이디 접두사. 아이디는 `접두사 + VU 번호` |
| `LOADTEST_PASSWORD` | 스크립트 기본값 | 테스트 계정 비밀번호. 공유 환경에서는 반드시 지정 |
| `POLL_INTERVAL` | `1` | 대기열 상태 조회 간격(초) |
| `QUEUE_TIMEOUT` | `600` | 입장까지 기다리는 최대 시간(초) |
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

## 분리 전후 비교

비교가 의미 있으려면 아래 조건을 같게 맞춥니다.

- `VUS`, `RAMP_UP`, `DURATION`, `POLL_INTERVAL`, `SLOT_PICK`
- 대기열 설정(`QUEUE_ADMISSION_CAPACITY`, `QUEUE_ADMIT_INTERVAL` 등)과 태스크 CPU·메모리, 태스크 수
- 슬롯 데이터(개수, 정원)와 실행 시간대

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
- 테스트가 끝나면 테스트 계정을 정리합니다. 취소된 예약 행이 남아 있어 회원 탈퇴 API로는 지울 수 없습니다.

```sql
BEGIN;
DELETE FROM reservation WHERE member_id IN (SELECT member_id FROM member WHERE username LIKE 'lt\_user\_%');
DELETE FROM member WHERE username LIKE 'lt\_user\_%';
COMMIT;
```