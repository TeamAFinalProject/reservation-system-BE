// 대기열 진입부터 예약 확정까지의 사용자 흐름 부하 테스트 (k6)
//
// 흐름: 회원가입(최초 1회) → 로그인 → 대기열 진입 → 상태 폴링 → 입장 토큰 수신
//       → 예약 가능 날짜·시간대 조회 → 예약 확정 → 정리(예약 취소 또는 대기열 취소)
//
// 실행 예:
//   k6 run -e BASE_URL=http://localhost:8080 -e PROFILE=smoke loadtest/reservation-flow.js
//   k6 run -e BASE_URL=https://<도메인> -e PROFILE=load -e VUS=100 -e LABEL=before loadtest/reservation-flow.js
//
// 분리 실행(로컬): Queue와 Booking을 다른 포트로 띄웠다면 QUEUE_URL만 따로 지정한다.
//   k6 run -e BASE_URL=http://localhost:8082 -e QUEUE_URL=http://localhost:8081 loadtest/reservation-flow.js
//
// 자세한 옵션과 주의 사항은 loadtest/README.md 참고.

import http from 'k6/http';
import exec from 'k6/execution';
import { check, fail, sleep } from 'k6';
import { Counter, Rate, Trend } from 'k6/metrics';
import { textSummary } from 'https://jslib.k6.io/k6-summary/0.0.2/index.js';

// ---------------------------------------------------------------------------
// 설정
// ---------------------------------------------------------------------------

const BASE_URL = trimSlash(__ENV.BASE_URL || 'http://localhost:8080'); // 인증·슬롯·예약 API
const QUEUE_URL = trimSlash(__ENV.QUEUE_URL || BASE_URL);              // 대기열 API (ALB에서는 BASE_URL과 같음)
const PROFILE = __ENV.PROFILE || 'smoke';                              // smoke | load | prepare | burst
const burst = PROFILE === 'burst';
const prepare = PROFILE === 'prepare';
const VUS = toInt(__ENV.VUS, 50);
const RAMP_UP = __ENV.RAMP_UP || '1m';
const DURATION = __ENV.DURATION || '5m';
const RAMP_DOWN = __ENV.RAMP_DOWN || '30s';
const LABEL = __ENV.LABEL || 'run';                                    // 결과 파일 이름 (before / after 등)

const USER_PREFIX = __ENV.USER_PREFIX || 'lt_user_';                   // 아이디 = USER_PREFIX + VU 번호
const PASSWORD = __ENV.LOADTEST_PASSWORD || 'loadtest-password-1!';
const POLL_INTERVAL = toFloat(__ENV.POLL_INTERVAL, burst ? 3 : 1);
const QUEUE_TIMEOUT = toFloat(__ENV.QUEUE_TIMEOUT, burst ? 2400 : 600);
const SLOT_PICK = __ENV.SLOT_PICK || 'random';                         // random | first (first는 한 시간대에 몰아서 마감 경쟁 유도)
const CLEANUP = (__ENV.CLEANUP || 'true') === 'true';                  // 확정한 예약을 바로 취소해 다음 반복에서 다시 예약
const THINK_TIME = toFloat(__ENV.THINK_TIME, 1);                       // 반복 사이 쉬는 시간(초)
const LOG_FAILURES = toInt(__ENV.LOG_FAILURES, 3);                     // VU마다 실패 응답을 콘솔에 몇 번까지 출력할지

// ---------------------------------------------------------------------------
// 지표
// ---------------------------------------------------------------------------

const queueWait = new Trend('queue_wait_ms', true);       // 대기열 진입 → 입장 토큰 수신
const flowDuration = new Trend('flow_duration_ms', true); // 대기열 진입 → 예약 확정 응답
const flowSuccess = new Rate('flow_success');             // 예약 확정까지 성공한 반복 비율
const soldOut = new Counter('sold_out');                  // 시간대 마감(RESERVATION_409_1) 또는 예약 가능 시간대 없음
const queueTimeout = new Counter('queue_timeout');        // QUEUE_TIMEOUT 안에 입장하지 못함
const unexpected = new Counter('unexpected_response');    // 예상하지 못한 상태 코드
const confirmUnknown = new Counter('confirm_unknown');    // 예약 확정 결과를 알 수 없음 (응답 유실·5xx)

