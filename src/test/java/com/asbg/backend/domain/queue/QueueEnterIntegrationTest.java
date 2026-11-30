package com.asbg.backend.domain.queue;

import com.asbg.backend.domain.queue.repository.QueueRedisKeys;
import com.asbg.backend.domain.queue.repository.QueueRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.net.CookieManager;
import java.net.CookiePolicy;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.*;
import java.util.concurrent.*;
import java.util.stream.LongStream;

import static org.assertj.core.api.Assertions.assertThat;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.doAnswer;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {  // 톰캣을 빈 포트에 띄움
        "spring.data.redis.host=127.0.0.1",
        "spring.data.redis.port=${VALKEY_PORT:6379}",
        "spring.datasource.url=jdbc:h2:mem:queue-enter;MODE=PostgreSQL;DB_CLOSE_DELAY=-1"
})
@ActiveProfiles({"test", "valkey-test"})
@EnabledIfEnvironmentVariable(named = "RUN_VALKEY_TESTS", matches = "true")
public class QueueEnterIntegrationTest {

    private static final String PASSWORD = "test1234!";
    private static final String QUEUE = "/api/queue";

    @LocalServerPort
    private int port;

    @Autowired
    private JsonMapper json;

    @Autowired
    private StringRedisTemplate redis;

    @MockitoSpyBean
    private QueueRepository queueRepository;

    @BeforeEach
    void clearValkeyState() {
        // 매 시작 전 key 전부 비우기
        Set<String> keys = redis.keys("asbg:*");
        if (keys != null && !keys.isEmpty()) {
            redis.delete(keys);
        }
    }

    @Test
    @DisplayName("진입 순서대로 대기하고 sid/browserId를 저장하며 정해진 응답 형식을 반환한다")
    void entersAtTheBackAndReportsPeopleAhead() throws Exception {
        // given
        Browser first = new Browser().loggedIn();
        Browser second = new Browser().loggedIn();

        // when, then
        expectQueued(first.enter(), 0);
        expectQueued(second.enter(), 1);

        Map<Object, Object> waiting = redis.opsForHash().entries(QueueRedisKeys.waiting(first.memberId));
        assertThat(waiting)
                .containsEntry("sid", first.sessionId())
                .containsEntry("browserId", first.browserId);
        assertThat(redis.opsForZSet().score(QueueRedisKeys.HEARTBEAT, member(first))).isNotNull();
    }

    @Test
    @DisplayName("같은 탭 재진입, 새로고침, 재시도 시 대기 1건만 남고 맨 뒤로 이동한다")
    void reEnteringFromTheSameTabMovesToTheBack() throws Exception {
        // given
        Browser first = new Browser().loggedIn();
        Browser second = new Browser().loggedIn();

        // when
        first.enter();
        second.enter();

        // then
        expectQueued(first.enter(), 1);
        assertThat(redis.opsForZSet().size(QueueRedisKeys.LINE)).isEqualTo(2);
        assertThat(redis.opsForZSet().rank(QueueRedisKeys.LINE, member(second))).isZero();
    }

    @Test
    @DisplayName("새 탭 진입 시 맨 뒤로 이동하고 새 탭이 기록의 주인이 된다")
    void enteringFromANewTabMovesToTheBackAndTakesOwnership() throws Exception {
        // given
        Browser first = new Browser().loggedIn();
        Browser second = new Browser().loggedIn();
        String newTab = UUID.randomUUID().toString();

        // when
        first.enter();
        second.enter();

        // then
        expectQueued(first.enter(newTab), 1);
        assertThat(redis.opsForHash().get(QueueRedisKeys.waiting(first.memberId), "browserId")).isEqualTo(newTab);
    }

    @Test
    @DisplayName("입장 상태에서 재진입 시 입장 토큰과 슬롯을 회수하고 맨 뒤로 보낸다")
    void reclaimsAdmissionWhenReEntering() throws Exception {
        // given
        Browser browser = new Browser().loggedIn();
        String token = "test-admission-token";

        // 입장된 상태 세팅
        redis.opsForValue().set(QueueRedisKeys.admission(token), member(browser));
        redis.opsForValue().set(QueueRedisKeys.admissionByMember(browser.memberId), token);
        redis.opsForZSet().add(QueueRedisKeys.ADMITTED, member(browser), 0);

        // when, then
        expectQueued(browser.enter(), 0);
        assertThat(redis.hasKey(QueueRedisKeys.admission(token))).isFalse();
        assertThat(redis.hasKey(QueueRedisKeys.admissionByMember(browser.memberId))).isFalse();
        assertThat(redis.opsForZSet().score(QueueRedisKeys.ADMITTED, member(browser))).isNull();
    }

