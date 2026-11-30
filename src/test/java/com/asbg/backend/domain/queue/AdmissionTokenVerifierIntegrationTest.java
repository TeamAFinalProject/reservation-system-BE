package com.asbg.backend.domain.queue;

import com.asbg.backend.domain.queue.domain.QueueErrorCode;
import com.asbg.backend.domain.queue.repository.QueueRedisKeys;
import com.asbg.backend.domain.queue.service.AdmissionTokenVerifier;
import com.asbg.backend.domain.queue.service.QueueAdmissionScheduler;
import com.asbg.backend.global.exception.BaseErrorCode;
import com.asbg.backend.global.exception.BusinessException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.junit.jupiter.api.function.Executable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.test.context.ActiveProfiles;

import java.util.Map;
import java.util.Set;

import static org.assertj.core.api.Assertions.*;

@SpringBootTest(properties = {
        "spring.data.redis.host=127.0.0.1",
        "spring.data.redis.port=${VALKEY_PORT:6379}",
        "spring.datasource.url=jdbc:h2:mem:admission-token;MODE=PostgreSQL;DB_CLOSE_DELAY=-1"
})
@ActiveProfiles({"test", "valkey-test"})
@EnabledIfEnvironmentVariable(named = "RUN_VALKEY_TESTS", matches = "true")
class AdmissionTokenVerifierIntegrationTest {

    @Autowired
    private AdmissionTokenVerifier verifier;

    @Autowired
    private QueueAdmissionScheduler scheduler;

    @Autowired
    private StringRedisTemplate redis;

    @BeforeEach
    void clearValkeyState() {
        Set<String> keys = redis.keys("asbg:*");
        if (keys != null && !keys.isEmpty()) {
            redis.delete(keys);
        }
    }

    @Test
    @DisplayName("스케줄러가 발급한 토큰은 본인이 쓰면 통과한다")
    void acceptsTokenIssuedByScheduler() {
        redis.opsForZSet().add(QueueRedisKeys.LINE, "1", 1);
        redis.opsForHash().put(QueueRedisKeys.waiting(1), "sid", "session-1");
        scheduler.admitWaitingMembers();
        String token = redis.opsForValue().get(QueueRedisKeys.admissionByMember(1));

        assertThatCode(() -> verifier.verify(1, token)).doesNotThrowAnyException();
    }

    @Test
    @DisplayName("토큰이 없거나 비어 있으면 거부한다")
    void rejectsMissingToken() {
        assertRejected(() -> verifier.verify(1, null), QueueErrorCode.NOT_ADMITTED);
        assertRejected(() -> verifier.verify(1, " "), QueueErrorCode.NOT_ADMITTED);
    }

    @Test
    @DisplayName("발급되지 않은 토큰은 거부한다")
    void rejectsUnknownToken() {
        assertRejected(() -> verifier.verify(1, "forged-token"), QueueErrorCode.NOT_ADMITTED);
    }

    @Test
    @DisplayName("다른 회원의 토큰은 만료 여부와 관계없이 위조와 같게 거부한다")
    void rejectsOtherMembersToken() {
        issue("valid", 2, System.currentTimeMillis() + 60_000);
        issue("expired", 2, 1);

        assertRejected(() -> verifier.verify(1, "valid"), QueueErrorCode.NOT_ADMITTED);
        assertRejected(() -> verifier.verify(1, "expired"), QueueErrorCode.NOT_ADMITTED);
    }

    @Test
    @DisplayName("유효 시간이 지난 본인 토큰은 만료로 거부한다")
    void rejectsExpiredToken() {
        issue("expired", 1, 1);

        assertRejected(() -> verifier.verify(1, "expired"), QueueErrorCode.TOKEN_EXPIRED);
    }

    // ============== 헬퍼 메서드 ==============

    /**
     * admit.lua와 같은 형식으로 토큰 Hash를 직접 저장
     */
    private void issue(String token, long memberId, long expiresAtMillis) {
        redis.opsForHash().putAll(QueueRedisKeys.admission(token), Map.of(
                "memberId", Long.toString(memberId),
                "expiresAt", Long.toString(expiresAtMillis)));
    }

    private void assertRejected(Executable call, BaseErrorCode expected) {
        BusinessException e = catchThrowableOfType(BusinessException.class, call::execute);
        assertThat(e).isNotNull();
        assertThat(e.errorCode()).isEqualTo(expected);
    }
}
