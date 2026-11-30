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
import org.hibernate.annotations.ColumnDefault;
import org.hibernate.annotations.Generated;
import org.hibernate.annotations.JdbcTypeCode;
import org.hibernate.type.SqlTypes;

import java.time.LocalDateTime;

// 같은 회원이 같은 시간대에 CONFIRMED 예약을 두 개 가질 수 없는 제약은 PostgreSQL의 Partial Unique Index로 겁니다.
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

    @Generated
    @ColumnDefault("CURRENT_TIMESTAMP")
    @Column(name = "confirmed_at", nullable = false, insertable = false, updatable = false)
    private LocalDateTime confirmedAt;

    @Column(name = "cancelled_at")
    private LocalDateTime cancelledAt;

    protected Reservation() {
    }

    // 예약은 확정 상태로만 만들어집니다. 예약번호는 호출하는 쪽에서 만들어 넘깁니다.
    public Reservation(Member member, ReservationSlot slot, String reservationNumber) {
        this.member = member;
        this.slot = slot;
        this.reservationNumber = reservationNumber;
        this.status = ReservationStatus.CONFIRMED;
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
