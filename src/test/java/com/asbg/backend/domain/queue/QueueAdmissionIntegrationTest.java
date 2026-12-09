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

import java.time.Duration;
import java.util.ArrayList;
import java.util.Collections;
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

    @Test
    @DisplayName("정원을 줄여 입장자가 정원보다 많아도 기존 입장자를 내보내지 않고 새로 입장시키지 않는다")
    void keepsExistingAdmissionsWhenOverCapacity() {
        // given: 정원(3)보다 많은 5명이 아직 유효한 입장 상태
        long notExpired = System.currentTimeMillis() + 60_000;
        for (long id = 1; id <= 5; id++) {
            redis.opsForZSet().add(QueueRedisKeys.ADMITTED, Long.toString(id), notExpired);
        }
        waitInLine(6, 1);

        // when
        scheduler.admitWaitingMembers();

        // then
        assertThat(redis.opsForZSet().size(QueueRedisKeys.ADMITTED)).isEqualTo(5);
        assertThat(isAdmitted(6)).isFalse();
        assertThat(redis.opsForZSet().range(QueueRedisKeys.LINE, 0, -1)).containsExactly("6");
    }

    @Test
    @DisplayName("하트비트가 끊긴 대기자도 정리 전이면 입장시킨다 (정리 주기 사이의 손실은 허용)")
    void admitsStaleWaiterBeforeHeartbeatCleanup() {
        // given: 마지막 조회가 10분 전인 대기자 (하트비트 정리 스케줄러가 아직 돌지 않은 상태)
        waitInLine(1, 1);
        redis.opsForZSet().add(QueueRedisKeys.HEARTBEAT, "1", System.currentTimeMillis() - 600_000);

        // when
        scheduler.admitWaitingMembers();

        // then: 입장 처리는 하트비트를 확인하지 않으므로 입장하고, 하트비트 기록은 지워진다
        assertThat(isAdmitted(1)).isTrue();
        assertThat(redis.opsForZSet().score(QueueRedisKeys.HEARTBEAT, "1")).isNull();
    }

    @Test
    @DisplayName("입장 토큰 기록은 유효 시간과 grace가 지나면 자동으로 사라지도록 만료 시각이 걸린다")
    void tokenKeysExpireAfterTtlAndGrace() {
        // given
        waitInLine(1, 1);

        // when
        scheduler.admitWaitingMembers();

        // then: 기본 설정(유효 시간 5분 + grace 10분 = 15분) 뒤에 키가 사라진다
        String token = redis.opsForValue().get(QueueRedisKeys.admissionByMember(1));
        long keepFor = Duration.ofMinutes(15).toMillis();
        long margin = Duration.ofSeconds(10).toMillis();
        assertThat(redis.getExpire(QueueRedisKeys.admission(token), TimeUnit.MILLISECONDS))
                .isBetween(keepFor - margin, keepFor);
        assertThat(redis.getExpire(QueueRedisKeys.admissionByMember(1), TimeUnit.MILLISECONDS))
                .isBetween(keepFor - margin, keepFor);
        assertThat(redis.getExpire(QueueRedisKeys.waiting(1), TimeUnit.MILLISECONDS))
                .isBetween(keepFor - margin, keepFor);
    }

    @Test
    @DisplayName("여러 인스턴스가 동시에 실행해도 한 회원에게 토큰은 하나만 발급된다")
    void issuesOneTokenPerMemberUnderConcurrentRuns() throws Exception {
        // given
        for (long id = 1; id <= 20; id++) {
            waitInLine(id, id);
        }

        // when: 8개 인스턴스가 동시에 입장 처리
        runConcurrently(8, () -> scheduler.admitWaitingMembers());

        // then: 발급된 토큰 수 = 입장 인원 수, 각 토큰은 서로 다른 회원의 것
        Set<String> tokenKeys = redis.keys(QueueRedisKeys.ADMISSION_PREFIX + "*");
        List<String> issuedTokenKeys = tokenKeys.stream()
                .filter(key -> !key.startsWith(QueueRedisKeys.ADMISSION_MEMBER_PREFIX))
                .toList();
        List<Object> owners = issuedTokenKeys.stream()
                .map(key -> redis.opsForHash().get(key, "memberId"))
                .toList();

        assertThat(issuedTokenKeys).hasSize(3);
        assertThat(owners).doesNotHaveDuplicates().containsExactlyInAnyOrder("1", "2", "3");
    }

    @Test
    @DisplayName("입장 처리와 재진입, 취소가 동시에 일어나도 기록이 어긋나지 않는다")
    void staysConsistentWhenAdmitRacesWithEnterAndCancel() throws Exception {
        for (int round = 0; round < 20; round++) {
            clearValkeyState();

            // given: 진입 API와 같은 경로로 10명 대기
            for (long id = 1; id <= 10; id++) {
                queue.enter(id, "session-" + id, "browser-" + id, null);
            }

            // when: 입장 처리 4번, 1~3번 재진입, 4~5번 취소를 동시에 실행
            List<Runnable> tasks = new ArrayList<>();
            for (int i = 0; i < 4; i++) {
                tasks.add(() -> scheduler.admitWaitingMembers());
            }
            for (long id = 1; id <= 3; id++) {
                long member = id;
                tasks.add(() -> queue.enter(member, "session-" + member, "browser-" + member, null));
            }
            for (long id = 4; id <= 5; id++) {
                long member = id;
                tasks.add(() -> queue.cancel(member, "session-" + member, "browser-" + member));
            }
            runConcurrently(tasks);

            // then
            assertThat(redis.opsForZSet().size(QueueRedisKeys.ADMITTED)).isLessThanOrEqualTo(3);

            for (long id = 1; id <= 10; id++) {
                String member = Long.toString(id);
                boolean inLine = redis.opsForZSet().score(QueueRedisKeys.LINE, member) != null;
                boolean admitted = isAdmitted(id);
                String token = redis.opsForValue().get(QueueRedisKeys.admissionByMember(id));

                // 줄에 서 있으면서 동시에 입장한 상태는 없다
                assertThat(inLine && admitted).as("회원 %s: 줄과 입장 동시 존재", member).isFalse();
                // 입장 상태와 토큰 기록은 항상 함께 있다
                assertThat(admitted).as("회원 %s: 입장 상태와 토큰 기록 불일치", member).isEqualTo(token != null);
                if (token != null) {
                    assertThat(redis.opsForHash().get(QueueRedisKeys.admission(token), "memberId")).isEqualTo(member);
                }
            }

            // 취소한 회원은 아무 기록도 남지 않는다
            for (long id = 4; id <= 5; id++) {
                assertThat(redis.hasKey(QueueRedisKeys.waiting(id))).isFalse();
                assertThat(redis.opsForZSet().score(QueueRedisKeys.LINE, Long.toString(id))).isNull();
                assertThat(isAdmitted(id)).isFalse();
                assertThat(redis.hasKey(QueueRedisKeys.admissionByMember(id))).isFalse();
            }

            // 주인 없는 토큰이 남지 않는다 (모든 토큰은 회원별 토큰 기록이 가리키는 것)
            Set<String> tokenKeys = redis.keys(QueueRedisKeys.ADMISSION_PREFIX + "*");
            for (String key : tokenKeys) {
                if (key.startsWith(QueueRedisKeys.ADMISSION_MEMBER_PREFIX)) {
                    continue;
                }
                String owner = (String) redis.opsForHash().get(key, "memberId");
                String ownersToken = redis.opsForValue().get(QueueRedisKeys.admissionByMember(Long.parseLong(owner)));
                assertThat(QueueRedisKeys.admission(ownersToken)).as("주인 없는 토큰 %s", key).isEqualTo(key);
            }
        }
    }

    // ============== 헬퍼 메서드 ==============

    private void runConcurrently(List<Runnable> tasks) throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(tasks.size());
        CountDownLatch start = new CountDownLatch(1);
        List<Future<?>> futures = new ArrayList<>();
        try {
            for (Runnable task : tasks) {
                futures.add(pool.submit(() -> {
                    start.await();
                    task.run();
                    return null;
                }));
            }
            start.countDown();
            for (Future<?> future : futures) {
                future.get(10, TimeUnit.SECONDS);
            }
        } finally {
            pool.shutdown();
            assertThat(pool.awaitTermination(10, TimeUnit.SECONDS)).isTrue();
        }
    }

    private void runConcurrently(int threads, Runnable task) throws Exception {
        runConcurrently(Collections.nCopies(threads, task));
    }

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
