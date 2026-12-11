package com.asbg.backend.domain.reservation.service;

import com.asbg.backend.domain.member.domain.Member;
import com.asbg.backend.domain.member.repository.MemberRepository;
import com.asbg.backend.domain.queue.domain.QueueErrorCode;
import com.asbg.backend.domain.reservation.domain.ReservationErrorCode;
import com.asbg.backend.domain.slot.domain.ReservationSlot;
import com.asbg.backend.domain.slot.repository.ReservationSlotRepository;
import com.asbg.backend.global.exception.BusinessException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.condition.EnabledIfEnvironmentVariable;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;

import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 실제 PostgreSQL 동시성 검증 (H2에는 부분 유니크 인덱스가 없어 별도 클래스로 분리).
 * 로컬 전용 테스트 DB에 infra/rds/initial-schema.sql을 적용한 뒤 실행하며, 테이블을 비우므로
 * localhost + 이름이 _test로 끝나는 DB만 허용한다. (접속 후 current_database()로 한 번 더 확인)
 * 반드시 일회용 컨테이너를 쓴다. 기존 개발 DB는 이름이 _test여도 사용하지 않는다.
 *   docker run -d --name pg-test -e POSTGRES_PASSWORD=test -e POSTGRES_DB=reservation_test -p 127.0.0.1:55432:5432 postgres:16
 *   docker exec -i pg-test psql -U postgres -d reservation_test -v ON_ERROR_STOP=1 < infra/rds/initial-schema.sql
 * 실행: PG_TEST_URL=jdbc:postgresql://127.0.0.1:55432/reservation_test PG_TEST_PASSWORD=test
 * (계정은 PG_TEST_USER / PG_TEST_PASSWORD)
 */
@SpringBootTest(properties = {
        "spring.datasource.url=${PG_TEST_URL}",
        "spring.datasource.username=${PG_TEST_USER:postgres}",
        "spring.datasource.password=${PG_TEST_PASSWORD:}",
        "spring.jpa.hibernate.ddl-auto=none"
})
@ActiveProfiles("test")
@EnabledIfEnvironmentVariable(named = "PG_TEST_URL", matches = "jdbc:postgresql://(localhost|127[.]0[.]0[.]1)(:[0-9]+)?/[A-Za-z0-9]+(_[A-Za-z0-9]+)*_test([?].*)?")
class ReservationPostgresConcurrencyTest {

    private static final ZoneId SEOUL = ZoneId.of("Asia/Seoul");

    @Autowired ReservationService service;
    @Autowired MemberRepository members;
    @Autowired ReservationSlotRepository slots;
    @Autowired JdbcTemplate jdbc;

    @BeforeEach
    void reset() {
        // 삭제 전에 실제 접속 DB가 테스트 전용인지 확인한다.
        assertThat(jdbc.queryForObject("SELECT current_database()", String.class)).endsWith("_test");
        jdbc.update("DELETE FROM reservation");
        jdbc.update("DELETE FROM reservation_slot");
        jdbc.update("DELETE FROM member");
    }

    @Test
    @DisplayName("부분 유니크 인덱스가 DB에서 같은 회원의 CONFIRMED 2건을 막고, 취소 건은 허용한다")
    void partialUniqueIndexBlocksSecondConfirmed() {
        long memberId = members.save(new Member("idx", "pw")).getMemberId();
        long s1 = slot(10).getSlotId();
        long s2 = slot(10).getSlotId();
        String insert = "INSERT INTO reservation(member_id, slot_id, reservation_number, status, confirmed_at)"
                + " VALUES (?, ?, ?, ?, now())";
        jdbc.update(insert, memberId, s1, "N1", "CONFIRMED");
        assertThat(org.assertj.core.api.Assertions.catchThrowable(
                () -> jdbc.update(insert, memberId, s2, "N2", "CONFIRMED")))
                .isInstanceOf(org.springframework.dao.DuplicateKeyException.class);
        jdbc.update(insert, memberId, s2, "N3", "CANCELLED");
    }