    @Test
    @DisplayName("예약 완료자는 409로 거부하고 대기열에는 아무것도 남지 않는다")
    void rejectsAMemberWhoAlreadyReserved() throws Exception {
        // given
        Browser browser = new Browser().loggedIn();
        redis.opsForValue().set(QueueRedisKeys.reserved(browser.memberId), "1"); // 예약된 상태 세팅

        // when, then
        expect(browser.enter(), 409, "QUEUE_409_2");
        assertThat(redis.opsForZSet().size(QueueRedisKeys.LINE)).isZero();
        assertThat(redis.hasKey(QueueRedisKeys.waiting(browser.memberId))).isFalse();
    }

    @Test
    @DisplayName("X-Browser-Id를 검증하고 누락/형식 오류는 400 에러 반환, 대문자는 소문자로 정규화한다")
    void validatesAndNormalizesTheBrowserId() throws Exception {
        // given
        Browser browser = new Browser().loggedIn();

        // when, then
        // 애플리케이션 검증 (Spring까지 도달했으나 JSON 400)
        for (String invalid : new String[]{null, "not-a-uuid", "1-2-3-4-5", "a".repeat(37)}) {
            expect(browser.enter(invalid), 400, "COMMON_400");
        }
        // 서버 헤더 한도 초과 (Spring 이전 거절)
        assertThat(browser.enter("a".repeat(10_000)).statusCode()).isEqualTo(400);
        assertThat(redis.opsForZSet().size(QueueRedisKeys.LINE)).isZero();

        // given
        String upper = UUID.randomUUID().toString().toUpperCase(Locale.ROOT);

        // when, then
        expectQueued(browser.enter(upper), 0);
        assertThat(redis.opsForHash().get(QueueRedisKeys.waiting(browser.memberId), "browserId"))
                .isEqualTo(upper.toLowerCase(Locale.ROOT));
    }

    @Test
    @DisplayName("미인증 요청 시 401, CSRF 없으면 403을 반환한다")
    void requiresLoginAndCsrf() throws Exception {
        // given, when, then
        expect(new Browser().enter(), 401, "COMMON_401");

        // given
        Browser browser = new Browser().loggedIn();

        // when, then
        expect(browser.send("POST", QUEUE, null, null, browser.browserId), 403, "COMMON_403");
        assertThat(redis.opsForZSet().size(QueueRedisKeys.LINE)).isZero();
    }

    @Test
    @DisplayName("다른 곳에서 같은 계정으로 로그인하면 기존 세션의 순번과 입장 토큰을 회수한다")
    void removesReplacedSessionFromQueueOnRelogin() throws Exception {
        // given
        Browser first = new Browser().loggedIn();
        Browser other = new Browser().loggedIn();

        expect(first.enter(), 200, "COMMON_SUCCESS");
        expect(other.enter(), 200, "COMMON_SUCCESS");

        String token = "replaced-token";
        redis.opsForValue().set(QueueRedisKeys.admissionByMember(first.memberId), token);
        redis.opsForHash().put(QueueRedisKeys.admission(token), "memberId", member(first));
        redis.opsForZSet().add(QueueRedisKeys.ADMITTED, member(first), Long.MAX_VALUE);

        // when: 같은 계정으로 다른 브라우저 로그인
        new Browser().loggedInAs(first.username);

        // then
        assertThat(redis.hasKey(QueueRedisKeys.waiting(first.memberId))).isFalse();
        assertThat(redis.opsForZSet().score(QueueRedisKeys.LINE, member(first))).isNull();
        assertThat(redis.opsForZSet().score(QueueRedisKeys.HEARTBEAT, member(first))).isNull();
        assertThat(redis.opsForZSet().score(QueueRedisKeys.ADMITTED, member(first))).isNull();
        assertThat(redis.hasKey(QueueRedisKeys.admissionByMember(first.memberId))).isFalse();
        assertThat(redis.hasKey(QueueRedisKeys.admission(token))).isFalse();
        assertThat(redis.opsForZSet().rank(QueueRedisKeys.LINE, member(other))).isZero();
    }

