package com.asbg.backend.domain.member;

import com.asbg.backend.domain.member.domain.Member;
import com.asbg.backend.domain.member.domain.MemberPrincipal;
import com.asbg.backend.domain.member.repository.MemberRepository;
import com.asbg.backend.domain.member.service.MemberService;
import com.asbg.backend.global.config.SessionStoreConfig;
import com.asbg.backend.global.security.ActiveMemberSessions;
import jakarta.servlet.http.HttpServletRequest;
import org.hibernate.exception.ConstraintViolationException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.web.server.LocalServerPort;
import org.springframework.context.annotation.Import;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.data.redis.RedisConnectionFailureException;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.security.core.context.SecurityContext;
import org.springframework.security.crypto.password.PasswordEncoder;
import org.springframework.security.web.context.SecurityContextRepository;
import org.springframework.session.Session;
import org.springframework.session.SessionRepository;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoSpyBean;
import org.springframework.transaction.support.TransactionSynchronization;
import org.springframework.transaction.support.TransactionSynchronizationManager;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;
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
import java.util.Base64;
import java.util.UUID;
import java.util.concurrent.*;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicReference;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
import static org.awaitility.Awaitility.await;
import static org.mockito.ArgumentMatchers.*;
import static org.mockito.Mockito.doAnswer;
import static org.mockito.Mockito.doThrow;
import static org.springframework.security.web.context.HttpSessionSecurityContextRepository.SPRING_SECURITY_CONTEXT_KEY;

@SpringBootTest(webEnvironment = SpringBootTest.WebEnvironment.RANDOM_PORT, properties = {
        "spring.data.redis.host=127.0.0.1",
        "spring.data.redis.port=${VALKEY_PORT:6379}",
        "spring.datasource.url=${AUTH_TEST_DB_URL:jdbc:h2:mem:member-auth;MODE=PostgreSQL;DB_CLOSE_DELAY=-1}",
        "spring.datasource.username=${AUTH_TEST_DB_USERNAME:sa}",
        "spring.datasource.password=${AUTH_TEST_DB_PASSWORD:}",
        "app.auth.idle-timeout=4s",
        "app.auth.absolute-timeout=8s",
        "app.cors.allowed-origins=https://frontend.example.test"
})
@ActiveProfiles({"test", "valkey-test"})
@EnabledIfEnvironmentVariable(named = "RUN_VALKEY_TESTS", matches = "true")
@Import(MemberAuthenticationIntegrationTest.ProtectedEndpoint.class)
class MemberAuthenticationIntegrationTest {
    private static final String PASSWORD = "test1234!";
    private static final String CSRF = "/api/auth/csrf";
    private static final String REGISTER = "/api/members";
    private static final String LOGIN = "/api/auth/login";
    private static final String LOGOUT = "/api/auth/logout";
    private static final String WITHDRAW = "/api/members/me";
    private static final String PROTECTED = "/integration/protected";
    private static final String ORIGIN = "https://frontend.example.test";

    @LocalServerPort
    private int port;

    @Autowired
    private JsonMapper json;

    @Autowired
    private MemberRepository members;

    @MockitoSpyBean
    private PasswordEncoder passwords;

    @Autowired
    private StringRedisTemplate redis;

    @MockitoSpyBean
    private SessionRepository<?> sessions;

    @MockitoSpyBean
    private ActiveMemberSessions activeSessions;

    @MockitoSpyBean
    private MemberService memberService;

    @MockitoSpyBean
    private SecurityContextRepository contextRepository;

    @Autowired
    private JdbcTemplate jdbc;

    @BeforeEach
    void clearValkeyState() {
        var keys = redis.keys("asbg:*");
        if (keys != null && !keys.isEmpty()) {
            redis.delete(keys);
        }
    }

    @Test
    void registersNormalizedMemberAndStoresOnlyHash() throws Exception {
        var browser = new Browser();
        String username = username();
        var response = browser.write("POST", REGISTER, credentials(username.toUpperCase(java.util.Locale.ROOT), PASSWORD));
        expect(response, 201, "COMMON_SUCCESS");
        assertThat(body(response).path("data").path("username").asString()).isEqualTo(username);
        assertThat(response.body()).doesNotContain(PASSWORD, "password");
        var member = members.findByUsername(username).orElseThrow();
        assertThat(member.getCreatedAt()).isNotNull();
        assertThat(member.getPassword()).isNotEqualTo(PASSWORD);
        assertThat(passwords.matches(PASSWORD, member.getPassword())).isTrue();
        expect(browser.get(PROTECTED), 401, "COMMON_401");
        expect(browser.write("POST", REGISTER, credentials(username, PASSWORD)), 409, "MEMBER_409_1");
    }

