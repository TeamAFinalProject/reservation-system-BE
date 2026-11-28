package com.asbg.backend.domain.slot.repository;

import com.asbg.backend.domain.slot.domain.ReservationSlot;
import org.springframework.data.jpa.repository.JpaRepository;

import java.time.LocalDateTime;
import java.util.List;

public interface ReservationSlotRepository extends JpaRepository<ReservationSlot, Long> {
    // 날짜 목록용: from 이후에 시작하는 모든 시간대 (시작 시각 순)
    List<ReservationSlot> findAllByStartAtGreaterThanEqualOrderByStartAtAsc(LocalDateTime from);

    // 특정 날짜의 시간대용: start 이상, end 미만에 시작하는 시간대 (시작 시각 순)
    List<ReservationSlot> findAllByStartAtGreaterThanEqualAndStartAtLessThanOrderByStartAtAsc(
            LocalDateTime start, LocalDateTime end);
}