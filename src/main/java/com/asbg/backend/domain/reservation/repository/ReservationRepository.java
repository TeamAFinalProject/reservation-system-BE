package com.asbg.backend.domain.reservation.repository;

import com.asbg.backend.domain.reservation.domain.Reservation;
import com.asbg.backend.domain.reservation.domain.ReservationStatus;
import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import java.util.List;
import java.util.Optional;

public interface ReservationRepository extends JpaRepository<Reservation, Long> {
    // 내 예약 조회용: 슬롯을 함께 읽어 N+1 문제를 막고, 최근에 만든 예약부터 보여줍니다.
    @EntityGraph(attributePaths = "slot")
    List<Reservation> findAllByMemberMemberIdOrderByReservationIdDesc(Long memberId);

    // 확정용: 1인 1매 확인 (이 회원에게 이미 확정된 예약이 있는지)
    boolean existsByMemberMemberIdAndStatus(Long memberId, ReservationStatus status);

    // 확정용: 시간대 정원 확인 (이 시간대에 확정된 예약 수)
    long countBySlotSlotIdAndStatus(Long slotId, ReservationStatus status);

    // 확정용: 예약번호 순번. DB에 reservation_number_seq 시퀀스가 있어야 합니다. (운영 DDL에 추가 필요)
    @Query(value = "SELECT nextval('reservation_number_seq')", nativeQuery = true)
    long nextReservationSequence();

    // 취소용: 예약의 소유자와 시간대 ID만 읽습니다.
    // 소유자를 먼저 확인해 남의 예약 번호로 슬롯 락을 잡는 일을 막고, 락을 잡은 뒤에 예약 엔티티를 읽기 위해 엔티티는 불러오지 않습니다.
    @Query("select r.member.memberId as memberId, r.slot.slotId as slotId "
            + "from Reservation r where r.reservationId = :reservationId")
    Optional<ReservationOwnerSlot> findOwnerAndSlotById(@Param("reservationId") Long reservationId);

    interface ReservationOwnerSlot {
        Long getMemberId();

        Long getSlotId();
    }}