    @Test
    void validatesCredentialsWithoutLeakingInputs() throws Exception {
        var browser = new Browser();
        for (String payload : new String[]{"{}", credentials("a!", PASSWORD),
                credentials(username(), "가".repeat(25))}) {
            expect(browser.write("POST", REGISTER, payload), 400, "COMMON_400");
        }
        expect(browser.write("POST", REGISTER, "{"), 400, "COMMON_400_BODY");
        expect(browser.write("POST", REGISTER, credentials(username(), "가".repeat(24))), 201, "COMMON_SUCCESS");
        var shortPassword = browser.write("POST", REGISTER, credentials(username(), "short"));
        expect(shortPassword, 400, "COMMON_400");
        assertThat(body(shortPassword).path("data").path("errors").get(0).path("field").asString())
                .isEqualTo("password");
    }

    @Test
    void verifiesExistingPasswordsIndependentlyOfTheRegistrationPolicy() throws Exception {
        String username = username();
        String legacyPassword = "legacy";
        members.saveAndFlush(new Member(username, passwords.encode(legacyPassword)));

        var browser = new Browser();
        expect(browser.write("POST", LOGIN, credentials(username, legacyPassword)), 200, "COMMON_SUCCESS");
        expectEmpty(browser.write("DELETE", WITHDRAW, password(legacyPassword)));
        assertThat(members.findByUsername(username)).isEmpty();
    }

    @Test
    void protectsDatabaseUniquenessUnderConcurrentRegistrations() throws Exception {
        String username = username();
        String racePassword = "race1234!";
        var beforeInsert = new CyclicBarrier(2);
        // Password encoding runs after the existence check and before the insert.
        doAnswer(invocation -> {
            beforeInsert.await(5, TimeUnit.SECONDS);
            return invocation.callRealMethod();
        }).when(passwords).encode(racePassword);

        var responses = concurrently(
                () -> new Browser().write("POST", REGISTER, credentials(username, racePassword)),
                () -> new Browser().write("POST", REGISTER, credentials(username, racePassword)));
        assertThat(responses).extracting(HttpResponse::statusCode).containsExactlyInAnyOrder(201, 409);
        var conflict = responses.stream().filter(response -> response.statusCode() == 409).findFirst().orElseThrow();
        expect(conflict, 409, "MEMBER_409_1");
        assertThat(jdbc.queryForObject("SELECT COUNT(*) FROM member WHERE username = ?", Long.class, username))
                .isEqualTo(1L);
    }

    @Test
    void reportsTheMemberUsernameConstraintFromTheDatabase() throws Exception {
        String username = register();
        assertThatThrownBy(() -> members.saveAndFlush(new Member(username, passwords.encode(PASSWORD))))
                .isInstanceOf(DataIntegrityViolationException.class)
                .cause().isInstanceOfSatisfying(ConstraintViolationException.class, constraint -> {
                    assertThat(constraint.getSQLState()).isEqualTo("23505");
                    assertThat(constraint.getConstraintName()).matches(
                            "uk_member_username|PUBLIC\\.UK_MEMBER_USERNAME INDEX "
                            + "PUBLIC\\.UK_MEMBER_USERNAME_INDEX_[0-9]+");
                });
    }

    @Test
    void givesSameResponseForUnknownUsernameAndWrongPassword() throws Exception {
        String username = register();
        var browser = new Browser();
        var unknown = browser.write("POST", LOGIN, credentials(username(), PASSWORD));
        var wrongPassword = browser.write("POST", LOGIN, credentials(username, "incorrect"));
        expect(unknown, 401, "MEMBER_401_1");
        assertThat(wrongPassword.statusCode()).isEqualTo(401);
        assertThat(wrongPassword.body()).isEqualTo(unknown.body());
    }

