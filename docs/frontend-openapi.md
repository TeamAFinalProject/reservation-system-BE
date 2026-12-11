# 프론트엔드 OpenAPI 연동 가이드

## 명세 생성

Java 21에서 `./gradlew --no-daemon generateFrontendOpenApi`를 실행하면 `build/generated/frontend-openapi/openapi/frontend.json`을 생성합니다. `bootJar`와 Docker 빌드는 같은 작업을 실행하고 결과를 JAR의 `BOOT-INF/classes/openapi/frontend.json`에 포함합니다. 명세 생성에는 인메모리 H2와 Redis 연결 대역만 사용하며 Worker와 AWS IAM 인증은 비활성화됩니다.

통합 테스트 프로필에서 Springdoc이 전체 API를 스캔하므로, 운영 Booking이 `prod,booking`으로 실행되어도 Queue API 명세가 포함됩니다. 파일은 소스와 함께 빌드되며, 운영에서 Booking이 제공하는 Swagger UI가 이 파일을 읽습니다.

## 운영 Swagger 활성화

운영에서는 `SWAGGER_ENABLED` 기본값이 `false`입니다. 팀이 명세 공개를 승인한 뒤 Booking 활성 Task Definition에만 `SWAGGER_ENABLED=true`를 적용합니다. 통합 `prod`와 `prod,booking`에서 동작하며 `prod,queue`에는 공개하지 않습니다. 아래 주소는 활성화 이후 사용하는 운영 경로입니다.

| 용도 | 경로 |
| --- | --- |
| Swagger 진입점 | `https://d1bocbc1l12vyx.cloudfront.net/swagger-ui.html` |
| Swagger UI | `/swagger-ui/index.html` |
| 전체 명세 JSON | `/openapi/frontend.json` |
| UI 설정 | `/v3/api-docs/swagger-config` |

활성화 시 문서 경로의 GET·HEAD를 공개합니다. 실제 API에는 기존 세션 인증, CSRF 및 입장 토큰 정책이 적용됩니다. 운영 활성화 전에 팀 승인과 현재 Booking 리비전·이미지 확인을 마칩니다. 기존 CD는 활성 정의의 이미지만 바꾸므로, 환경변수만 바꾼 새 정의는 승인된 ECS 서비스 업데이트로 명시적으로 반영합니다. 이미지 배포를 먼저 확인하고 해당 정의의 이미지와 기존 설정을 보존한 채 플래그를 추가하는 편이 원인 분리에 유리합니다. CD와 수동 리비전 전환이 겹치지 않도록 조율합니다.

## API 명세 열람

팀이 승인한 비공개 채널에서 JSON을 받아 로컬 Swagger Editor 또는 팀이 승인한 도구에서 엽니다. 각 경로의 HTTP 메서드, 요청 헤더·본문, 응답 상태와 DTO 스키마를 확인합니다. 전체 JSON은 공개 저장소나 공개 CI Artifact에 올리지 않습니다.

## 실제 API 호출

`servers: /`는 문서에 특정 환경의 호스트를 고정하지 않기 위한 설정입니다. 별도 출처의 편집기에서 열면 이 상대 경로가 운영 API를 자동으로 가리키지 않습니다. 운영 Swagger UI에서는 이 상대 경로가 동일 CloudFront HTTPS 출처를 사용합니다. 별도 출처의 도구에서 실제 호출을 검증할 때는 운영 API 주소를 명시합니다.

브라우저에서 별도 출처로 호출할 때는 서버의 CORS 허용 Origin, 요청의 credentials 설정, 쿠키의 SameSite 조건을 확인합니다. Swagger에서 각 API의 `Try it out`을 선택한 후 아래 순서로 호출합니다. 운영 동작 검증은 문서 활성화 후 진행합니다. 운영 호출 검증은 승인된 테스트 계정과 테스트 데이터로 진행합니다.

## 세션과 CSRF

1. 같은 브라우저에서 `GET /api/auth/csrf`를 호출합니다. 응답의 `data.headerName`(현재 `X-CSRF-TOKEN`)에 `data.token`을 넣어 쓰기 요청에 전달합니다.
2. 가입이 필요하면 `POST /api/members`로 `username`, `password`를 전송합니다. 가입은 `201`이며 로그인은 별도로 호출합니다.
3. `POST /api/auth/login`에 CSRF 헤더와 자격 증명을 전송합니다. `200` 응답으로 받은 `ASBG_SESSION`은 브라우저가 보관합니다. 같은 브라우저에서 CSRF를 **다시 조회**해 이후 쓰기 요청에 사용합니다.
4. 운영 세션 쿠키에는 HttpOnly, Secure, SameSite=Lax가 적용됩니다. Swagger Authorize에 값을 붙여 넣거나 JavaScript로 쿠키를 설정할 필요가 없습니다. 별도 출처 프론트에서는 서버에 허용된 Origin, 요청 credentials 설정, 브라우저의 SameSite 적용을 확인합니다.
5. 로그아웃 `POST /api/auth/logout`과 탈퇴 `DELETE /api/members/me`에는 현재 세션과 CSRF가 필요합니다. 탈퇴는 현재 비밀번호를 보냅니다. 두 API의 성공 응답은 본문 없는 `204`입니다.

## 대기열과 예약

1. 탭별로 UUID를 하나 만들고 `sessionStorage`에 유지합니다. `POST /api/queue` 진입, `GET /api/queue` 상태 조회, `DELETE /api/queue` 취소에 같은 `X-Browser-Id`를 전달합니다. POST·DELETE에는 CSRF도 보냅니다.
2. 진입 POST를 자동 재시도하지 않습니다. 재진입하면 기존 순번과 입장 자격을 잃고 맨 뒤로 이동합니다. 대기 중에는 GET으로 상태를 조회합니다.
3. `data.canEnter`가 true이면 `data.admissionToken`과 UTC 만료 시각 `data.admissionExpiresAt`을 확인합니다. 슬롯 날짜·시간대 조회와 예약 확정에 `X-Admission-Token`을 넣습니다.
4. `GET /api/slots/dates`에서 날짜를 조회하고 `GET /api/slots?date=YYYY-MM-DD`로 시간대를 조회합니다. `POST /api/reservations`에 `slotId`, 세션, CSRF, 입장 토큰을 보냅니다. 내 예약 조회는 `GET /api/reservations/me`, 본인 예약 취소는 `DELETE /api/reservations/{reservationId}`입니다. 예약 취소에도 CSRF가 필요합니다.

## 응답 처리

JSON 응답은 `success`, `code`, `message`, `data`를 사용합니다. 성공은 `COMMON_SUCCESS`이며, 입력 검증 오류에는 `data.errors`의 필드별 상세가 포함될 수 있습니다. HTTP 상태와 `code`를 함께 확인합니다. 예를 들어 `401`은 로그인·세션 확인, `403`은 CSRF 또는 입장 자격 등 세부 코드 확인이 필요합니다. `204`는 JSON 파싱을 건너뜁니다.

입력 오류는 `400`, 미인증은 `401`, CSRF·입장 토큰 또는 권한 오류는 `403`, 정책·상태 충돌은 `409`, 일시적인 저장소 장애는 `503`입니다. 토큰과 비밀번호를 Swagger 설정, 로그 또는 공유 문서에 저장하지 않습니다.