// ---------------------------------------------------------------------------
// 시나리오
// ---------------------------------------------------------------------------

// 같은 VUS로 prepare → burst 순서로 실행한다. prepare만 회원가입을 요청한다.
// k6 run -e PROFILE=prepare -e VUS=5000 loadtest/reservation-flow.js
// k6 run -e PROFILE=burst -e VUS=5000 loadtest/reservation-flow.js
// USER_PREFIX 지정 시 두 실행 모두 동일하게 지정. 생략 시 기존 AWS 테스트 계정부터 재사용.
const loginRate = Number(__ENV.LOGIN_RATE ?? 5); // 초당 로그인 시작 수
const buffer = Number(__ENV.LOGIN_BUFFER ?? 30); // 마지막 로그인 완료 여유(초)
const stayMin = Number(__ENV.STAY_MIN ?? 5);
const stayMax = Number(__ENV.STAY_MAX ?? 15);
const entryDelay = Math.ceil(VUS / loginRate) + buffer;
if (burst || prepare) {
    if (!Number.isSafeInteger(Number(__ENV.VUS ?? 50)) || VUS < 1 || VUS !== Number(__ENV.VUS ?? 50)) {
        throw new Error('VUS는 양의 정수여야 합니다.');
    }
    if (burst && (![loginRate, buffer, stayMin, stayMax, POLL_INTERVAL, QUEUE_TIMEOUT].every(Number.isFinite)
        || loginRate <= 0 || buffer < 0 || entryDelay >= 1800 || stayMin < 0 || stayMax < stayMin
        || POLL_INTERVAL <= 0 || QUEUE_TIMEOUT <= 0)) {
        throw new Error('로그인 준비 시간(30분 미만), 체류 시간 및 폴링 설정을 확인하세요.');
    }
}

function account(id) {
    if (__ENV.USER_PREFIX) return USER_PREFIX + id;
    if (id <= 200) return 'lt_aws_load200_01_' + id;
    if (id <= 300) return 'lt_aws_load100_01_' + (id - 200);
    if (id <= 350) return 'lt_aws_load50_01_' + (id - 300);
    if (id === 351) return 'lt_aws_smoke01_1';
    return 'lt_aws_burst_' + (id - 351);
}

const entryAttempts = burst ? new Counter('entry_attempts') : null;
const entryLag = burst ? new Trend('entry_lag_ms', true) : null;
const prepared = prepare ? new Counter('accounts_ready') : null;
const scenarios = {
    prepare: {
        executor: 'shared-iterations', vus: Math.min(4, VUS), iterations: VUS, maxDuration: '2h',
    },
    burst: {
        executor: 'per-vu-iterations', vus: VUS, iterations: 1,
        maxDuration: Math.ceil(entryDelay + QUEUE_TIMEOUT + stayMax + 600) + 's',
    },
    smoke: {
        executor: 'per-vu-iterations',
        vus: 1,
        iterations: toInt(__ENV.ITERATIONS, 1),
        maxDuration: '15m',
    },
    load: {
        executor: 'ramping-vus',
        startVUs: 0,
        stages: [
            { duration: RAMP_UP, target: VUS },
            { duration: DURATION, target: VUS },
            { duration: RAMP_DOWN, target: 0 },
        ],
        gracefulRampDown: '1m',
    },
};

if (!scenarios[PROFILE]) {
    throw new Error(`PROFILE은 ${Object.keys(scenarios).join(', ')} 중 하나여야 합니다: ${PROFILE}`);
}

