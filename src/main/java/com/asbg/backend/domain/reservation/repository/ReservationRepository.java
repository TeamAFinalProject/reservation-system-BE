package com.asbg.backend.domain.reservation.repository;

import com.asbg.backend.domain.reservation.domain.Reservation;
import org.springframework.data.jpa.repository.EntityGraph;
import org.springframework.data.jpa.repository.JpaRepository;

import java.util.List;

public interface ReservationRepository extends JpaRepository<Reservation, Long> {
    // 내 예약 조회용: 슬롯을 함께 읽어 N+1 문제를 막고, 최근에 만든 예약부터 보여줍니다.
    @EntityGraph(attributePaths = "slot")
    List<Reservation> findAllByMemberMemberIdOrderByReservationIdDesc(Long memberId);
}
