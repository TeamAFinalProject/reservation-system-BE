package com.asbg.backend.domain.reservation.service;

import com.asbg.backend.domain.member.domain.Member;
import com.asbg.backend.domain.member.repository.MemberRepository;
import com.asbg.backend.domain.queue.domain.QueueErrorCode;
import com.asbg.backend.domain.reservation.domain.ReservationErrorCode;
import com.asbg.backend.domain.reservation.dto.response.ReservationCancelResponse;
import com.asbg.backend.domain.reservation.dto.response.ReservationConfirmResponse;
import com.asbg.backend.domain.reservation.repository.ReservationRepository;
import com.asbg.backend.domain.slot.domain.ReservationSlot;
import com.asbg.backend.domain.slot.repository.ReservationSlotRepository;
import com.asbg.backend.global.exception.BaseErrorCode;
import com.asbg.backend.global.exception.BusinessException;
import org.assertj.core.api.ThrowableAssert.ThrowingCallable;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.transaction.support.TransactionTemplate;

import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.time.temporal.ChronoUnit;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.Callable;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

/**
 * 예약 확정·취소 서비스 통합 테스트 (H2, Valkey 없이 실행)
 * 동시성 테스트는 실제로 커밋되어야 하므로 클래스에 @Transactional을 쓰지 않고, 매 테스트 전에 테이블을 비웁니다.
 * H2에는 부분 유니크 인덱스가 없어서, 1인 1매의 DB 방어선(uk_reservation_confirmed_member)은 여기서 검증하지 않습니다.
 */
@SpringBootTest(properties = "spring.datasource.url=jdbc:h2:mem:reservation-service;MODE=PostgreSQL;DB_CLOSE_DELAY=-1")
@ActiveProfiles("test")
class ReservationServiceIntegrationTest {

    private static final ZoneId SEOUL = ZoneId.of("Asia/Seoul");

    @Autowired
    private ReservationService service;

    @Autowired
    private ReservationRepository reservations;

    @Autowired
    private ReservationSlotRepository slots;

    @Autowired
    private MemberRepository members;

    @Autowired
    private JdbcTemplate jdbc;

    @Autowired
    private TransactionTemplate tx;

    @BeforeEach
    void resetData() {
        // 운영에서는 DDL로 만드는 시퀀스라 ddl-auto가 만들어 주지 않습니다.
        jdbc.execute("CREATE SEQUENCE IF NOT EXISTS reservation_number_seq START WITH 1 INCREMENT BY 1");
        jdbc.update("DELETE FROM reservation");
        jdbc.update("DELETE FROM reservation_slot");
        jdbc.update("DELETE FROM member");
    }

    // ---------- 확정 ----------

    @Test
    @DisplayName("확정하면 예약이 생기고 번호는 이용일 8자리 + 순번 6자리이다")
    void confirmCreatesReservation() {
        Member member = member("confirm-ok");
        ReservationSlot slot = slot(LocalDateTime.now(SEOUL).plusDays(1), 3, true);

        ReservationConfirmResponse response = service.confirm(member.getMemberId(), slot.getSlotId(), "session-1");

        assertThat(response.status().toString()).isEqualTo("CONFIRMED");
        assertThat(response.reservationNumber()).matches("\\d{14}")
                .startsWith(slot.getStartAt().toLocalDate().format(DateTimeFormatter.BASIC_ISO_DATE));
        assertThat(response.startAt()).isEqualTo(slot.getStartAt());
        assertThat(isAvailable(slot)).isTrue();
    }

    @Test
    @DisplayName("존재하지 않는 시간대는 RESERVATION_404_1")
    void rejectsUnknownSlot() {
        Member member = member("unknown-slot");

        assertError(() -> service.confirm(member.getMemberId(), 999_999L, "session-1"),
                ReservationErrorCode.SLOT_NOT_FOUND);
    }

    @Test
    @DisplayName("이미 시작한 시간대와 닫힌 시간대는 RESERVATION_409_1")
    void rejectsStartedOrClosedSlot() {
        Member member = member("closed-slot");
        ReservationSlot started = slot(LocalDateTime.now(SEOUL).minusHours(1), 3, true);
        ReservationSlot closed = slot(LocalDateTime.now(SEOUL).plusDays(1), 3, false);

        assertError(() -> service.confirm(member.getMemberId(), started.getSlotId(), "session-1"),
                ReservationErrorCode.SLOT_CLOSED);
        assertError(() -> service.confirm(member.getMemberId(), closed.getSlotId(), "session-1"),
                ReservationErrorCode.SLOT_CLOSED);
    }