export const options = {
    scenarios: { [PROFILE]: scenarios[PROFILE] },
    // 기준값은 참고용. 분리 전후 비교는 summary의 실제 수치로 한다.
    thresholds: prepare ? { accounts_ready: ['count==' + VUS], checks: ['rate==1'] } : {
        ...(burst ? {
            entry_attempts: ['count==' + VUS],
            entry_lag_ms: ['p(95)<=5000'],
            checks: ['rate==1'],
            'http_req_duration{phase:queue_flow}': ['max>=0'],
            'http_req_failed{phase:queue_flow}': ['rate<0.01'],
        } : {}),
        http_req_failed: ['rate<0.01'],
        'http_req_duration{name:queue_status}': ['p(95)<500'],
        'http_req_duration{name:reservation_confirm}': ['p(95)<1000'],
        flow_success: ['rate>0.95'],
        // 아래는 기준값이 아니라 API별 응답 시간을 요약에 표시하기 위한 항목 (항상 통과)
        'http_req_duration{name:auth_login}': ['max>=0'],
        'http_req_duration{name:queue_enter}': ['max>=0'],
        'http_req_duration{name:slot_dates}': ['max>=0'],
        'http_req_duration{name:slot_list}': ['max>=0'],
        'http_req_duration{name:reservation_cancel}': ['max>=0'],
    },
    summaryTrendStats: ['avg', 'min', 'med', 'p(90)', 'p(95)', 'p(99)', 'max'],
    // k6는 기본적으로 반복이 끝날 때마다 쿠키를 지운다. 그러면 2번째 반복부터 세션 쿠키 없이
    // 요청해 403(CSRF)이 난다. 실제 사용자처럼 로그인 세션을 유지하려고 쿠키를 지우지 않는다.
    noCookiesReset: !prepare,
};

// 409는 시나리오상 정상적으로 나올 수 있는 응답(중복 가입, 시간대 마감)이라 실패율에서 뺀다.
const OK_OR_CONFLICT = http.expectedStatuses({ min: 200, max: 299 }, 409);

// ---------------------------------------------------------------------------
// VU별 상태 (k6는 VU마다 모듈을 따로 실행하므로 전역 변수가 VU 단위로 유지됨)
// ---------------------------------------------------------------------------

let sessionCreated = false;
let csrf = null; // { headerName, token }
let loggedFailures = 0;
let flowRecorded = false; // 현재 반복의 flow_success를 이미 기록했는지
let pendingCancelId = null; // 취소에 실패해 남아 있는 예약 ID. 복구되기 전에는 새로 대기열에 진입하지 않는다.

const SOLD_OUT = 'SOLD_OUT';
const UNKNOWN = 'UNKNOWN'; // 예약 확정 결과 불명

export default function () {
    if (prepare) {
        const username = account(exec.scenario.iterationInTest + 1);
        const res = signupMember(JSON.stringify({ username, password: PASSWORD }));
        if (res.status === 201 || (res.status === 409 && errorCode(res) === 'MEMBER_409_1')) {
            prepared.add(1);
        } else {
            fail('테스트 계정 준비 실패: ' + username);
        }
        return;
    }
    // fail() 등 예외로 중단된 반복도 flow_success에 실패로 한 번만 기록하고,
    // 성공·실패와 관계없이 쉬었다가 다음 반복을 시작한다.
    // (쉬지 않으면 실패한 VU가 쉬지 않고 요청을 보내 서버에 비정상적인 부하가 걸림)
    // 이미 recordFlow()로 기록한 반복은 다시 기록하지 않는다(중복 집계 방지).
    flowRecorded = false;
    try {
        if (burst) {
            const id = exec.vu.idInTest;
            const start = exec.scenario.startTime;
            const target = start + entryDelay * 1000;
            exec.vu.metrics.tags.phase = 'login';
            sleep(Math.max(0, (start - Date.now()) / 1000 + (id - 1) / loginRate));
            login();
            // 준비가 늦은 VU는 뒤늦게 진입시켜 동시 진입 측정을 왜곡하지 않는다.
            if (Date.now() >= target) fail('로그인 준비 시간 초과: ' + account(id));
            sleep((target - Date.now()) / 1000);
            exec.vu.metrics.tags.phase = 'queue_flow';
            entryLag.add(Date.now() - target);
            entryAttempts.add(1);
        }
        runFlow();
    } finally {
        if (!flowRecorded) {
            recordFlow(false);
        }
        if (burst && sessionCreated) {
            exec.vu.metrics.tags.phase = 'cleanup';
            // 로그인 직후 토큰 조회만 실패해도 서버에는 인증 세션이 남는다.
            try {
                if (!csrf) refreshCsrf();
                if (pendingCancelId !== null) cancelReservation(pendingCancelId, true);
            } finally {
                logout();
            }
        }
        if (!burst) sleep(THINK_TIME);
    }
}

