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
import java.time.Instant;
import java.util.Map;
import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "spring.data.redis.host=127.0.0.1",
        "spring.data.redis.port=${VALKEY_PORT:6379}",
        "spring.data.redis.database=${QUEUE_TEST_VALKEY_DB:15}",
        "spring.datasource.url=jdbc:h2:mem:queue-status;MODE=PostgreSQL;DB_CLOSE_DELAY=-1",
        "app.queue.scheduler.enabled=false"
})
@ActiveProfiles({"test", "valkey-test"})
@EnabledIfEnvironmentVariable(named = "RUN_VALKEY_TESTS", matches = "true")
class QueueStatusIntegrationTest {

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
    @DisplayName("대기 기록이 없는 회원의 조회는 404를 반환한다")
    void rejectsStatusForMemberNotInQueue() throws Exception {
        Browser browser = new Browser().loggedIn();

        expect(browser.status(), 404, "QUEUE_404_1");
    }

    @Test
    @DisplayName("대기 중 조회하면 내 앞 대기 인원 수를 반환하고 하트비트를 갱신한다")
    void reportsPeopleAheadAndRefreshesHeartbeat() throws Exception {
        new Browser().loggedIn().enter();
        Browser browser = new Browser().loggedIn();
        browser.enter();
        redis.opsForZSet().add(QueueRedisKeys.HEARTBEAT, browser.member(), 1);

        JsonNode data = expect(browser.status(), 200, "COMMON_SUCCESS").path("data");

        assertThat(data.path("aheadCount").asLong()).isEqualTo(1);
        assertThat(data.path("canEnter").asBoolean()).isFalse();
        assertThat(data.path("admissionToken").isNull()).isTrue();
        assertThat(data.path("admissionExpiresAt").isNull()).isTrue();
        assertThat(redis.opsForZSet().score(QueueRedisKeys.HEARTBEAT, browser.member())).isGreaterThan(1.0);
    }

    @Test
    @DisplayName("저장된 탭 ID가 비어 있으면 첫 조회를 보낸 탭에 대기 기록을 연결한다")
    void bindsEmptyBrowserIdOnFirstStatusRequest() throws Exception {
        Browser browser = new Browser().loggedIn();
        browser.enter();
        String waitingKey = QueueRedisKeys.waiting(browser.memberId);
        redis.opsForHash().put(waitingKey, "browserId", "");

        expect(browser.status(), 200, "COMMON_SUCCESS");

        assertThat(redis.opsForHash().get(waitingKey, "browserId")).isEqualTo(browser.browserId);
        expect(browser.send("GET", QUEUE, null, null, UUID.randomUUID().toString()), 409, "QUEUE_409_3");
    }

    @Test
    @DisplayName("같은 세션의 다른 탭은 상태 조회가 거부되고 하트비트는 유지된다")
    void rejectsAnotherTabWithoutRefreshingHeartbeat() throws Exception {
        Browser browser = new Browser().loggedIn();
        browser.enter();
        Double heartbeat = redis.opsForZSet().score(QueueRedisKeys.HEARTBEAT, browser.member());

        expect(browser.send("GET", QUEUE, null, null, UUID.randomUUID().toString()), 409, "QUEUE_409_3");

        assertThat(redis.opsForZSet().score(QueueRedisKeys.HEARTBEAT, browser.member())).isEqualTo(heartbeat);
    }

    @Test
    @DisplayName("입장 가능 상태에서 발급된 토큰과 만료 시각을 반환한다")
    void returnsIssuedTokenAndExpiration() throws Exception {
        Browser browser = new Browser().loggedIn();
        browser.enter();
        scheduler.admitWaitingMembers();
        String token = redis.opsForValue().get(QueueRedisKeys.admissionByMember(browser.memberId));
        assertThat(token).isNotBlank();
        Object expiresAt = redis.opsForHash().get(QueueRedisKeys.admission(token), "expiresAt");
        assertThat(expiresAt).isInstanceOf(String.class);

        JsonNode data = expect(browser.status(), 200, "COMMON_SUCCESS").path("data");

        assertThat(data.path("aheadCount").asLong()).isZero();
        assertThat(data.path("canEnter").asBoolean()).isTrue();
        assertThat(data.path("admissionToken").asString()).isEqualTo(token);
        assertThat(Instant.parse(data.path("admissionExpiresAt").asString()))
                .isEqualTo(Instant.ofEpochMilli(Long.parseLong((String) expiresAt)));
        assertThat(redis.opsForZSet().score(QueueRedisKeys.HEARTBEAT, browser.member())).isNull();
    }

    @Test
    @DisplayName("입장 자리에서 빠진 뒤에도 만료된 토큰 기록이 있으면 403을 반환한다")
    void rejectsExpiredTokenAfterAdmissionSlotIsReleased() throws Exception {
        Browser browser = new Browser().loggedIn();
        browser.enter();
        scheduler.admitWaitingMembers();
        String token = redis.opsForValue().get(QueueRedisKeys.admissionByMember(browser.memberId));
        assertThat(token).isNotBlank();
        redis.opsForHash().put(QueueRedisKeys.admission(token), "expiresAt", "1");
        redis.opsForZSet().remove(QueueRedisKeys.ADMITTED, browser.member());

        expect(browser.status(), 403, "QUEUE_403_2");

        assertThat(redis.hasKey(QueueRedisKeys.waiting(browser.memberId))).isTrue();
    }

    @Test
    @DisplayName("줄과 토큰 기록이 모두 없으면 남은 대기 기록을 정리하고 404를 반환한다")
    void removesWaitingRecordWithoutLineOrToken() throws Exception {
        Browser browser = new Browser().loggedIn();
        browser.enter();
        redis.opsForZSet().remove(QueueRedisKeys.LINE, browser.member());
        redis.opsForZSet().remove(QueueRedisKeys.HEARTBEAT, browser.member());

        expect(browser.status(), 404, "QUEUE_404_1");

        assertThat(redis.hasKey(QueueRedisKeys.waiting(browser.memberId))).isFalse();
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
