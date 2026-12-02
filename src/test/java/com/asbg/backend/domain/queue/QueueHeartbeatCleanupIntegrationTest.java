package com.asbg.backend.domain.queue;

import com.asbg.backend.domain.queue.repository.QueueRedisKeys;
import com.asbg.backend.domain.queue.repository.QueueRepository;
import com.asbg.backend.domain.queue.service.QueueAdmissionScheduler;
import com.asbg.backend.domain.queue.service.QueueHeartbeatCleanupScheduler;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.test.context.ActiveProfiles;

import java.util.Set;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest(properties = {
        "spring.data.redis.host=127.0.0.1",
        "spring.data.redis.port=${VALKEY_PORT:6379}",
        "spring.data.redis.database=${QUEUE_TEST_VALKEY_DB:15}",
        "spring.datasource.url=jdbc:h2:mem:queue-heartbeat-cleanup;MODE=PostgreSQL;DB_CLOSE_DELAY=-1",
        "app.queue.heartbeat-cleanup-batch-size=1"
})
@ActiveProfiles({"test", "valkey-test"})
@EnabledIfEnvironmentVariable(named = "RUN_VALKEY_TESTS", matches = "true")
class QueueHeartbeatCleanupIntegrationTest {

    @Autowired
    private QueueRepository queue;

    @Autowired
    private QueueHeartbeatCleanupScheduler cleanupScheduler;

    @Autowired
    private QueueAdmissionScheduler admissionScheduler;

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
    @DisplayName("하트비트가 만료된 대기자만 줄과 하트비트에서 제거한다")
    void removesExpiredWaiterAndPreservesRecentWaiter() {
        enter(1);
        enter(2);
        // 실제 대기 시간을 기다리지 않고 첫 회원의 하트비트만 과거로 옮긴다.
        redis.opsForZSet().add(QueueRedisKeys.HEARTBEAT, "1", 1);
        Double recentHeartbeat = redis.opsForZSet().score(QueueRedisKeys.HEARTBEAT, "2");
        assertThat(recentHeartbeat).isNotNull();

        cleanupScheduler.cleanupExpiredWaitingMembers();
        // 다음 회차에도 최근 하트비트를 유지하는지 확인한다.
        cleanupScheduler.cleanupExpiredWaitingMembers();

        assertThat(redis.hasKey(QueueRedisKeys.waiting(1))).isFalse();
        assertThat(redis.opsForZSet().rank(QueueRedisKeys.LINE, "1")).isNull();
        assertThat(redis.opsForZSet().score(QueueRedisKeys.HEARTBEAT, "1")).isNull();
        assertThat(redis.hasKey(QueueRedisKeys.waiting(2))).isTrue();
        assertThat(redis.opsForZSet().rank(QueueRedisKeys.LINE, "2")).isZero();
        assertThat(redis.opsForZSet().score(QueueRedisKeys.HEARTBEAT, "2")).isEqualTo(recentHeartbeat);
    }

    @Test
    @DisplayName("이미 입장한 회원은 만료된 하트비트가 남아 있어도 토큰과 자리를 유지한다")
    void preservesAdmittedMemberWithStaleHeartbeat() {
        enter(1);
        admissionScheduler.admitWaitingMembers();
        String memberTokenKey = QueueRedisKeys.admissionByMember(1);
        String token = redis.opsForValue().get(memberTokenKey);
        assertThat(token).isNotBlank();
        var tokenData = redis.opsForHash().entries(QueueRedisKeys.admission(token));
        assertThat(tokenData).isNotEmpty();
        Double admittedScore = redis.opsForZSet().score(QueueRedisKeys.ADMITTED, "1");
        assertThat(admittedScore).isNotNull();
        assertThat(redis.opsForZSet().rank(QueueRedisKeys.LINE, "1")).isNull();
        // 입장 처리가 끝난 회원에게 오래된 하트비트만 남은 상태를 재현한다.
        redis.opsForZSet().add(QueueRedisKeys.HEARTBEAT, "1", 1);

        cleanupScheduler.cleanupExpiredWaitingMembers();

        assertThat(redis.opsForZSet().score(QueueRedisKeys.HEARTBEAT, "1")).isNull();
        assertThat(redis.hasKey(QueueRedisKeys.waiting(1))).isTrue();
        assertThat(redis.opsForValue().get(memberTokenKey)).isEqualTo(token);
        assertThat(redis.opsForHash().entries(QueueRedisKeys.admission(token))).isEqualTo(tokenData);
        assertThat(redis.opsForZSet().score(QueueRedisKeys.ADMITTED, "1")).isEqualTo(admittedScore);
    }

    @Test
    @DisplayName("한 번에 설정된 인원만 오래된 순서로 정리한다")
    void limitsEachCleanupBatch() {
        enter(1);
        enter(2);
        redis.opsForZSet().add(QueueRedisKeys.HEARTBEAT, "1", 2);
        redis.opsForZSet().add(QueueRedisKeys.HEARTBEAT, "2", 1);

        cleanupScheduler.cleanupExpiredWaitingMembers();

        assertThat(redis.hasKey(QueueRedisKeys.waiting(2))).isFalse();
        assertThat(redis.hasKey(QueueRedisKeys.waiting(1))).isTrue();
        assertThat(redis.opsForZSet().rank(QueueRedisKeys.LINE, "1")).isZero();

        cleanupScheduler.cleanupExpiredWaitingMembers();

        assertThat(redis.hasKey(QueueRedisKeys.waiting(1))).isFalse();
        assertThat(redis.opsForZSet().size(QueueRedisKeys.LINE)).isZero();
        assertThat(redis.opsForZSet().size(QueueRedisKeys.HEARTBEAT)).isZero();
    }

    private void enter(long memberId) {
        queue.enter(memberId, "session-" + memberId, UUID.randomUUID().toString(), null);
    }
}