    @Test
    @DisplayName("이미 확정한 회원은 다른 시간대도 QUEUE_409_2")
    void rejectsSecondConfirmationOfSameMember() {
        Member member = member("already");
        ReservationSlot first = slot(LocalDateTime.now(SEOUL).plusDays(1), 3, true);
        ReservationSlot second = slot(LocalDateTime.now(SEOUL).plusDays(2), 3, true);
        service.confirm(member.getMemberId(), first.getSlotId(), "session-1");

        assertError(() -> service.confirm(member.getMemberId(), second.getSlotId(), "session-1"),
                QueueErrorCode.ALREADY_RESERVED);
    }

    @Test
    @DisplayName("마지막 자리를 확정하면 시간대가 닫히고 다음 회원은 RESERVATION_409_1")
    void closesSlotWhenLastSeatIsTaken() {
        Member first = member("last-1");
        Member second = member("last-2");
        ReservationSlot slot = slot(LocalDateTime.now(SEOUL).plusDays(1), 1, true);

        service.confirm(first.getMemberId(), slot.getSlotId(), "session-1");

        assertThat(isAvailable(slot)).isFalse();
        assertError(() -> service.confirm(second.getMemberId(), slot.getSlotId(), "session-2"),
                ReservationErrorCode.SLOT_CLOSED);
    }

    @Test
    @DisplayName("정원 N인 시간대에 N+a명이 동시에 확정하면 N건만 성공하고 나머지는 RESERVATION_409_1")
    @Timeout(60)
    void confirmsOnlyUpToCapacityConcurrently() throws Exception {
        int capacity = 3;
        int requests = 8;
        ReservationSlot slot = slot(LocalDateTime.now(SEOUL).plusDays(1), capacity, true);
        List<Callable<String>> tasks = new ArrayList<>();
        for (int i = 0; i < requests; i++) {
            Member member = member("concurrent-" + i);
            String sessionId = "session-" + i;
            tasks.add(() -> outcomeOf(() -> service.confirm(member.getMemberId(), slot.getSlotId(), sessionId)));
        }

        List<String> outcomes = runConcurrently(tasks);

        assertThat(outcomes.stream().filter("OK"::equals)).hasSize(capacity);
        assertThat(outcomes.stream().filter(ReservationErrorCode.SLOT_CLOSED.code()::equals))
                .hasSize(requests - capacity);
        assertThat(confirmedCount(slot)).isEqualTo(capacity);
        assertThat(isAvailable(slot)).isFalse();
    }

    // ---------- 취소 ----------

    @Test
    @DisplayName("본인 예약을 취소하면 CANCELLED와 취소 시각이 기록된다")
    void cancelsOwnReservation() {
        Member member = member("cancel-ok");
        ReservationSlot slot = slot(LocalDateTime.now(SEOUL).plusDays(1), 3, true);
        long reservationId = service.confirm(member.getMemberId(), slot.getSlotId(), "session-1").reservationId();

        ReservationCancelResponse response = service.cancel(member.getMemberId(), reservationId);

        assertThat(response.reservationId()).isEqualTo(reservationId);
        assertThat(response.status().toString()).isEqualTo("CANCELLED");
        assertThat(response.cancelledAt()).isNotNull();
        assertThat(statusOf(reservationId)).isEqualTo("CANCELLED");
    }

    @Test
    @DisplayName("이미 취소한 예약은 RESERVATION_409_2")
    void rejectsSecondCancellation() {
        Member member = member("cancel-twice");
        ReservationSlot slot = slot(LocalDateTime.now(SEOUL).plusDays(1), 3, true);
        long reservationId = service.confirm(member.getMemberId(), slot.getSlotId(), "session-1").reservationId();
        service.cancel(member.getMemberId(), reservationId);

        assertError(() -> service.cancel(member.getMemberId(), reservationId),
                ReservationErrorCode.ALREADY_CANCELLED);
    }

