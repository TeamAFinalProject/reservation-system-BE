package com.asbg.backend.domain.reservation.service;

import com.asbg.backend.domain.member.domain.Member;
import com.asbg.backend.domain.member.repository.MemberRepository;
import com.asbg.backend.domain.queue.repository.QueueRedisKeys;
import com.asbg.backend.domain.slot.domain.ReservationSlot;
import com.asbg.backend.domain.slot.repository.ReservationSlotRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;

import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.Set;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 예약 확정·취소 뒤 Valkey 정리 확인 (valkey-test 프로필, 실제 Valkey 필요)
 * 실행: RUN_VALKEY_TESTS=true 환경변수를 켜고 Valkey를 띄운 상태에서 실행합니다.
 */
@SpringBootTest(properties = {
        "spring.data.redis.host=127.0.0.1",
        "spring.data.redis.port=${VALKEY_PORT:6379}",
        "spring.data.redis.database=${QUEUE_TEST_VALKEY_DB:15}",
        "spring.datasource.url=jdbc:h2:mem:reservation-queue-cleanup;MODE=PostgreSQL;DB_CLOSE_DELAY=-1",
        "app.queue.scheduler.enabled=false"
})
@ActiveProfiles({"test", "valkey-test"})
@EnabledIfEnvironmentVariable(named = "RUN_VALKEY_TESTS", matches = "true")
class ReservationQueueCleanupIntegrationTest {

    private static final ZoneId SEOUL = ZoneId.of("Asia/Seoul");
    private static final String SESSION_ID = "session-1";

    @Autowired
    private ReservationService service;

    @Autowired
    private MemberRepository members;

    @Autowired
    private ReservationSlotRepository slots;

    @Autowired
    private JdbcTemplate jdbc;

    @Autowired
    private StringRedisTemplate redis;

    @BeforeEach
    void resetState() {
        jdbc.execute("CREATE SEQUENCE IF NOT EXISTS reservation_number_seq START WITH 1 INCREMENT BY 1");
        jdbc.update("DELETE FROM reservation");
        jdbc.update("DELETE FROM reservation_slot");
        jdbc.update("DELETE FROM member");
        Set<String> keys = redis.keys("asbg:*");
        if (keys != null && !keys.isEmpty()) {
            redis.delete(keys);
        }
    }

    @Test
    @DisplayName("확정이 커밋되면 reserved 표시가 기록되고 대기열 기록이 지워진다")
    void markReservedAndLeaveQueueAfterConfirmation() {
        Member member = members.save(new Member("valkey-confirm", "hashed-password"));
        long memberId = member.getMemberId();
        ReservationSlot slot = slot();
        enterQueue(memberId);

        service.confirm(memberId, slot.getSlotId(), SESSION_ID);

        assertThat(redis.hasKey(QueueRedisKeys.reserved(memberId))).isTrue();
        assertThat(redis.hasKey(QueueRedisKeys.waiting(memberId))).isFalse();
        assertThat(redis.opsForZSet().rank(QueueRedisKeys.LINE, String.valueOf(memberId))).isNull();
        assertThat(redis.opsForZSet().score(QueueRedisKeys.HEARTBEAT, String.valueOf(memberId))).isNull();
    }

    @Test
    @DisplayName("취소가 커밋되면 reserved 표시가 지워져 같은 회원이 대기열에 다시 들어갈 수 있다")
    void clearReservedAfterCancellation() {
        Member member = members.save(new Member("valkey-cancel", "hashed-password"));
        long memberId = member.getMemberId();
        ReservationSlot slot = slot();
        enterQueue(memberId);
        long reservationId = service.confirm(memberId, slot.getSlotId(), SESSION_ID).reservationId();
        assertThat(redis.hasKey(QueueRedisKeys.reserved(memberId))).isTrue();

        service.cancel(memberId, reservationId);

        assertThat(redis.hasKey(QueueRedisKeys.reserved(memberId))).isFalse();
    }

    private ReservationSlot slot() {
        LocalDateTime startAt = LocalDateTime.now(SEOUL).plusDays(1).truncatedTo(ChronoUnit.SECONDS);
        return slots.save(new ReservationSlot(startAt, startAt.plusHours(1), 3, true));
    }

    // 입장 토큰 없이 서비스를 직접 호출하므로, 대기열에 대기 중인 상태만 Valkey에 만들어 둡니다.
    private void enterQueue(long memberId) {
        String member = String.valueOf(memberId);
        redis.opsForZSet().add(QueueRedisKeys.LINE, member, 1);
        redis.opsForZSet().add(QueueRedisKeys.HEARTBEAT, member, 1);
        redis.opsForHash().put(QueueRedisKeys.waiting(memberId), "sid", SESSION_ID);
    }
}