    @Test
    void rotatesSessionAndCsrfTokenAndRotatesAgainOnRelogin() throws Exception {
        String username = register();
        var browser = new Browser();
        String token = browser.csrf();
        String anonymousCookie = browser.cookie();
        var login = browser.send("POST", LOGIN, credentials(username.toUpperCase(java.util.Locale.ROOT), PASSWORD), token);
        expect(login, 200, "COMMON_SUCCESS");
        assertThat(login.body()).doesNotContain(PASSWORD, "sessionId", "token");
        String setCookie = login.headers().firstValue("Set-Cookie").orElseThrow();
        assertThat(setCookie).contains("ASBG_SESSION=", "Path=/", "HttpOnly", "SameSite=Lax").doesNotContain("Secure", "Domain");
        assertThat(browser.cookie()).isNotEqualTo(anonymousCookie);
        long memberId = body(login).path("data").path("memberId").asLong();
        String sessionId = browser.sessionId();
        assertThat(redis.hasKey(SessionStoreConfig.SESSION_NAMESPACE + ":sessions:" + sessionId)).isTrue();
        assertThat(redis.opsForValue().get(activeKey(memberId))).isEqualTo(sessionId);
        var context = sessions.findById(sessionId).<org.springframework.security.core.context.SecurityContext>
                getAttribute("SPRING_SECURITY_CONTEXT");
        assertThat(context.getAuthentication().getPrincipal()).isEqualTo(new MemberPrincipal(memberId, username));
        assertThat(context.getAuthentication().getCredentials()).isNull();
        assertThat(sessions.findById(browser.decode(anonymousCookie))).isNull();
        expect(browser.send("POST", LOGOUT, null, token), 403, "COMMON_403");
        expect(browser.get(PROTECTED), 200, null);
        expect(browser.write("POST", LOGIN, credentials(username, PASSWORD)), 200, "COMMON_SUCCESS");

        String rotated = browser.sessionId();
        assertThat(rotated).isNotEqualTo(sessionId);
        assertThat(sessions.findById(sessionId)).isNull();
        assertThat(redis.opsForValue().get(activeKey(memberId))).isEqualTo(rotated);
        expect(browser.get(PROTECTED), 200, null);
    }

    @Test
    void replacesOtherBrowserOnlyAfterCheckingCredentialsAndPreventsAccountSwitch() throws Exception {
        String username = register();
        String other = register();
        var first = new Browser();
        var second = new Browser();

        var login = first.write("POST", LOGIN, credentials(username, PASSWORD));
        expect(login, 200, "COMMON_SUCCESS");

        long memberId = body(login).path("data").path("memberId").asLong();
        expect(second.write("POST", LOGIN, credentials(username, "incorrect")), 401, "MEMBER_401_1");
        expect(first.get(PROTECTED), 200, null);

        expect(first.write("POST", LOGIN, credentials(other, PASSWORD)), 409, "MEMBER_409_2");

        expect(second.write("POST", LOGIN, credentials(username, PASSWORD)), 200, "COMMON_SUCCESS");
        assertThat(redis.opsForValue().get(activeKey(memberId))).isEqualTo(second.sessionId());

        expect(first.get(PROTECTED), 401, "MEMBER_401_3");
        expect(first.get(PROTECTED), 401, "COMMON_401");
        expect(second.get(PROTECTED), 200, null);
    }

    @Test
    void leavesExactlyOneActiveSessionUnderConcurrentLogin() throws Exception {
        // given
        String username = register();
        var first = new Browser();
        var second = new Browser();
        String firstToken = first.csrf();
        String secondToken = second.csrf();

        // when
        var responses = concurrently(
                () -> first.send("POST", LOGIN, credentials(username, PASSWORD), firstToken),
                () -> second.send("POST", LOGIN, credentials(username, PASSWORD), secondToken));
        var statuses = responses.stream().map(HttpResponse::statusCode).sorted().toList();

        // then
        // 뒤 요청의 claim이 앞 요청의 confirm보다 빠르면 409, 늦으면 교체되어 200
        assertThat(statuses).isIn(java.util.List.of(200, 409), java.util.List.of(200, 200));

        // 어느 경우든 살아 있는 세션은 하나
        var firstStatus = first.get(PROTECTED).statusCode();
        var secondStatus = second.get(PROTECTED).statusCode();
        assertThat(java.util.List.of(firstStatus, secondStatus)).containsExactlyInAnyOrder(200, 401);

        // active 키는 살아남은 브라우저의 sid
        long memberId = members.findByUsername(username).orElseThrow().getMemberId();
        var survivor = firstStatus == 200 ? first : second;
        assertThat(redis.opsForValue().get(activeKey(memberId))).isEqualTo(survivor.sessionId());
    }

