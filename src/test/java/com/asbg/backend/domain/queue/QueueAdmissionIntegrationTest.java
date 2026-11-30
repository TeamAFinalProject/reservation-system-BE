package com.asbg.backend.domain.queue;

import com.asbg.backend.domain.queue.repository.QueueRedisKeys;
import com.asbg.backend.domain.queue.repository.QueueRepository;
import com.asbg.backend.domain.queue.service.QueueAdmissionScheduler;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.test.context.ActiveProfiles;

import java.util.ArrayList;
import java.util.List;
import java.util.Set;
import java.util.concurrent.*;

import static org.assertj.core.api.Assertions.assertThat;

@SpringBootTest(properties = {
        "spring.data.redis.host=127.0.0.1",
        "spring.data.redis.port=${VALKEY_PORT:6379}",
        "spring.datasource.url=jdbc:h2:mem:queue-admission;MODE=PostgreSQL;DB_CLOSE_DELAY=-1",
        "app.queue.admission-capacity=3"
})
@ActiveProfiles({"test", "valkey-test"})
@EnabledIfEnvironmentVariable(named = "RUN_VALKEY_TESTS", matches = "true")
class QueueAdmissionIntegrationTest {

    @Autowired
    private QueueAdmissionScheduler scheduler;

    @Autowired
    private StringRedisTemplate redis;

    @Autowired
    private QueueRepository queue;

    @BeforeEach
    void clearValkeyState() {
        Set<String> keys = redis.keys("asbg:*");
        if (keys != null && !keys.isEmpty()) {
            redis.delete(keys);
        }
    }

    // ============== 테스트 ==============

    @Test
    @DisplayName("정원만큼 줄 앞에서부터 입장시키고 토큰을 발급한다")
    void admitsUpToCapacityInLineOrder() {
        // given
        for (long id = 1; id <= 5; id++) {
            waitInLine(id, id);
        }

        // when
        scheduler.admitWaitingMembers();

        // then
        assertThat(isAdmitted(1)).isTrue();
        assertThat(isAdmitted(2)).isTrue();
        assertThat(isAdmitted(3)).isTrue();
        assertThat(isAdmitted(4)).isFalse();
        assertThat(redis.opsForZSet().range(QueueRedisKeys.LINE, 0, -1)).containsExactly("4", "5");

        String token = redis.opsForValue().get(QueueRedisKeys.admissionByMember(1));
        assertThat(token).isNotNull();
        assertThat(redis.opsForHash().get(QueueRedisKeys.admission(token), "memberId")).isEqualTo("1");
        assertThat(redis.opsForZSet().score(QueueRedisKeys.HEARTBEAT, "1")).isNull();
        assertThat(redis.hasKey(QueueRedisKeys.waiting(1))).isTrue();
        assertThat(redis.getExpire(QueueRedisKeys.waiting(1))).isPositive();
    }

    @Test
    @DisplayName("자리가 없으면 다시 실행해도 더 입장시키지 않는다")
    void doesNotExceedCapacityOnRepeatedRuns() {
        for (long id = 1; id <= 5; id++) {
            waitInLine(id, id);
        }

        scheduler.admitWaitingMembers();
        scheduler.admitWaitingMembers();

        assertThat(redis.opsForZSet().size(QueueRedisKeys.ADMITTED)).isEqualTo(3);
        assertThat(redis.opsForZSet().size(QueueRedisKeys.LINE)).isEqualTo(2);
    }

    @Test
    @DisplayName("입장자가 빠지면 다음 실행에서 그 자리만큼 다음 대기자가 입장한다")
    void admitsNextWhenASlotIsFreed() {
        for (long id = 1; id <= 5; id++) {
            waitInLine(id, id);
        }
        scheduler.admitWaitingMembers();

        // 1번이 예약을 마치고 나감
        redis.opsForZSet().remove(QueueRedisKeys.ADMITTED, "1");
        scheduler.admitWaitingMembers();

        assertThat(isAdmitted(4)).isTrue();
        assertThat(isAdmitted(5)).isFalse();
    }

    @Test
    @DisplayName("입장 시간이 지난 회원은 정리되고 그 자리에 다음 대기자가 입장한다")
    void releasesExpiredAdmissions() {
        // given: 이미 만료된 입장자 3명
        for (long id = 1; id <= 3; id++) {
            redis.opsForZSet().add(QueueRedisKeys.ADMITTED, Long.toString(id), 1);
            redis.opsForHash().put(QueueRedisKeys.waiting(id), "sid", "session-" + id);
        }
        waitInLine(4, 1);

        // when
        scheduler.admitWaitingMembers();

        // then
        assertThat(isAdmitted(1)).isFalse();
        assertThat(redis.hasKey(QueueRedisKeys.waiting(1))).isTrue();
        assertThat(isAdmitted(4)).isTrue();
    }

    @Test
    @DisplayName("입장 후 재진입하면 대기 기록의 만료 시각이 지워진다")
    void reEntryClearsAdmissionExpiry() {
        waitInLine(1, 1);
        scheduler.admitWaitingMembers();

        queue.enter(1, "session-1", "browser-1", null);

        assertThat(redis.getExpire(QueueRedisKeys.waiting(1))).isEqualTo(-1L);
    }

    @Test
    @DisplayName("여러 인스턴스가 동시에 실행해도 정원을 넘지 않는다")
    void keepsCapacityUnderConcurrentRuns() throws Exception {
        for (long id = 1; id <= 20; id++) {
            waitInLine(id, id);
        }
        int instances = 8;
        ExecutorService pool = Executors.newFixedThreadPool(instances);
        CountDownLatch start = new CountDownLatch(1);
        List<Future<?>> futures = new ArrayList<>();
        try {
            for (int i = 0; i < instances; i++) {
                futures.add(pool.submit(() -> {
                    start.await();
                    scheduler.admitWaitingMembers();
                    return null;
                }));
            }
            start.countDown();
            for (Future<?> future : futures) {
                future.get(10, TimeUnit.SECONDS); // 작업 안에서 난 예외를 ExecutionException으로 드러냄
            }
        } finally {
            pool.shutdown();
            assertThat(pool.awaitTermination(10, TimeUnit.SECONDS)).isTrue();
        }

        assertThat(redis.opsForZSet().size(QueueRedisKeys.ADMITTED)).isEqualTo(3);
        assertThat(redis.opsForZSet().size(QueueRedisKeys.LINE)).isEqualTo(17);
    }

    // ============== 헬퍼 메서드 ==============

    /**
     * 진입 API를 거친 것과 같은 대기 상태를 직접 만듦 (seq가 작을수록 앞)
     */
    private void waitInLine(long memberId, long seq) {
        String member = Long.toString(memberId);
        redis.opsForZSet().add(QueueRedisKeys.LINE, member, seq);
        redis.opsForZSet().add(QueueRedisKeys.HEARTBEAT, member, System.currentTimeMillis());
        redis.opsForHash().put(QueueRedisKeys.waiting(memberId), "sid", "session-" + memberId);
    }

    private boolean isAdmitted(long memberId) {
        return redis.opsForZSet().score(QueueRedisKeys.ADMITTED, Long.toString(memberId)) != null;
    }
}
