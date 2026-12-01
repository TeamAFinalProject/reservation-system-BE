package com.asbg.backend.domain.reservation.domain;

import com.asbg.backend.domain.member.domain.Member;
import com.asbg.backend.domain.slot.domain.ReservationSlot;
import jakarta.persistence.Column;
import jakarta.persistence.Entity;
import jakarta.persistence.EnumType;
import jakarta.persistence.Enumerated;
import jakarta.persistence.FetchType;
import jakarta.persistence.ForeignKey;
import jakarta.persistence.GeneratedValue;
import jakarta.persistence.GenerationType;
import jakarta.persistence.Id;
import jakarta.persistence.JoinColumn;
import jakarta.persistence.ManyToOne;
import jakarta.persistence.Table;
import jakarta.persistence.UniqueConstraint;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

import java.time.LocalDateTime;

// 1인 1매: 회원은 전체 시간대를 통틀어 CONFIRMED 예약을 하나만 가질 수 있습니다. 취소 이력은 여러 개 남을 수 있습니다.
// 이 제약은 PostgreSQL의 Partial Unique Index(uk_reservation_confirmed_member)로 겁니다.
// JPA 어노테이션으로는 표현할 수 없어 DB에 직접 적용해야 하며, ddl-auto로는 생성되지 않습니다.
@Entity
@Table(name = "reservation",
        uniqueConstraints = @UniqueConstraint(name = "uk_reservation_number", columnNames = "reservation_number"))
public class Reservation {
    @Id
    @GeneratedValue(strategy = GenerationType.IDENTITY)
    @Column(name = "reservation_id")
    private Long reservationId;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "member_id", nullable = false, updatable = false,
            foreignKey = @ForeignKey(name = "fk_reservation_member"))
    private Member member;

    @ManyToOne(fetch = FetchType.LAZY, optional = false)
    @JoinColumn(name = "slot_id", nullable = false, updatable = false,
            foreignKey = @ForeignKey(name = "fk_reservation_slot"))
    private ReservationSlot slot;

    @Column(name = "reservation_number", nullable = false, length = 20, updatable = false)
    private String reservationNumber;

    // JdbcTypeCode가 없으면 일부 DB에서 VARCHAR 대신 enum 타입으로 만들어집니다.
    @Enumerated(EnumType.STRING)
    @JdbcTypeCode(SqlTypes.VARCHAR)
    @Column(nullable = false, length = 20)
    private ReservationStatus status;

    // DB 기본값은 DB 세션 시간대를 따르므로 두지 않고, 서비스 Clock(한국 시간) 기준의 값을 저장합니다.
    @Column(name = "confirmed_at", nullable = false, updatable = false)
    private LocalDateTime confirmedAt;

    @Column(name = "cancelled_at")
    private LocalDateTime cancelledAt;

    protected Reservation() {
    }

    // 예약은 확정 상태로만 만들어집니다. 예약번호와 확정 시각은 호출하는 쪽에서 만들어 넘깁니다.
    // confirmedAt은 확정 서비스가 주입받은 Clock으로 만듭니다: LocalDateTime.now(clock)
    public Reservation(Member member, ReservationSlot slot, String reservationNumber, LocalDateTime confirmedAt) {
        this.member = member;
        this.slot = slot;
        this.reservationNumber = reservationNumber;
        this.status = ReservationStatus.CONFIRMED;
        this.confirmedAt = confirmedAt;
    }

    // 취소 시각은 호출하는 쪽이 서비스 Clock(한국 시간)으로 만들어 넘깁니다.
    public void cancel(LocalDateTime cancelledAt) {
        this.status = ReservationStatus.CANCELLED;
        this.cancelledAt = cancelledAt;
    }

    public Long getReservationId() {
        return reservationId;
    }

    public Member getMember() {
        return member;
    }

    public ReservationSlot getSlot() {
        return slot;
    }

    public String getReservationNumber() {
        return reservationNumber;
    }

    public ReservationStatus getStatus() {
        return status;
    }

    public LocalDateTime getConfirmedAt() {
        return confirmedAt;
    }

    public LocalDateTime getCancelledAt() {
        return cancelledAt;
    }
}
