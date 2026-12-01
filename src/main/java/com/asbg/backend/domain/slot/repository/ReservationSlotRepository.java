package com.asbg.backend.domain.slot.repository;

import com.asbg.backend.domain.slot.domain.ReservationSlot;
import org.springframework.data.jpa.repository.JpaRepository;
import org.springframework.data.jpa.repository.Query;
import org.springframework.data.repository.query.Param;

import jakarta.persistence.LockModeType;
import org.springframework.data.jpa.repository.Lock;
import java.util.Optional;

import java.time.LocalDateTime;
import java.util.List;

public interface ReservationSlotRepository extends JpaRepository<ReservationSlot, Long> {
    // 날짜 목록용: 아직 시작하지 않은 시간대만 날짜별로 묶고, 하나라도 예약 가능하면 true입니다.
    @Query(value = """
            SELECT CAST(start_at AS DATE) AS date,
                   BOOL_OR(is_available) AS available
            FROM reservation_slot
            WHERE start_at > :now
            GROUP BY CAST(start_at AS DATE)
            ORDER BY CAST(start_at AS DATE)
            """, nativeQuery = true)
    List<DateAvailability> findDateAvailabilityAfter(@Param("now") LocalDateTime now);

    // 특정 날짜의 시간대용: start 이상, end 미만에 시작하는 시간대 (시작 시각 순)
    List<ReservationSlot> findAllByStartAtGreaterThanEqualAndStartAtLessThanOrderByStartAtAsc(
            LocalDateTime start, LocalDateTime end);

    // 확정용: 같은 시간대의 동시 확정이 순서대로 처리되도록 슬롯 행을 잠그고 읽습니다.
    @Lock(LockModeType.PESSIMISTIC_WRITE)
    @Query("select slot from ReservationSlot slot where slot.slotId = :slotId")
    Optional<ReservationSlot> findLockedById(@Param("slotId") Long slotId);
}
