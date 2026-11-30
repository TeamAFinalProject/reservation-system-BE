package com.asbg.backend.domain.reservation.domain;

import com.asbg.backend.domain.member.domain.Member;
import com.asbg.backend.domain.slot.domain.ReservationSlot;
import jakarta.persistence.EntityManager;
import org.hibernate.Hibernate;
import org.hibernate.exception.ConstraintViolationException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;

// 매핑 테스트입니다. 기본 H2에는 Partial Unique Index가 없어 중복 확정 차단은 여기서 검증하지 않습니다.
@SpringBootTest
@ActiveProfiles("test")
@Transactional
class ReservationTest {
    @Autowired
    private EntityManager entityManager;

    @Autowired
    private JdbcTemplate jdbc;

    private Member member;
    private ReservationSlot slot;

    @BeforeEach
    void setUp() {
        member = new Member("reservation-entity-test", "encoded-password");
        LocalDateTime startAt = LocalDateTime.of(2026, 12, 1, 10, 0);
        slot = new ReservationSlot(startAt, startAt.plusHours(1), 6, true);
        entityManager.persist(member);
        entityManager.persist(slot);
    }

    @Test
    void newReservationIsConfirmedWithDatabaseDefaultTimeAndNoCancelTime() {
        Reservation reservation = persist("TEST-0001");

        Reservation found = reload(reservation);

        assertThat(found.getReservationId()).isNotNull();
        assertThat(found.getReservationNumber()).isEqualTo("TEST-0001");
        assertThat(found.getStatus()).isEqualTo(ReservationStatus.CONFIRMED);
        assertThat(found.getConfirmedAt()).isNotNull();
        assertThat(found.getCancelledAt()).isNull();
    }

    @Test
    void fillsConfirmedAtRightAfterInsertWithoutReload() {
        Reservation reservation = persist("TEST-0001");
        entityManager.flush();

        assertThat(reservation.getConfirmedAt()).isNotNull();
    }

    @Test
    void usesDatabaseDefaultWhenRowIsInsertedWithoutConfirmedAt() {
        entityManager.flush();

        insertRow("CONFIRMED", "TEST-0001");

        assertThat(jdbc.queryForObject("select confirmed_at from reservation", LocalDateTime.class)).isNotNull();
    }

    @Test
    void loadsMemberAndSlotLazily() {
        Reservation reservation = persist("TEST-0001");

        Reservation found = reload(reservation);

        assertThat(Hibernate.isInitialized(found.getMember())).isFalse();
        assertThat(Hibernate.isInitialized(found.getSlot())).isFalse();
        assertThat(found.getMember().getUsername()).isEqualTo("reservation-entity-test");
        assertThat(found.getSlot().getStartAt()).isEqualTo(LocalDateTime.of(2026, 12, 1, 10, 0));
    }

    @Test
    void storesStatusAsString() {
        Reservation reservation = persist("TEST-0001");
        entityManager.flush();
        assertThat(storedStatus()).isEqualTo("CONFIRMED");

        // 취소 메서드는 취소 API에서 정할 예정이라, 테스트에서만 필드를 직접 바꿉니다.
        ReflectionTestUtils.setField(reservation, "status", ReservationStatus.CANCELLED);
        ReflectionTestUtils.setField(reservation, "cancelledAt", LocalDateTime.of(2026, 11, 30, 12, 0));
        Reservation found = reload(reservation);

        assertThat(storedStatus()).isEqualTo("CANCELLED");
        assertThat(found.getStatus()).isEqualTo(ReservationStatus.CANCELLED);
        assertThat(found.getCancelledAt()).isEqualTo(LocalDateTime.of(2026, 11, 30, 12, 0));
    }

    @Test
    void definesColumnsAsInErd() {
        assertThat(column("STATUS")).isEqualTo("CHARACTER VARYING(20) NO");
        assertThat(column("RESERVATION_NUMBER")).isEqualTo("CHARACTER VARYING(20) NO");
        assertThat(column("MEMBER_ID")).isEqualTo("BIGINT NO");
        assertThat(column("SLOT_ID")).isEqualTo("BIGINT NO");
        assertThat(column("CONFIRMED_AT")).isEqualTo("TIMESTAMP NO");
        assertThat(column("CANCELLED_AT")).isEqualTo("TIMESTAMP YES");
    }