    @Test
    @DisplayName("다른 회원의 예약은 RESERVATION_403_1이고 예약은 그대로이다")
    void rejectsCancellationOfOthersReservation() {
        Member owner = member("owner");
        Member other = member("other");
        ReservationSlot slot = slot(LocalDateTime.now(SEOUL).plusDays(1), 3, true);
        long reservationId = service.confirm(owner.getMemberId(), slot.getSlotId(), "session-1").reservationId();

        assertError(() -> service.cancel(other.getMemberId(), reservationId),
                ReservationErrorCode.NOT_RESERVATION_OWNER);
        assertThat(statusOf(reservationId)).isEqualTo("CONFIRMED");
    }

    @Test
    @DisplayName("존재하지 않는 예약은 RESERVATION_404_2")
    void rejectsUnknownReservation() {
        Member member = member("cancel-unknown");

        assertError(() -> service.cancel(member.getMemberId(), 999_999L), ReservationErrorCode.RESERVATION_NOT_FOUND);
    }

    @Test
    @DisplayName("이용이 시작된 예약은 RESERVATION_409_3이고 예약은 그대로이다")
    void rejectsCancellationAfterStart() {
        Member member = member("cancel-started");
        ReservationSlot started = slot(LocalDateTime.now(SEOUL).minusHours(1), 3, true);
        long reservationId = insertConfirmed(member, started, "20260101000001");

        assertError(() -> service.cancel(member.getMemberId(), reservationId), ReservationErrorCode.CANCEL_NOT_ALLOWED);
        assertThat(statusOf(reservationId)).isEqualTo("CONFIRMED");
    }

    @Test
    @DisplayName("정원이 차서 닫힌 시간대에서 1건 취소되면 다시 열리고, 같은 회원이 다시 확정할 수 있다")
    void reopensFullSlotAndAllowsReconfirmation() {
        Member member = member("reopen");
        ReservationSlot slot = slot(LocalDateTime.now(SEOUL).plusDays(1), 1, true);
        long reservationId = service.confirm(member.getMemberId(), slot.getSlotId(), "session-1").reservationId();
        assertThat(isAvailable(slot)).isFalse();

        service.cancel(member.getMemberId(), reservationId);

        assertThat(isAvailable(slot)).isTrue();
        ReservationConfirmResponse again = service.confirm(member.getMemberId(), slot.getSlotId(), "session-2");
        assertThat(again.status().toString()).isEqualTo("CONFIRMED");
    }

    @Test
    @DisplayName("정원이 차지 않았는데 닫혀 있던 시간대는 취소해도 다시 열지 않는다")
    void doesNotReopenSlotClosedForOtherReasons() {
        Member member = member("keep-closed");
        ReservationSlot slot = slot(LocalDateTime.now(SEOUL).plusDays(1), 3, false);
        long reservationId = insertConfirmed(member, slot, "20261231000001");

        service.cancel(member.getMemberId(), reservationId);

        assertThat(isAvailable(slot)).isFalse();
    }

    @Test
    @DisplayName("같은 예약을 동시에 두 번 취소하면 1건은 성공, 1건은 RESERVATION_409_2")
    @Timeout(60)
    void cancelsSameReservationOnlyOnceConcurrently() throws Exception {
        Member member = member("cancel-race");
        ReservationSlot slot = slot(LocalDateTime.now(SEOUL).plusDays(1), 3, true);
        long reservationId = service.confirm(member.getMemberId(), slot.getSlotId(), "session-1").reservationId();
        List<Callable<String>> tasks = List.of(
                () -> outcomeOf(() -> service.cancel(member.getMemberId(), reservationId)),
                () -> outcomeOf(() -> service.cancel(member.getMemberId(), reservationId)));

        List<String> outcomes = runConcurrently(tasks);

        assertThat(outcomes).containsExactlyInAnyOrder("OK", ReservationErrorCode.ALREADY_CANCELLED.code());
        assertThat(statusOf(reservationId)).isEqualTo("CANCELLED");
    }

