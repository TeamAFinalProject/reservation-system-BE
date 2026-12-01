package com.asbg.backend.domain.queue;

import com.asbg.backend.domain.queue.repository.QueueRedisKeys;
import com.asbg.backend.domain.queue.service.QueueAdmissionScheduler;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.test.context.ActiveProfiles;
import tools.jackson.databind.JsonNode;
import tools.jackson.databind.json.JsonMapper;

import java.net.CookieManager;
import java.net.CookiePolicy;
import java.net.URI;
import java.net.http.HttpClient;
import java.net.http.HttpRequest;
import java.net.http.HttpResponse;
import java.time.Duration;
import java.util.Map;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CompletableFuture;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "spring.data.redis.host=127.0.0.1",
        "spring.data.redis.port=${VALKEY_PORT:6379}",
        "spring.data.redis.database=${QUEUE_TEST_VALKEY_DB:15}",
        "spring.datasource.url=jdbc:h2:mem:queue-cancel;MODE=PostgreSQL;DB_CLOSE_DELAY=-1",
        "app.queue.scheduler.enabled=false",
        "app.queue.admission-capacity=1"
})
@ActiveProfiles({"test", "valkey-test"})
@EnabledIfEnvironmentVariable(named = "RUN_VALKEY_TESTS", matches = "true")
class QueueCancelIntegrationTest {

    private static final String QUEUE = "/api/queue";

    @LocalServerPort
    private int port;

    @Autowired
    private JsonMapper json;

    @Autowired
    private StringRedisTemplate redis;

    @Autowired
    private QueueAdmissionScheduler scheduler;

    @BeforeEach
    void clearValkeyState() {
        Set<String> keys = redis.keys("asbg:*");
        if (keys != null && !keys.isEmpty()) {
            redis.delete(keys);
        }
    }

    @Test
    @DisplayName("대기 기록이 없으면 취소 요청에 404를 반환한다")
    void rejectsCancellationWithoutWaitingRecord() throws Exception {
        Browser browser = new Browser().loggedIn();

        expect(browser.cancel(browser.browserId), 404, "QUEUE_404_1");
    }

    @Test
    @DisplayName("CSRF 토큰이 없으면 취소를 거부하고 대기 기록을 유지한다")
    void requiresCsrfForCancellation() throws Exception {
        Browser browser = new Browser().loggedIn();
        browser.enter();

        expect(browser.send("DELETE", QUEUE, null, null, browser.browserId), 403, "COMMON_403");

        assertThat(redis.hasKey(QueueRedisKeys.waiting(browser.memberId))).isTrue();
    }

    @Test
    @DisplayName("같은 세션의 다른 탭이 취소하면 409를 반환하고 대기 기록을 유지한다")
    void rejectsCancellationFromAnotherTab() throws Exception {
        Browser browser = new Browser().loggedIn();
        browser.enter();
        Double heartbeat = redis.opsForZSet().score(QueueRedisKeys.HEARTBEAT, browser.member());
        assertThat(heartbeat).isNotNull();

        expect(browser.cancel(UUID.randomUUID().toString()), 409, "QUEUE_409_3");

        assertThat(redis.hasKey(QueueRedisKeys.waiting(browser.memberId))).isTrue();
        assertThat(redis.opsForZSet().rank(QueueRedisKeys.LINE, browser.member())).isZero();
        assertThat(redis.opsForZSet().score(QueueRedisKeys.HEARTBEAT, browser.member())).isEqualTo(heartbeat);
    }

    @Test
    @DisplayName("현재 탭에서 취소하면 대기 줄과 하트비트에서 제거된다")
    void cancelsWaitingMember() throws Exception {
        Browser browser = new Browser().loggedIn();
        browser.enter();

        JsonNode response = expect(browser.cancel(browser.browserId), 200, "COMMON_SUCCESS");

        assertThat(response.path("data").isNull()).isTrue();
        assertThat(redis.hasKey(QueueRedisKeys.waiting(browser.memberId))).isFalse();
        assertThat(redis.opsForZSet().rank(QueueRedisKeys.LINE, browser.member())).isNull();
        assertThat(redis.opsForZSet().score(QueueRedisKeys.HEARTBEAT, browser.member())).isNull();
        expect(browser.status(), 404, "QUEUE_404_1");
    }

    @Test
    @DisplayName("상태 조회와 취소가 다시 생성되지 않는다")
    void concurrentStatusDoesNotRestoreCancelledWaiting겹쳐도 취소된 대기 기록은 Record() throws Exception {
        Browser browser = new Browser().loggedIn();
        browser.enter();
        String csrf = browser.csrf();

        var status = browser.sendAsync("GET", QUEUE, null, null, browser.browserId);
        var cancel = browser.sendAsync("DELETE", QUEUE, null, csrf, browser.browserId);

        expect(cancel.join(), 200, "COMMON_SUCCESS");
        var statusResponse = status.join();
        if (statusResponse.statusCode() == 200) {
            expect(statusResponse, 200, "COMMON_SUCCESS");
        } else {
            expect(statusResponse, 404, "QUEUE_404_1");
        }
        assertThat(redis.hasKey(QueueRedisKeys.waiting(browser.memberId))).isFalse();
        assertThat(redis.opsForZSet().rank(QueueRedisKeys.LINE, browser.member())).isNull();
        assertThat(redis.opsForZSet().score(QueueRedisKeys.HEARTBEAT, browser.member())).isNull();
        expect(browser.status(), 404, "QUEUE_404_1");
    }