    @Test
    void rejectsReservationNumberLongerThan20Characters() {
        assertThatThrownBy(() -> {
            persist("A".repeat(21));
            entityManager.flush();
        }).hasMessageContaining("too long");
    }

    @Test
    void rejectsMissingReservationNumber() {
        assertNotNullViolation(new Reservation(member, slot, null));
    }

    @Test
    void rejectsMissingMember() {
        assertNotNullViolation(new Reservation(null, slot, "TEST-0001"));
    }

    @Test
    void rejectsMissingSlot() {
        assertNotNullViolation(new Reservation(member, null, "TEST-0001"));
    }

    @Test
    void rejectsDuplicateReservationNumber() {
        persist("TEST-0001");

        assertThatThrownBy(() -> {
            persist("TEST-0001");
            entityManager.flush();
        }).isInstanceOfSatisfying(ConstraintViolationException.class, exception ->
                assertThat(exception.getConstraintName()).containsIgnoringCase("uk_reservation_number"));
    }

    // 일반 UNIQUE(member_id, slot_id)가 없어야 취소 후 같은 시간대를 다시 예약할 수 있습니다.
    @Test
    void keepsCancelledHistoryAlongsideNewReservationForSameMemberAndSlot() {
        entityManager.flush();
        insertRow("CANCELLED", "TEST-0001");

        persist("TEST-0002");
        entityManager.flush();

        assertThat(jdbc.queryForObject(
                "select count(*) from reservation where member_id = ? and slot_id = ?",
                Integer.class, member.getMemberId(), slot.getSlotId())).isEqualTo(2);
    }

    @Test
    void preventsDeletingMemberThatHasReservation() {
        persist("TEST-0001");
        entityManager.flush();

        assertThatThrownBy(() -> jdbc.update("delete from member where member_id = ?", member.getMemberId()))
                .message().containsIgnoringCase("fk_reservation_member");
    }

    @Test
    void preventsDeletingSlotThatHasReservation() {
        persist("TEST-0001");
        entityManager.flush();

        assertThatThrownBy(() -> jdbc.update("delete from reservation_slot where slot_id = ?", slot.getSlotId()))
                .message().containsIgnoringCase("fk_reservation_slot");
    }

    private void assertNotNullViolation(Reservation reservation) {
        assertThatThrownBy(() -> entityManager.persist(reservation))
                .isInstanceOfSatisfying(ConstraintViolationException.class,
                        exception -> assertThat(exception.getSQLState()).isEqualTo("23502"));
    }

    private Reservation persist(String reservationNumber) {
        Reservation reservation = new Reservation(member, slot, reservationNumber);
        entityManager.persist(reservation);
        return reservation;
    }

    private Reservation reload(Reservation reservation) {
        entityManager.flush();
        entityManager.clear();
        return entityManager.find(Reservation.class, reservation.getReservationId());
    }

    private void insertRow(String status, String reservationNumber) {
        jdbc.update("insert into reservation (status, member_id, slot_id, reservation_number) values (?, ?, ?, ?)",
                status, member.getMemberId(), slot.getSlotId(), reservationNumber);
    }

    private String storedStatus() {
        return jdbc.queryForObject("select status from reservation", String.class);
    }

    // H2와 PostgreSQL의 표기 차이(대소문자, "without time zone")는 맞춰서 비교합니다.
    private String column(String name) {
        return jdbc.queryForObject("""
                select replace(upper(data_type
                       || case when character_maximum_length is null then ''
                               else '(' || character_maximum_length || ')' end
                       || ' ' || is_nullable), ' WITHOUT TIME ZONE', '')
                from information_schema.columns
                where upper(table_name) = 'RESERVATION' and upper(column_name) = ?
                """, String.class, name);
    }
}