function logout() {
    if (!csrf) {
        console.error(`[VU ${__VU}] CSRF 토큰 복구 실패로 로그아웃 불가: ${usernameForVu()}`);
        return;
    }
    const res = http.post(BASE_URL + '/api/auth/logout', null, {
        headers: csrfHeader(), tags: { name: 'auth_logout' },
    });
    expectStatus(res, [204], 'auth_logout');
}

function recordFlow(ok) {
    flowRecorded = true;
    flowSuccess.add(ok);
}

function runFlow() {
    if (!sessionCreated) {
        login();
    } else if (!csrf) {
        refreshCsrf();
    }

    // 이전 반복에서 취소하지 못한 예약이 있으면 먼저 정리한다.
    // 정리하지 못하면 서버가 QUEUE_409_2를 반환하므로 새 대기열 진입을 하지 않는다.
    if (pendingCancelId !== null) {
        if (!cancelReservation(pendingCancelId, true)) {
            recordFlow(false);
            return;
        }
        pendingCancelId = null;
    }

    const browserId = uuidv4(); // 반복마다 새 탭으로 취급
    const startedAt = Date.now();

    if (!enterQueue(browserId)) {
        recordFlow(false);
        return;
    }

    const token = waitForAdmission(browserId);
    if (!token) {
        recordFlow(false);
        leaveQueue(browserId);
        return;
    }
    queueWait.add(Date.now() - startedAt);

    const slotId = pickSlot(token);
    if (slotId === null || slotId === SOLD_OUT) {
        // 요청 실패는 expectStatus에서 이미 unexpected_response로 집계됨
        if (slotId === SOLD_OUT) {
            soldOut.add(1);
        }
        recordFlow(false);
        leaveQueue(browserId);
        return;
    }

    if (burst) sleep(stayMin + Math.random() * (stayMax - stayMin));
    const reservationId = confirmReservation(token, slotId);
    if (reservationId === UNKNOWN) {
        // 응답을 받지 못했지만 서버에서는 예약이 커밋됐을 수 있다.
        // 예약을 확인·정리할 수 없는 상태로 다음 반복을 진행하면 QUEUE_409_2로 계속 실패하고
        // 예약이 남으므로, 결과 불명으로 집계하고 실행을 중단한다.
        confirmUnknown.add(1);
        recordFlow(false);
        leaveQueue(browserId);
        exec.test.abort(
            `[VU ${__VU}] 예약 확정 결과 불명. 서버에 예약이 남았을 수 있어 실행을 중단합니다. ` +
            `${usernameForVu()} 계정의 예약을 확인·정리한 뒤 다시 실행하세요.`,
        );
        return;
    }
    if (!reservationId) {
        recordFlow(false);
        leaveQueue(browserId);
        return;
    }
    flowDuration.add(Date.now() - startedAt);
    recordFlow(true);

    if (CLEANUP && !cancelReservation(reservationId)) {
        // 취소 실패 시 예약 ID를 보존해 다음 반복에서 대기열 진입 전에 다시 취소한다.
        pendingCancelId = reservationId;
    }
}

// ---------------------------------------------------------------------------
// 단계별 요청
// ---------------------------------------------------------------------------

function signupMember(body) {
    refreshCsrf();
    const signup = http.post(`${BASE_URL}/api/members`, body, {
        headers: jsonHeaders(),
        tags: { name: 'member_signup' },
        responseCallback: OK_OR_CONFLICT, // 이미 가입된 아이디(MEMBER_409_1)면 그대로 로그인
    });
    expectStatus(signup, [201, 409], 'member_signup');
    return signup;
}

function usernameForVu() {
    return burst ? account(exec.vu.idInTest) : USER_PREFIX + __VU;
}

function login() {
    const username = usernameForVu();
    const body = JSON.stringify({ username, password: PASSWORD });
    if (!burst) signupMember(body);

    refreshCsrf();
    const res = http.post(`${BASE_URL}/api/auth/login`, body, {
        headers: jsonHeaders(),
        tags: { name: 'auth_login' },
    });
    if (!expectStatus(res, [200], 'auth_login')) {
        fail(`로그인 실패: ${username} → ${res.status} ${errorCode(res)}`);
    }
    sessionCreated = true;
    csrf = null; // 인증 전 토큰은 새 세션에서 재사용하지 않는다.
    refreshCsrf();
}