    @Test
    @DisplayName("남의 예약 번호로 취소해도 슬롯 락을 잡지 않고 바로 403을 돌려준다")
    @Timeout(60)
    void nonOwnerCancellationDoesNotWaitForSlotLock() throws Exception {
        Member owner = member("lock-owner");
        Member other = member("lock-other");
        ReservationSlot slot = slot(LocalDateTime.now(SEOUL).plusDays(1), 3, true);
        long reservationId = service.confirm(owner.getMemberId(), slot.getSlotId(), "session-1").reservationId();

        CountDownLatch locked = new CountDownLatch(1);
        CountDownLatch release = new CountDownLatch(1);
        ExecutorService holder = Executors.newSingleThreadExecutor();
        Future<?> holding = holder.submit(() -> tx.executeWithoutResult(status -> {
            slots.findLockedById(slot.getSlotId()); // 다른 요청이 이 슬롯 락을 쥐고 있는 상황
            locked.countDown();
            awaitQuietly(release);
        }));
        try {
            assertThat(locked.await(10, TimeUnit.SECONDS)).isTrue();

            // 락을 먼저 잡으려 했다면 여기서 대기하다가 락 타임아웃 오류가 납니다.
            assertError(() -> service.cancel(other.getMemberId(), reservationId),
                    ReservationErrorCode.NOT_RESERVATION_OWNER);
        } finally {
            release.countDown();
            holding.get(10, TimeUnit.SECONDS);
            holder.shutdown();
        }
    }

    // ---------- 도우미 ----------

    private Member member(String username) {
        return members.save(new Member(username, "hashed-password"));
    }

    private ReservationSlot slot(LocalDateTime startAt, int capacity, boolean available) {
        // DB는 마이크로초까지만 저장하므로, 비교가 흔들리지 않게 초 단위로 맞춰서 저장합니다.
        LocalDateTime start = startAt.truncatedTo(ChronoUnit.SECONDS);
        return slots.save(new ReservationSlot(start, start.plusHours(1), capacity, available));
    }

    // 확정 기능을 거치지 않고 예약을 직접 넣습니다. (이미 시작한 시간대나 닫힌 시간대의 예약을 만들기 위해)
    private long insertConfirmed(Member member, ReservationSlot slot, String number) {
        jdbc.update("""
                        INSERT INTO reservation
                            (member_id, slot_id, reservation_number, status, confirmed_at, cancelled_at)
                        VALUES (?, ?, ?, 'CONFIRMED', ?, NULL)
                        """,
                member.getMemberId(), slot.getSlotId(), number, LocalDateTime.now(SEOUL).minusDays(1));
        return jdbc.queryForObject(
                "SELECT reservation_id FROM reservation WHERE reservation_number = ?", Long.class, number);
    }

    private boolean isAvailable(ReservationSlot slot) {
        return slots.findById(slot.getSlotId()).orElseThrow().isAvailable();
    }

    private long confirmedCount(ReservationSlot slot) {
        return jdbc.queryForObject(
                "SELECT COUNT(*) FROM reservation WHERE slot_id = ? AND status = 'CONFIRMED'",
                Long.class, slot.getSlotId());
    }

    private String statusOf(long reservationId) {
        return jdbc.queryForObject(
                "SELECT status FROM reservation WHERE reservation_id = ?", String.class, reservationId);
    }

    private void assertError(ThrowingCallable call, BaseErrorCode expected) {
        assertThatThrownBy(call).isInstanceOfSatisfying(BusinessException.class,
                exception -> assertThat(exception.errorCode()).isEqualTo(expected));
    }

    // 성공이면 "OK", 비즈니스 오류면 그 에러 코드 문자열을 돌려줍니다.
    private String outcomeOf(ThrowingCallable call) {
        try {
            call.call();
            return "OK";
        } catch (BusinessException exception) {
            return exception.errorCode().code();
        } catch (Throwable throwable) {
            return "UNEXPECTED:" + throwable;
        }
    }

    // 모든 작업이 준비된 뒤 동시에 출발시킵니다.
    private List<String> runConcurrently(List<Callable<String>> tasks) throws Exception {
        ExecutorService pool = Executors.newFixedThreadPool(tasks.size());
        CountDownLatch ready = new CountDownLatch(tasks.size());
        CountDownLatch start = new CountDownLatch(1);
        try {
            List<Future<String>> futures = new ArrayList<>();
            for (Callable<String> task : tasks) {
                futures.add(pool.submit(() -> {
                    ready.countDown();
                    start.await();
                    return task.call();
                }));
            }
            assertThat(ready.await(10, TimeUnit.SECONDS)).isTrue();
            start.countDown();
            List<String> outcomes = new ArrayList<>();
            for (Future<String> future : futures) {
                outcomes.add(future.get(30, TimeUnit.SECONDS));
            }
            return outcomes;
        } finally {
            pool.shutdownNow();
        }
    }

    private static void awaitQuietly(CountDownLatch latch) {
        try {
            latch.await(30, TimeUnit.SECONDS);
        } catch (InterruptedException exception) {
            Thread.currentThread().interrupt();
        }
    }
}