    @Test
    @DisplayName("입장 후 다른 탭에서 취소하면 토큰과 입장 자리를 유지한다")
    void preservesAdmissionWhenCancellationComesFromAnotherTab() throws Exception {
        Browser admitted = new Browser().loggedIn();
        admitted.enter();
        scheduler.admitWaitingMembers();
        String memberTokenKey = QueueRedisKeys.admissionByMember(admitted.memberId);
        String token = redis.opsForValue().get(memberTokenKey);
        assertThat(token).isNotBlank();
        Double admittedScore = redis.opsForZSet().score(QueueRedisKeys.ADMITTED, admitted.member());
        assertThat(admittedScore).isNotNull();
        Browser next = new Browser().loggedIn();
        next.enter();

        expect(admitted.cancel(UUID.randomUUID().toString()), 409, "QUEUE_409_3");
        scheduler.admitWaitingMembers();

        assertThat(redis.opsForValue().get(memberTokenKey)).isEqualTo(token);
        assertThat(redis.hasKey(QueueRedisKeys.admission(token))).isTrue();
        assertThat(redis.opsForZSet().score(QueueRedisKeys.ADMITTED, admitted.member())).isEqualTo(admittedScore);
        assertThat(redis.opsForZSet().rank(QueueRedisKeys.LINE, next.member())).isZero();
        assertThat(redis.hasKey(QueueRedisKeys.admissionByMember(next.memberId))).isFalse();
    }

    @Test
    @DisplayName("입장 후 취소하면 토큰이 회수되고 다음 대기자가 입장한다")
    void reclaimsTokenAndReleasesAdmissionSlot() throws Exception {
        Browser admitted = new Browser().loggedIn();
        admitted.enter();
        Browser next = new Browser().loggedIn();
        next.enter();
        scheduler.admitWaitingMembers();
        String memberTokenKey = QueueRedisKeys.admissionByMember(admitted.memberId);
        String token = redis.opsForValue().get(memberTokenKey);
        assertThat(token).isNotBlank();
        assertThat(redis.hasKey(QueueRedisKeys.admission(token))).isTrue();
        assertThat(redis.opsForZSet().score(QueueRedisKeys.ADMITTED, admitted.member())).isNotNull();
        assertThat(redis.opsForZSet().rank(QueueRedisKeys.LINE, next.member())).isZero();

        expect(admitted.cancel(admitted.browserId), 200, "COMMON_SUCCESS");

        assertThat(redis.hasKey(QueueRedisKeys.waiting(admitted.memberId))).isFalse();
        assertThat(redis.hasKey(memberTokenKey)).isFalse();
        assertThat(redis.hasKey(QueueRedisKeys.admission(token))).isFalse();
        assertThat(redis.opsForZSet().score(QueueRedisKeys.ADMITTED, admitted.member())).isNull();
        scheduler.admitWaitingMembers();
        assertThat(redis.opsForValue().get(QueueRedisKeys.admissionByMember(next.memberId))).isNotBlank();
        assertThat(redis.opsForZSet().score(QueueRedisKeys.ADMITTED, next.member())).isNotNull();
    }

    private JsonNode expect(HttpResponse<String> response, int status, String code) {
        assertThat(response.statusCode()).as(response.body()).isEqualTo(status);
        JsonNode body = json.readTree(response.body());
        assertThat(body.path("code").asString()).isEqualTo(code);
        return body;
    }

    private final class Browser {
        private final HttpClient client = HttpClient.newBuilder()
                .cookieHandler(new CookieManager(null, CookiePolicy.ACCEPT_ALL))
                .build();
        private final String browserId = UUID.randomUUID().toString();
        private long memberId;

        Browser loggedIn() throws Exception {
            String username = "queue_" + UUID.randomUUID().toString().replace("-", "");
            String credentials = json.writeValueAsString(Map.of("username", username, "password", "test1234!"));
            expect(send("POST", "/api/members", credentials, csrf(), null), 201, "COMMON_SUCCESS");
            var login = send("POST", "/api/auth/login", credentials, csrf(), null);
            memberId = expect(login, 200, "COMMON_SUCCESS").path("data").path("memberId").asLong();
            return this;
        }

        void enter() throws Exception {
            expect(send("POST", QUEUE, null, csrf(), browserId), 200, "COMMON_SUCCESS");
        }

        HttpResponse<String> status() throws Exception {
            return send("GET", QUEUE, null, null, browserId);
        }

        HttpResponse<String> cancel(String browserId) throws Exception {
            return send("DELETE", QUEUE, null, csrf(), browserId);
        }

        String member() {
            return Long.toString(memberId);
        }

        String csrf() throws Exception {
            var response = send("GET", "/api/auth/csrf", null, null, null);
            assertThat(response.statusCode()).as(response.body()).isEqualTo(200);
            return json.readTree(response.body()).path("data").path("token").asString();
        }

        HttpResponse<String> send(String method, String path, String payload, String csrf, String browserId)
                throws Exception {
            return client.send(request(method, path, payload, csrf, browserId), HttpResponse.BodyHandlers.ofString());
        }

        CompletableFuture<HttpResponse<String>> sendAsync(
                String method, String path, String payload, String csrf, String browserId) {
            return client.sendAsync(request(method, path, payload, csrf, browserId), HttpResponse.BodyHandlers.ofString());
        }

        private HttpRequest request(String method, String path, String payload, String csrf, String browserId) {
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
            return builder.method(method, body).build();
        }
    }
}