    @Test
    void expiresIdleSessionsAndAllowsRelogin() throws Exception {
        String username = register();
        var first = new Browser();
        expect(first.write("POST", LOGIN, credentials(username, PASSWORD)), 200, "COMMON_SUCCESS");
        Thread.sleep(4500);
        expect(first.get(PROTECTED), 401, "COMMON_401");
        expect(new Browser().write("POST", LOGIN, credentials(username, PASSWORD)), 200, "COMMON_SUCCESS");
    }

    @Test
    void restartsAbsoluteDeadlineOnReloginAndExpiresAtIt() throws Exception {
        String username = register();
        var browser = new Browser();
        var login = browser.write("POST", LOGIN, credentials(username, PASSWORD));
        expect(login, 200, "COMMON_SUCCESS");
        String original = browser.sessionId();
        long memberId = body(login).path("data").path("memberId").asLong();
        String key = activeKey(memberId);
        long initialTtl = redis.getExpire(key, TimeUnit.MILLISECONDS);
        Thread.sleep(500);
        expect(browser.write("POST", LOGIN, credentials(username, PASSWORD)), 200, "COMMON_SUCCESS");
        assertThat(browser.sessionId()).isNotEqualTo(original);
        assertThat(redis.getExpire(key, TimeUnit.MILLISECONDS)).isGreaterThan(initialTtl - 250);

        long deadline = System.nanoTime() + Duration.ofSeconds(12).toNanos();
        while (Boolean.TRUE.equals(redis.hasKey(key)) && System.nanoTime() < deadline) {
            var activity = browser.get(PROTECTED);
            if (activity.statusCode() != 200) {
                expect(activity, 401, "COMMON_401");
                assertThat(redis.hasKey(key)).isFalse();
                break;
            }
            Thread.sleep(300);
        }
        assertThat(redis.hasKey(key)).isFalse();
        expect(browser.get(PROTECTED), 401, "COMMON_401");
        expect(new Browser().write("POST", LOGIN, credentials(username, PASSWORD)), 200, "COMMON_SUCCESS");
    }

    @Test
    void logsOutAndIgnoresDelayedRevocationOfOldSession() throws Exception {
        String username = register();
        var first = new Browser();
        var second = new Browser();
        var login = first.write("POST", LOGIN, credentials(username, PASSWORD));
        expect(login, 200, "COMMON_SUCCESS");
        long memberId = body(login).path("data").path("memberId").asLong();
        String previous = first.sessionId();
        var replay = first.copy();
        String oldToken = first.csrf();
        var logout = first.send("POST", LOGOUT, null, oldToken);
        expectEmpty(logout);
        assertThat(logout.headers().firstValue("Set-Cookie").orElseThrow()).contains("ASBG_SESSION=", "Max-Age=0");
        assertThat(sessions.findById(previous)).isNull();
        expect(replay.get(PROTECTED), 401, "COMMON_401");
        expect(first.send("POST", LOGIN, credentials(username, PASSWORD), oldToken), 403, "COMMON_403");
        expect(second.write("POST", LOGIN, credentials(username, PASSWORD)), 200, "COMMON_SUCCESS");
        expect(replay.send("POST", LOGOUT, null, oldToken), 403, "COMMON_403");
        activeSessions.release(memberId, previous);
        expect(second.get(PROTECTED), 200, null);
    }

    @Test
    void withdrawsAfterPasswordRecheckAndAllowsReregistration() throws Exception {
        String username = register();
        var browser = new Browser();
        var login = browser.write("POST", LOGIN, credentials(username, PASSWORD));
        expect(login, 200, "COMMON_SUCCESS");
        var replay = browser.copy();
        expect(new Browser().write("DELETE", WITHDRAW, password(PASSWORD)), 401, "COMMON_401");
        expect(browser.write("DELETE", WITHDRAW, password("incorrect")), 401, "MEMBER_401_2");
        expect(browser.get(PROTECTED), 200, null);
        expectEmpty(browser.write("DELETE", WITHDRAW, password(PASSWORD)));
        assertThat(members.findByUsername(username)).isEmpty();
        expect(replay.get(PROTECTED), 401, "COMMON_401");
        expect(browser.write("POST", LOGIN, credentials(username, PASSWORD)), 401, "MEMBER_401_1");
        expect(browser.write("POST", REGISTER, credentials(username, PASSWORD)), 201, "COMMON_SUCCESS");
    }