    @Test
    @DisplayName("같은 회원이 서로 다른 슬롯에 동시에 확정하면 1건만 성공하고 나머지는 QUEUE_409_2")
    @Timeout(60)
    void sameMemberDifferentSlotsConcurrently() throws Exception {
        for (int round = 0; round < 10; round++) {
            reset();
            long memberId = members.save(new Member("m" + round, "pw")).getMemberId();
            var slotIds = List.of(slot(10).getSlotId(), slot(10).getSlotId(), slot(10).getSlotId());
            var results = runConcurrently(slotIds.stream()
                    .<Runnable>map(id -> () -> service.confirm(memberId, id, "s")).toList());
            assertThat(results.stream().filter(r -> r == null).count()).isEqualTo(1);
            results.stream().filter(r -> r != null).forEach(r ->
                    assertThat(r).isInstanceOfSatisfying(BusinessException.class, e ->
                            assertThat(e.errorCode()).isEqualTo(QueueErrorCode.ALREADY_RESERVED)));
            assertThat(jdbc.queryForObject(
                    "SELECT count(*) FROM reservation WHERE status='CONFIRMED'", Integer.class)).isEqualTo(1);
        }
    }

    @Test
    @DisplayName("정원 3인 슬롯에 10명이 동시에 확정하면 3건만 성공하고 슬롯이 닫힌다")
    @Timeout(60)
    void capacityNotExceededConcurrently() throws Exception {
        long slotId = slot(3).getSlotId();
        List<Runnable> calls = new ArrayList<>();
        for (int i = 0; i < 10; i++) {
            long memberId = members.save(new Member("u" + i, "pw")).getMemberId();
            calls.add(() -> service.confirm(memberId, slotId, "s"));
        }
        var results = runConcurrently(calls);
        assertThat(results.stream().filter(r -> r == null).count()).isEqualTo(3);
        results.stream().filter(r -> r != null).forEach(r ->
                assertThat(r).isInstanceOfSatisfying(BusinessException.class, e ->
                        assertThat(e.errorCode()).isEqualTo(ReservationErrorCode.SLOT_CLOSED)));
        assertThat(jdbc.queryForObject("SELECT count(*) FROM reservation WHERE slot_id=? AND status='CONFIRMED'",
                Integer.class, slotId)).isEqualTo(3);
        assertThat(jdbc.queryForObject("SELECT is_available FROM reservation_slot WHERE slot_id=?",
                Boolean.class, slotId)).isFalse();
    }

    private ReservationSlot slot(int capacity) {
        LocalDateTime start = LocalDateTime.now(SEOUL).plusDays(1).truncatedTo(ChronoUnit.HOURS);
        return slots.save(new ReservationSlot(start, start.plusHours(1), capacity, true));
    }

    /** 모든 호출을 동시에 출발시키고, 성공은 null, 실패는 던진 예외로 돌려준다. */
    private List<Throwable> runConcurrently(List<Runnable> calls) throws Exception {
        var pool = Executors.newFixedThreadPool(calls.size());
        try {
            return runAll(pool, calls);
        } finally {
            pool.shutdownNow();
        }
    }

    private List<Throwable> runAll(java.util.concurrent.ExecutorService pool, List<Runnable> calls) throws Exception {
        var start = new CountDownLatch(1);
        var ready = new CountDownLatch(calls.size());
        List<Future<Throwable>> futures = new ArrayList<>();
        for (Runnable call : calls) {
            futures.add(pool.submit(() -> {
                ready.countDown();
                start.await();
                try {
                    call.run();
                    return null;
                } catch (Throwable t) {
                    return t;
                }
            }));
        }
        ready.await(); // 모든 스레드가 출발선에 선 뒤 동시에 시작
        start.countDown();
        List<Throwable> results = new ArrayList<>();
        for (var f : futures) {
            results.add(f.get(30, java.util.concurrent.TimeUnit.SECONDS));
        }
        return results;
    }
}
