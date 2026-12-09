# 프론트엔드 OpenAPI 연동 가이드

## 명세 생성

Java 21 환경에서 명세를 공유할 소스 커밋의 작업 트리로 이동한 뒤 실행합니다. 환경 변수는 저장소 밖의 새 파일을 가리킵니다.

```sh
umask 077
openapi_dir=$(mktemp -d)
FRONTEND_OPENAPI_OUTPUT="$openapi_dir/openapi.json" RUN_VALKEY_TESTS=false \
  ./gradlew --no-daemon test --tests '*FrontendOpenApiTest' --rerun-tasks
printf '%s\n' "$openapi_dir/openapi.json"
git rev-parse HEAD
git status --short
```

Springdoc의 실제 JSON 응답을 저장합니다. 생성 테스트는 인메모리 H2와 Redis 연결 대역을 사용하며 Worker, AWS IAM 인증, MockMvc 요청 필터를 비활성화합니다. 세션 및 CSRF 동작은 기존 보안 테스트에서 별도로 검증합니다.

공유할 때 생성 날짜, 기준 커밋, 미커밋 변경 포함 여부, JSON의 `openapi`와 `info.version`, 확인된 배포 리비전을 함께 기록합니다. `info.version`은 명세 버전입니다. 배포된 이미지나 ECS 리비전의 식별자는 별도로 확인합니다.

## API 명세 열람

팀이 승인한 비공개 채널에서 JSON을 받아 로컬 Swagger Editor 또는 팀이 승인한 도구에서 엽니다. 각 경로의 HTTP 메서드, 요청 헤더·본문, 응답 상태와 DTO 스키마를 확인합니다. 전체 JSON은 공개 저장소나 공개 CI Artifact에 올리지 않습니다.

## 실제 API 호출

`servers: /`는 문서에 특정 환경의 호스트를 고정하지 않기 위한 설정입니다. 별도 출처의 편집기에서 열면 이 상대 경로가 운영 API를 자동으로 가리키지 않습니다. 실제 호출에는 제한 공유용 가이드에서 확인한 CloudFront HTTPS 주소를 명시적으로 지정합니다.

브라우저에서 별도 출처로 호출할 때는 서버의 CORS 허용 Origin, 요청의 credentials 설정, 쿠키의 SameSite 조건을 확인합니다. Swagger `Try it out`의 운영 동작은 아직 검증하지 않았습니다. 운영 호출 검증은 승인된 테스트 계정과 테스트 데이터로 진행합니다.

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