    @Test
    @DisplayName("진입 처리 도중 세션이 교체되면 방금 쓴 대기 기록을 되돌리고 401을 반환한다")
    void revertsEntryWhenSessionIsReplacedDuringEntry() throws Exception {
        // given
        Browser browser = new Browser().loggedIn();
        String activeKey = "asbg:auth:active:{" + browser.memberId + "}";
        doAnswer(invocation -> {
            Object result = invocation.callRealMethod();
            redis.opsForValue().set(activeKey, "replacing-session");
            return result;
        }).when(queueRepository).enter(anyLong(), anyString(), anyString(), isNull());

        // when, then
        expect(browser.enter(), 401, "MEMBER_401_3");
        assertThat(redis.hasKey(QueueRedisKeys.waiting(browser.memberId))).isFalse();
        assertThat(redis.opsForZSet().score(QueueRedisKeys.LINE, member(browser))).isNull();
    }

    @Test
    @DisplayName("N명이 동시 진입해도 순번이 0..N-1로 겹치지 않는다")
    void givesUniquePositionsUnderConcurrentEntry() throws Exception {
        // given
        int count = 20;

        ArrayList<Browser> browsers = new ArrayList<>();
        for (int i = 0; i < count; i++) {
            browsers.add(new Browser().loggedIn());
        }
        ArrayList<String> tokens = new ArrayList<>();
        for (Browser browser : browsers) {
            tokens.add(browser.csrf());
        }
        ArrayList<Long> positions = new ArrayList<>();

        // when
        try (ExecutorService executor = Executors.newVirtualThreadPerTaskExecutor()) {
            CountDownLatch countDownLatch = new CountDownLatch(1);
            ArrayList<Future<HttpResponse<String>>> futures = new ArrayList<>();

            for (int i = 0; i < count; i++) {
                Browser browser = browsers.get(i);
                String token = tokens.get(i);
                futures.add(executor.submit(() -> {
                    // 가상 스레드에서 20개 요청 대기
                    countDownLatch.await();
                    return browser.send("POST", QUEUE, null, token, browser.browserId);
                }));
            }

            countDownLatch.countDown();
            for (var future : futures) {
                HttpResponse response = future.get(15, TimeUnit.SECONDS);
                expect(response, 200, "COMMON_SUCCESS");
                positions.add(body(response).path("data").path("aheadCount").asLong());
            }
        }

        // then
        assertThat(positions).containsExactlyInAnyOrderElementsOf(LongStream.range(0, count).boxed().toList());
        assertThat(redis.opsForZSet().size(QueueRedisKeys.LINE)).isEqualTo(count);
    }

    @Test
    @DisplayName("지연된 이전 요청이 새 세션의 기록을 건드리지 않는다")
    void staleSessionDoesNotTouchTheNewSessionsRecord() throws Exception {
        // given: 요청이 지연되는 동안 새 세션이 로그인하고 먼저 대기열에 진입
        Browser browser = new Browser().loggedIn();
        String activeKey = "asbg:auth:active:{" + browser.memberId + "}";
        doAnswer(invocation -> {
            redis.opsForValue().set(activeKey, "new-session");
            redis.opsForHash().put(QueueRedisKeys.waiting(browser.memberId), "sid", "new-session");
            redis.opsForZSet().add(QueueRedisKeys.LINE, member(browser), 1);
            return invocation.callRealMethod();
        }).when(queueRepository).enter(anyLong(), anyString(), anyString(), isNull());

        // when, then
        expect(browser.enter(), 401, "MEMBER_401_3");
        assertThat(redis.opsForHash().get(QueueRedisKeys.waiting(browser.memberId), "sid")).isEqualTo("new-session");
        assertThat(redis.opsForZSet().score(QueueRedisKeys.LINE, member(browser))).isEqualTo(1.0);
    }

    @Test
    @DisplayName("활성 세션은 남아 있던 이전 기록을 넘겨받는다")
    void activeSessionTakesOverALeftoverRecord() throws Exception {
        Browser browser = new Browser().loggedIn();
        redis.opsForHash().put(QueueRedisKeys.waiting(browser.memberId), "sid", "old-session");

        expectQueued(browser.enter(), 0);
        assertThat(redis.opsForHash().get(QueueRedisKeys.waiting(browser.memberId), "sid")).isEqualTo(browser.sessionId());
    }