// 세션 만료·교체(401) 또는 그로 인한 CSRF 토큰 불일치(403 COMMON_403)면 다음 반복에서 다시 로그인한다.
// 세션이 무효화되면 CSRF 검사가 인증보다 먼저 실패해 401이 아니라 403이 온다.
// 재로그인하면 login()이 CSRF 토큰도 새로 받는다.
function markSessionExpired(res) {
    if (res.status === 401 || (res.status === 403 && errorCode(res) === 'COMMON_403')) {
        csrf = null;
        if (res.status === 401 || !burst) sessionCreated = false;
    }
}

function enterQueue(browserId) {
    const res = http.post(`${QUEUE_URL}/api/queue`, null, {
        headers: { ...csrfHeader(), 'X-Browser-Id': browserId },
        tags: { name: 'queue_enter' },
    });
    markSessionExpired(res);
    return expectStatus(res, [200], 'queue_enter');
}

function waitForAdmission(browserId) {
    const deadline = Date.now() + QUEUE_TIMEOUT * 1000;
    while (Date.now() < deadline) {
        const res = http.get(`${QUEUE_URL}/api/queue`, {
            headers: { 'X-Browser-Id': browserId },
            tags: { name: 'queue_status' },
        });
        if (!expectStatus(res, [200], 'queue_status')) {
            return null;
        }
        const data = res.json('data');
        if (data && data.canEnter && data.admissionToken) {
            return data.admissionToken;
        }
        sleep(POLL_INTERVAL);
    }
    queueTimeout.add(1);
    return null;
}

// 반환값: slotId, 예약 가능한 시간대가 없으면 SOLD_OUT, 요청이 실패하면 null
function pickSlot(token) {
    const headers = { 'X-Admission-Token': token };

    const datesRes = http.get(`${BASE_URL}/api/slots/dates`, { headers, tags: { name: 'slot_dates' } });
    if (!expectStatus(datesRes, [200], 'slot_dates')) {
        return null;
    }
    const dates = (datesRes.json('data.dates') || []).filter((d) => d.isAvailable);
    if (dates.length === 0) {
        return SOLD_OUT;
    }
    const date = choose(dates).date;

    const slotsRes = http.get(`${BASE_URL}/api/slots?date=${date}`, {
        headers,
        tags: { name: 'slot_list' },
    });
    if (!expectStatus(slotsRes, [200], 'slot_list')) {
        return null;
    }
    const slots = (slotsRes.json('data.slots') || []).filter((s) => s.isAvailable);
    return slots.length === 0 ? SOLD_OUT : choose(slots).slotId;
}

// 반환값: 예약 ID, 확정되지 않았음이 확실하면 null, 서버 커밋 여부를 알 수 없으면 UNKNOWN
function confirmReservation(token, slotId) {
    const res = http.post(`${BASE_URL}/api/reservations`, JSON.stringify({ slotId }), {
        headers: { ...jsonHeaders(), 'X-Admission-Token': token },
        tags: { name: 'reservation_confirm' },
        responseCallback: OK_OR_CONFLICT,
    });
    markSessionExpired(res);
    if (res.status === 409) {
        const code = errorCode(res);
        if (code === 'RESERVATION_409_1') {
            soldOut.add(1); // 조회와 확정 사이에 마감됨 (정상 경쟁)
        } else {
            // QUEUE_409_2: 이전 반복의 예약이 남아 있음 (CLEANUP=false이거나 취소 실패)
            unexpected.add(1, { name: 'reservation_confirm', code });
        }
        return null;
    }
    if (!expectStatus(res, [201], 'reservation_confirm')) {
        // 연결 오류·타임아웃(status 0)이나 5xx는 서버가 이미 커밋했을 수 있다.
        return res.status === 0 || res.status >= 500 ? UNKNOWN : null;
    }
    const reservationId = res.json('data.reservationId');
    // 201인데 ID를 읽지 못하면 예약은 생겼지만 취소할 수 없으므로 결과 불명으로 처리한다.
    return reservationId || UNKNOWN;
}