    @Test
    void withdrawalRevokesLoginWaitingForConfirmation() throws Exception {
        String username = register();
        var browser = new Browser();
        var login = browser.write("POST", LOGIN, credentials(username, PASSWORD));
        expect(login, 200, "COMMON_SUCCESS");
        long memberId = body(login).path("data").path("memberId").asLong();
        // 다른 브라우저의 로그인이 커밋되고 확정만 남은 상태를 재현
        String delayedSessionId = "delayed-login";
        assertThat(activeSessions.claim(memberId, delayedSessionId)).isTrue();

        expectEmpty(browser.write("DELETE", WITHDRAW, password(PASSWORD)));

        assertThat(redis.hasKey(pendingKey(memberId))).isFalse();
        assertThat(activeSessions.confirm(memberId, delayedSessionId).confirmed()).isFalse();
        assertThat(redis.hasKey(activeKey(memberId))).isFalse();
    }

    @Test
    void revokesAuthenticationOnForeignKeyConflictAndAllowsLoginAgain() throws Exception {
        String username = register();
        long memberId = members.findByUsername(username).orElseThrow().getMemberId();
        jdbc.execute("CREATE TABLE auth_test_reference (id bigint PRIMARY KEY REFERENCES member(member_id))");
        try {
            jdbc.update("INSERT INTO auth_test_reference VALUES (?)", memberId);
            var browser = new Browser();
            expect(browser.write("POST", LOGIN, credentials(username, PASSWORD)), 200, "COMMON_SUCCESS");
            expect(browser.write("DELETE", WITHDRAW, password(PASSWORD)), 409, "MEMBER_409_3");
            assertThat(members.existsById(memberId)).isTrue();
            expect(browser.get(PROTECTED), 401, "COMMON_401");
            expect(new Browser().write("POST", LOGIN, credentials(username, PASSWORD)), 200, "COMMON_SUCCESS");
        } finally {
            jdbc.execute("DROP TABLE auth_test_reference");
        }
    }

    @Test
    void keepsExistingSessionWhenReplacingLoginFails() throws Exception {
        String username = register();
        var first = new Browser();
        var login = first.write("POST", LOGIN, credentials(username, PASSWORD));
        expect(login, 200, "COMMON_SUCCESS");
        long memberId = body(login).path("data").path("memberId").asLong();
        String firstSessionId = first.sessionId();

        var failSave = new AtomicBoolean(true);
        doAnswer(invocation -> {
            Session session = invocation.getArgument(0);
            if (failSave.get() && session.getAttribute(SPRING_SECURITY_CONTEXT_KEY) != null
                && !session.getId().equals(firstSessionId)) {
                throw new RedisConnectionFailureException("test replacing login outage");
            }
            return invocation.callRealMethod();
        }).when(sessions).save(any());

        var second = new Browser();
        expect(second.write("POST", LOGIN, credentials(username, PASSWORD)), 503, "COMMON_503");
        failSave.set(false);

        assertThat(redis.opsForValue().get(activeKey(memberId))).isEqualTo(firstSessionId); // active는 그대로
        assertThat(redis.hasKey(pendingKey(memberId))).isFalse(); // pending은 정리됨
        expect(first.get(PROTECTED), 200, null); // 기존 브라우저는 계속 쓸 수 있어야
    }