    // ============== 헬퍼 메서드 ==============

    /**
     * 응답 JSON의 필드 4개 한번에 검증
     */
    private void expectQueued(HttpResponse<String> response, long aheadCount) {
        expect(response, 200, "COMMON_SUCCESS");
        var body = body(response);
        assertThat(body.path("message").asString()).isEqualTo("요청에 성공했습니다.");
        var data = body.path("data");
        assertThat(data.path("aheadCount").asLong()).isEqualTo(aheadCount);
        assertThat(data.path("canEnter").asBoolean()).isFalse();
        assertThat(data.path("admissionToken").isNull()).isTrue();
        assertThat(data.path("admissionExpiresAt").isNull()).isTrue();
    }

    private void expect(HttpResponse<String> response, int status, String code) {
        assertThat(response.statusCode()).as(response.body()).isEqualTo(status);
        assertThat(body(response).path("code").asString()).isEqualTo(code);
    }

    private JsonNode body(HttpResponse<String> response) {
        return json.readTree(response.body());
    }

    /**
     * Redis ZSET의 멤버로 long memberId를 조회하기 위해 문자열로 바꿈
     */
    private static String member(Browser browser) {
        return Long.toString(browser.memberId);
    }

    private final class Browser {
        private final HttpClient client = HttpClient.newBuilder()
                .cookieHandler(new CookieManager(null, CookiePolicy.ACCEPT_ALL))
                .build();
        private final String browserId = UUID.randomUUID().toString();
        private long memberId;
        private String username;

        /**
         * 회원가입 후 로그인 상태의 브라우저를 리턴
         */
        Browser loggedIn() throws Exception {
            String newUsername = "queue_" + UUID.randomUUID().toString().replace("-", "");
            String credentials = json.writeValueAsString(Map.of("username", newUsername, "password", PASSWORD));
            expect(send("POST", "/api/members", credentials, csrf(), null), 201, "COMMON_SUCCESS");
            return loggedInAs(newUsername);
        }

        /**
         * 이미 가입한 계정으로 로그인 (다른 기기 로그인 재현)
         */
        Browser loggedInAs(String username) throws Exception {
            String credentials = json.writeValueAsString(Map.of("username", username, "password", PASSWORD));
            var login = send("POST", "/api/auth/login", credentials, csrf(), null);
            expect(login, 200, "COMMON_SUCCESS");
            this.username = username;
            memberId = body(login).path("data").path("memberId").asLong();
            return this;
        }

        /**
         * 대기열 입장 API에 요청 전송
         */
        HttpResponse<String> enter() throws Exception {
            return enter(browserId);
        }

        /**
         * 대기열 입장 API에 요청 전송
         *
         * @param browserId 요청 시 브라우저 ID 지정
         */
        HttpResponse<String> enter(String browserId) throws Exception {
            return send("POST", QUEUE, null, csrf(), browserId);
        }

        String csrf() throws Exception {
            var response = send("GET", "/api/auth/csrf", null, null, null);
            return body(response).path("data").path("token").asString();
        }

        String sessionId() {
            var cookie = ((CookieManager) client.cookieHandler().orElseThrow()).getCookieStore().getCookies()
                    .stream().filter(c -> c.getName().equals("ASBG_SESSION")).findFirst().orElseThrow();
            return new String(Base64.getDecoder().decode(cookie.getValue()), StandardCharsets.UTF_8);
        }

        HttpResponse<String> send(String method, String path, String payload, String csrf, String browserId)
                throws Exception {
            var builder = HttpRequest.newBuilder(URI.create("http://127.0.0.1:" + port + path))
                    .timeout(Duration.ofSeconds(10));
            if (csrf != null) {
                builder.header("X-CSRF-TOKEN", csrf);
            }
            if (browserId != null) {
                builder.header("X-Browser-Id", browserId);
            }
            if (payload != null) {
                builder.header("Content-Type", "application/json");
            }
            var body = payload == null ? HttpRequest.BodyPublishers.noBody() : HttpRequest.BodyPublishers.ofString(payload);
            return client.send(builder.method(method, body).build(), HttpResponse.BodyHandlers.ofString());
        }
    }
}