// 반환값: 취소 성공 여부(이미 취소된 예약을 재시도에서 확인한 경우 포함).
// 실패하면 호출자가 예약 ID를 보존해 복구한다.
function cancelReservation(reservationId, isRetry = false) {
    const res = http.del(`${BASE_URL}/api/reservations/${reservationId}`, null, {
        headers: csrfHeader(),
        tags: { name: 'reservation_cancel' },
        // 재시도에서 받는 409(RESERVATION_409_2)는 정상 복구라 http_req_failed에서 뺀다.
        ...(isRetry ? { responseCallback: OK_OR_CONFLICT } : {}),
    });
    markSessionExpired(res);

    // 직전 취소가 서버에서는 성공했는데 응답만 유실된 경우: 이미 정리된 것으로 본다.
    // 다른 409 코드는 아래 expectStatus에서 계속 실패로 처리한다.
    if (isRetry && res.status === 409 && errorCode(res) === 'RESERVATION_409_2') {
        return true;
    }

    const ok = expectStatus(res, [200], 'reservation_cancel');
    if (!ok) {
        // 마지막 반복에서 실패해도 운영자가 남은 예약을 찾아 정리할 수 있게 남긴다.
        console.error(
            `[VU ${__VU}] 예약 취소 실패: reservationId=${reservationId} account=${usernameForVu()} ` +
            `status=${res.status} code=${errorCode(res) || 'none'}`,
        );
    }
    return ok;
}

function leaveQueue(browserId) {
    // 입장했지만 예약하지 못한 경우 자리를 바로 반납한다. 기록이 이미 없으면(404) 무시.
    http.del(`${QUEUE_URL}/api/queue`, null, {
        headers: { ...csrfHeader(), 'X-Browser-Id': browserId },
        tags: { name: 'queue_cancel' },
        responseCallback: http.expectedStatuses(200, 404),
    });
}

function refreshCsrf() {
    const res = http.get(`${BASE_URL}/api/auth/csrf`, { tags: { name: 'auth_csrf' } });
    if (!expectStatus(res, [200], 'auth_csrf')) {
        fail(`CSRF 토큰 조회 실패: ${res.status}`);
    }
    const token = res.json('data');
    if (!token?.headerName || !token.token) fail('CSRF 응답에 헤더 이름 또는 토큰이 없습니다.');
    csrf = token;
}

// ---------------------------------------------------------------------------
// 도우미
// ---------------------------------------------------------------------------

function csrfHeader() {
    return csrf ? { [csrf.headerName]: csrf.token } : {};
}

function jsonHeaders() {
    return { 'Content-Type': 'application/json', ...csrfHeader() };
}

function expectStatus(res, statuses, name) {
    const ok = check(res, { [`${name} ${statuses.join('/')}`]: (r) => statuses.includes(r.status) });
    if (!ok) {
        const code = errorCode(res) || 'none';
        unexpected.add(1, { name, status: String(res.status), code });
        if (loggedFailures < LOG_FAILURES) {
            loggedFailures++;
            const body = typeof res.body === 'string' ? res.body.substring(0, 200) : '';
            console.warn(`[VU ${__VU}] ${name} → ${res.status} ${code} ${body}`);
        }
    }
    return ok;
}

function errorCode(res) {
    try {
        return res.json('code');
    } catch (e) {
        return null;
    }
}

function choose(items) {
    return SLOT_PICK === 'first' ? items[0] : items[Math.floor(Math.random() * items.length)];
}

function uuidv4() {
    return 'xxxxxxxx-xxxx-4xxx-yxxx-xxxxxxxxxxxx'.replace(/[xy]/g, (c) => {
        const r = (Math.random() * 16) | 0;
        return (c === 'x' ? r : (r & 0x3) | 0x8).toString(16);
    });
}

function trimSlash(url) {
    return url.replace(/\/+$/, '');
}

function toInt(value, fallback) {
    const n = parseInt(value, 10);
    return Number.isNaN(n) ? fallback : n;
}

function toFloat(value, fallback) {
    const n = parseFloat(value);
    return Number.isNaN(n) ? fallback : n;
}

// 콘솔 요약과 함께 결과를 JSON으로 저장해 분리 전후를 비교한다.
export function handleSummary(data) {
    const stamp = new Date().toISOString().replace(/[:.]/g, '-');
    return {
        stdout: textSummary(data, { indent: ' ', enableColors: true }),
        [`loadtest/results/${LABEL}-${PROFILE}-${stamp}.json`]: JSON.stringify(data, null, 2),
    };
}
