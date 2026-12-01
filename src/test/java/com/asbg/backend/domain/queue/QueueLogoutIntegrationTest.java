package com.asbg.backend.domain.queue;

import com.asbg.backend.domain.member.event.SessionLogoutEvent;
import com.asbg.backend.domain.queue.repository.QueueRedisKeys;
import com.asbg.backend.domain.queue.service.QueueAdmissionScheduler;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.ApplicationEventPublisher;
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

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "spring.data.redis.host=127.0.0.1",
        "spring.data.redis.port=${VALKEY_PORT:6379}",
        "spring.data.redis.database=${QUEUE_TEST_VALKEY_DB:15}",
        "spring.datasource.url=jdbc:h2:mem:queue-logout;MODE=PostgreSQL;DB_CLOSE_DELAY=-1",
        "app.queue.scheduler.enabled=false"
})
@ActiveProfiles({"test", "valkey-test"})
@EnabledIfEnvironmentVariable(named = "RUN_VALKEY_TESTS", matches = "true")
class QueueLogoutIntegrationTest {

    private static final String QUEUE = "/api/queue";

    @LocalServerPort
    private int port;

    @Autowired
    private JsonMapper json;

    @Autowired
    private StringRedisTemplate redis;

    @Autowired
    private QueueAdmissionScheduler scheduler;

    @Autowired
    private ApplicationEventPublisher eventPublisher;

    @BeforeEach
    void clearValkeyState() {
        Set<String> keys = redis.keys("asbg:*");
        if (keys != null && !keys.isEmpty()) {
            redis.delete(keys);
        }
    }

    @Test
    @DisplayName("대기 중 로그아웃하면 줄과 하트비트에서 제거된다")
    void removesWaitingMemberOnLogout() throws Exception {
        Browser browser = new Browser().loggedIn();
        browser.enter();

        assertThat(browser.logout().statusCode()).isEqualTo(204);

        assertThat(redis.hasKey(QueueRedisKeys.waiting(browser.memberId))).isFalse();
        assertThat(redis.opsForZSet().rank(QueueRedisKeys.LINE, browser.member())).isNull();
        assertThat(redis.opsForZSet().score(QueueRedisKeys.HEARTBEAT, browser.member())).isNull();
    }

    @Test
    @DisplayName("입장 후 로그아웃하면 토큰과 입장 자리를 회수한다")
    void releasesAdmissionOnLogout() throws Exception {
        Browser browser = new Browser().loggedIn();
        browser.enter();
        // 자동 스케줄링을 끈 상태에서 실제 입장 스크립트를 한 번 실행한다.
        scheduler.admitWaitingMembers();
        String memberTokenKey = QueueRedisKeys.admissionByMember(browser.memberId);
        String token = redis.opsForValue().get(memberTokenKey);
        assertThat(token).isNotBlank();
        assertThat(redis.hasKey(QueueRedisKeys.admission(token))).isTrue();
        assertThat(redis.opsForZSet().score(QueueRedisKeys.ADMITTED, browser.member())).isNotNull();

        assertThat(browser.logout().statusCode()).isEqualTo(204);

        assertThat(redis.hasKey(QueueRedisKeys.waiting(browser.memberId))).isFalse();
        assertThat(redis.hasKey(memberTokenKey)).isFalse();
        assertThat(redis.hasKey(QueueRedisKeys.admission(token))).isFalse();
        assertThat(redis.opsForZSet().score(QueueRedisKeys.ADMITTED, browser.member())).isNull();
    }

    @Test
    @DisplayName("이전 세션의 로그아웃 이벤트가 늦게 처리되어도 새 세션의 대기 기록은 유지된다")
    void preservesNewSessionQueueRecordWhenOldLogoutEventArrives() throws Exception {
        Browser oldBrowser = new Browser().loggedIn();
        oldBrowser.enter();
        String waitingKey = QueueRedisKeys.waiting(oldBrowser.memberId);
        String oldSessionId = (String) redis.opsForHash().get(waitingKey, "sid");
        assertThat(oldSessionId).isNotBlank();
        assertThat(oldBrowser.logout().statusCode()).isEqualTo(204);

        Browser newBrowser = new Browser();
        newBrowser.logIn(oldBrowser.credentials);
        newBrowser.enter();
        String newSessionId = (String) redis.opsForHash().get(waitingKey, "sid");
        assertThat(newSessionId).isNotBlank().isNotEqualTo(oldSessionId);
        Double heartbeat = redis.opsForZSet().score(QueueRedisKeys.HEARTBEAT, newBrowser.member());
        assertThat(heartbeat).isNotNull();

        // 새 세션이 대기열에 진입한 뒤 이전 세션의 이벤트가 도착하는 순서를 재현한다.
        eventPublisher.publishEvent(new SessionLogoutEvent(oldBrowser.memberId, oldSessionId));

        assertThat(redis.opsForHash().get(waitingKey, "sid")).isEqualTo(newSessionId);
        assertThat(redis.opsForZSet().rank(QueueRedisKeys.LINE, newBrowser.member())).isZero();
        assertThat(redis.opsForZSet().score(QueueRedisKeys.HEARTBEAT, newBrowser.member())).isEqualTo(heartbeat);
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
        private String credentials;

        Browser loggedIn() throws Exception {
            String username = "queue_" + UUID.randomUUID().toString().replace("-", "");
            credentials = json.writeValueAsString(Map.of("username", username, "password", "test1234!"));
            expect(send("POST", "/api/members", credentials, csrf(), null), 201, "COMMON_SUCCESS");
            logIn(credentials);
            return this;
        }

        void logIn(String credentials) throws Exception {
            var login = send("POST", "/api/auth/login", credentials, csrf(), null);
            memberId = expect(login, 200, "COMMON_SUCCESS").path("data").path("memberId").asLong();
        }

        void enter() throws Exception {
            expect(send("POST", QUEUE, null, csrf(), browserId), 200, "COMMON_SUCCESS");
        }

        HttpResponse<String> logout() throws Exception {
            return send("POST", "/api/auth/logout", null, csrf(), null);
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