    @Test
    void cannotLogInDuringWithdrawal() throws Exception {
        String username = register();
        var member = members.findByUsername(username).orElseThrow();
        long memberId = member.getMemberId();
        var first = new Browser();
        var second = new Browser();
        expect(first.write("POST", LOGIN, credentials(username, PASSWORD)), 200, "COMMON_SUCCESS");
        String firstToken = first.csrf();
        String secondToken = second.csrf();
        var revoked = new CountDownLatch(1);
        var loginVerifiedPassword = new CountDownLatch(1);
        var allowDeletion = new CountDownLatch(1);
        doAnswer(invocation -> {
            revoked.countDown();
            assertThat(allowDeletion.await(5, TimeUnit.SECONDS)).isTrue();
            return invocation.callRealMethod();
        }).when(memberService).delete(memberId);
        doAnswer(invocation -> {
            Object matched = invocation.callRealMethod();
            if (revoked.getCount() == 0) {
                loginVerifiedPassword.countDown();
            }
            return matched;
        }).when(passwords).matches(PASSWORD, member.getPassword());

        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            var withdrawal = executor.submit(() -> first.send("DELETE", WITHDRAW, password(PASSWORD), firstToken));
            try {
                assertThat(revoked.await(5, TimeUnit.SECONDS)).isTrue();
                assertThat(redis.hasKey(activeKey(memberId))).isFalse();
                var login = executor.submit(() -> second.send("POST", LOGIN, credentials(username, PASSWORD), secondToken));
                assertThat(loginVerifiedPassword.await(5, TimeUnit.SECONDS)).isTrue();
                assertThatThrownBy(() -> login.get(300, TimeUnit.MILLISECONDS)).isInstanceOf(TimeoutException.class);
                allowDeletion.countDown();
                expectEmpty(withdrawal.get(5, TimeUnit.SECONDS));
                expect(login.get(5, TimeUnit.SECONDS), 401, "MEMBER_401_1");
            } finally {
                allowDeletion.countDown();
            }
        }
        assertThat(members.findByUsername(username)).isEmpty();
        expect(first.get(PROTECTED), 401, "COMMON_401");
        expect(second.get(PROTECTED), 401, "COMMON_401");
    }

    @Test
    void enforcesCsrfAndCredentialCors() throws Exception {
        var browser = new Browser();
        expect(browser.send("POST", REGISTER, credentials(username(), PASSWORD), null), 403, "COMMON_403");
        expect(browser.send("POST", REGISTER, credentials(username(), PASSWORD), "invalid"), 403, "COMMON_403");
        var allowed = browser.preflight(ORIGIN);
        assertThat(allowed.statusCode()).isEqualTo(200);
        assertThat(allowed.headers().firstValue("Access-Control-Allow-Origin")).contains(ORIGIN);
        assertThat(allowed.headers().firstValue("Access-Control-Allow-Credentials")).contains("true");
        var denied = browser.preflight("https://unlisted.example.test");
        assertThat(denied.statusCode()).isEqualTo(403);
        assertThat(denied.headers().firstValue("Access-Control-Allow-Origin")).isEmpty();
    }

    @Test
    void preservesCorsHeadersWhenActiveSessionLookupFails() throws Exception {
        String username = register();
        var browser = new Browser();
        var login = browser.write("POST", LOGIN, credentials(username, PASSWORD));
        expect(login, 200, "COMMON_SUCCESS");
        long memberId = body(login).path("data").path("memberId").asLong();
        doThrow(new RedisConnectionFailureException("test outage"))
                .when(activeSessions).status(memberId, browser.sessionId());

        var failure = browser.send("GET", PROTECTED, null, null, ORIGIN);
        expect(failure, 503, "COMMON_503");
        assertThat(failure.headers().firstValue("Access-Control-Allow-Origin")).contains(ORIGIN);
        assertThat(failure.headers().firstValue("Access-Control-Allow-Credentials")).contains("true");
    }

    @Test
    void revokesStoredSessionWhenLoginTransactionRollsBack() throws Exception {
        String username = register();
        long memberId = members.findByUsername(username).orElseThrow().getMemberId();
        var storedSessionId = new AtomicReference<String>();
        var browser = new Browser();
        doAnswer(invocation -> {
            invocation.callRealMethod();
            if (storedSessionId.get() == null) {
                String sessionId = invocation.getArgument(1, HttpServletRequest.class).getSession().getId();
                storedSessionId.set(sessionId);
                var stored = sessions.findById(sessionId);
                assertThat(stored).isNotNull();
                var context = stored.<SecurityContext>getAttribute(SPRING_SECURITY_CONTEXT_KEY);
                assertThat(context.getAuthentication().getPrincipal()).isInstanceOf(MemberPrincipal.class);
                assertThat(activeSessions.isActive(memberId, sessionId)).isFalse();
                TransactionSynchronizationManager.registerSynchronization(new TransactionSynchronization() {
                    @Override
                    public void beforeCommit(boolean readOnly) {
                        throw new IllegalStateException("test rollback");
                    }
                });
            }
            return null;
        }).when(contextRepository).saveContext(any(), any(), any());

        expect(browser.write("POST", LOGIN, credentials(username, PASSWORD)), 500, "COMMON_500");
        assertThat(storedSessionId.get()).isNotNull();
        assertThat(sessions.findById(storedSessionId.get())).isNull();
        assertThat(redis.hasKey(activeKey(memberId))).isFalse();
        assertThat(redis.hasKey(pendingKey(memberId))).isFalse();
        expect(browser.get(PROTECTED), 401, "COMMON_401");
        expect(browser.write("POST", LOGIN, credentials(username, PASSWORD)), 200, "COMMON_SUCCESS");
    }

    @Test
    void expiresUnconfirmedClaimWhenFinalSaveAndReleaseFail() throws Exception {
        String username = register();
        long memberId = members.findByUsername(username).orElseThrow().getMemberId();
        String pendingKey = pendingKey(memberId);
        var failedSessionId = new AtomicReference<String>();
        doAnswer(invocation -> {
            Session session = invocation.getArgument(0);
            if (session.getAttribute(SPRING_SECURITY_CONTEXT_KEY) != null && failedSessionId.get() == null) {
                failedSessionId.set(session.getId());
            }
            if (session.getId().equals(failedSessionId.get())) {
                throw new RedisConnectionFailureException("test final save outage");
            }
            return invocation.callRealMethod();
        }).when(sessions).save(any());
        doThrow(new RedisConnectionFailureException("test release outage"))
                .when(activeSessions).release(eq(memberId), anyString());

        var browser = new Browser();
        expect(browser.write("POST", LOGIN, credentials(username, PASSWORD)), 503, "COMMON_503");
        assertThat(failedSessionId.get()).isNotNull();
        assertThat(redis.hasKey(pendingKey)).isTrue();
        assertThat(activeSessions.isActive(memberId, failedSessionId.get())).isFalse();
        await().atMost(Duration.ofSeconds(12)).until(() -> Boolean.FALSE.equals(redis.hasKey(pendingKey)));
        expect(browser.write("POST", LOGIN, credentials(username, PASSWORD)), 200, "COMMON_SUCCESS");
    }

    @Test
    void revokesLoginWhenSpringSessionFinalSaveFails() throws Exception {
        String username = register();
        long memberId = members.findByUsername(username).orElseThrow().getMemberId();
        var failedSessionId = new AtomicReference<String>();
        var failSave = new AtomicBoolean(true);
        var browser = new Browser();
        String token = browser.csrf();
        doAnswer(invocation -> {
            Session session = invocation.getArgument(0);
            if (failSave.get() && session.getAttribute(SPRING_SECURITY_CONTEXT_KEY) != null) {
                failedSessionId.set(session.getId());
                assertThat(activeSessions.isActive(memberId, session.getId())).isFalse();
                throw new RedisConnectionFailureException("test final save outage");
            }
            return invocation.callRealMethod();
        }).when(sessions).save(any());

        var failure = browser.send("POST", LOGIN, credentials(username, PASSWORD), token, ORIGIN);
        expect(failure, 503, "COMMON_503");
        assertThat(failure.headers().firstValue("Set-Cookie")).isEmpty();
        assertThat(failure.headers().firstValue("Access-Control-Allow-Origin")).contains(ORIGIN);
        assertThat(failedSessionId.get()).isNotNull();
        assertThat(sessions.findById(failedSessionId.get())).isNull();
        assertThat(redis.hasKey(activeKey(memberId))).isFalse();
        assertThat(redis.hasKey(pendingKey(memberId))).isFalse();

        failSave.set(false);
        expect(browser.write("POST", LOGIN, credentials(username, PASSWORD)), 200, "COMMON_SUCCESS");
    }

    @Test
    void rejectsAnOtherwisePresentSessionWhenItsClaimDisappears() throws Exception {
        String username = register();
        var browser = new Browser();
        var login = browser.write("POST", LOGIN, credentials(username, PASSWORD));
        long memberId = body(login).path("data").path("memberId").asLong();
        String sessionId = browser.sessionId();
        activeSessions.release(memberId, sessionId);
        assertThat(sessions.findById(sessionId)).isNotNull();
        expect(browser.get(PROTECTED), 401, "COMMON_401");
        expect(new Browser().write("POST", LOGIN, credentials(username, PASSWORD)), 200, "COMMON_SUCCESS");
    }

    private String register() throws Exception {
        String username = username();
        expect(new Browser().write("POST", REGISTER, credentials(username, PASSWORD)), 201, "COMMON_SUCCESS");
        return username;
    }

    private static String activeKey(long memberId) {
        return "asbg:auth:active:{" + memberId + "}";
    }

    private static String pendingKey(long memberId) {
        return "asbg:auth:pending:{" + memberId + "}";
    }

    private String username() {
        return "member_" + UUID.randomUUID().toString().replace("-", "");
    }

    private String credentials(String username, String password) {
        return json.writeValueAsString(java.util.Map.of("username", username, "password", password));
    }

    private String password(String password) {
        return json.writeValueAsString(java.util.Map.of("password", password));
    }

    private JsonNode body(HttpResponse<String> response) {
        return json.readTree(response.body());
    }

    private void expect(HttpResponse<String> response, int status, String code) {
        assertThat(response.statusCode()).as(response.body()).isEqualTo(status);
        if (code != null) {
            assertThat(body(response).path("code").asString()).isEqualTo(code);
        }
    }

    private void expectEmpty(HttpResponse<String> response) {
        expect(response, 204, null);
        assertThat(response.body()).isEmpty();
    }

    private <T> java.util.List<T> concurrently(java.util.concurrent.Callable<T> first,
                                               java.util.concurrent.Callable<T> second) throws Exception {
        try (var executor = Executors.newVirtualThreadPerTaskExecutor()) {
            var start = new CountDownLatch(1);
            var firstResult = executor.submit(() -> {
                start.await();
                return first.call();
            });
            var secondResult = executor.submit(() -> {
                start.await();
                return second.call();
            });
            start.countDown();
            return java.util.List.of(firstResult.get(15, TimeUnit.SECONDS), secondResult.get(15, TimeUnit.SECONDS));
        }
    }

    private final class Browser {
        private final CookieManager cookies = new CookieManager(null, CookiePolicy.ACCEPT_ALL);
        private final HttpClient client = HttpClient.newBuilder().cookieHandler(cookies).build();

        HttpResponse<String> get(String path) throws Exception {
            return send("GET", path, null, null);
        }

        String csrf() throws Exception {
            var response = get(CSRF);
            expect(response, 200, "COMMON_SUCCESS");
            assertThat(body(response).path("data").path("headerName").asString()).isEqualTo("X-CSRF-TOKEN");
            return body(response).path("data").path("token").asString();
        }

        HttpResponse<String> write(String method, String path, String payload) throws Exception {
            return send(method, path, payload, csrf());
        }

        HttpResponse<String> send(String method, String path, String payload, String token) throws Exception {
            return send(method, path, payload, token, null);
        }

        HttpResponse<String> send(String method, String path, String payload, String token, String origin) throws Exception {
            var builder = HttpRequest.newBuilder(uri(path)).timeout(Duration.ofSeconds(10));
            if (origin != null) {
                builder.header("Origin", origin);
            }
            if (token != null) {
                builder.header("X-CSRF-TOKEN", token);
            }
            if (payload != null) {
                builder.header("Content-Type", "application/json");
            }
            var requestBody = payload == null ? HttpRequest.BodyPublishers.noBody() : HttpRequest.BodyPublishers.ofString(payload);
            return client.send(builder.method(method, requestBody).build(), HttpResponse.BodyHandlers.ofString());
        }

        HttpResponse<String> preflight(String origin) throws Exception {
            var request = HttpRequest.newBuilder(uri(LOGIN)).method("OPTIONS", HttpRequest.BodyPublishers.noBody())
                    .header("Origin", origin)
                    .header("Access-Control-Request-Method", "POST")
                    .header("Access-Control-Request-Headers", "content-type,x-csrf-token").build();
            return client.send(request, HttpResponse.BodyHandlers.ofString());
        }

        Browser copy() {
            var browser = new Browser();
            cookies.getCookieStore().getCookies().forEach(cookie -> browser.cookies.getCookieStore().add(uri("/"), cookie));
            return browser;
        }

        String cookie() {
            return cookies.getCookieStore().getCookies().stream()
                    .filter(cookie -> SessionStoreConfig.SESSION_COOKIE.equals(cookie.getName())).findFirst().orElseThrow().getValue();
        }

        String decode(String encoded) {
            return new String(Base64.getDecoder().decode(encoded), StandardCharsets.UTF_8);
        }

        String sessionId() {
            return decode(cookie());
        }

        URI uri(String path) {
            return URI.create("http://127.0.0.1:" + port + path);
        }
    }

    @RestController
    static class ProtectedEndpoint {
        @GetMapping(PROTECTED)
        long check(@AuthenticationPrincipal MemberPrincipal principal) {
            return principal.memberId();
        }
    }
}
