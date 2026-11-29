package com.asbg.backend.domain.slot.service;

import com.asbg.backend.domain.slot.dto.response.AvailableDatesResponse;
import com.asbg.backend.domain.slot.dto.response.AvailableDatesResponse.DateResponse;
import com.asbg.backend.domain.slot.dto.response.SlotsResponse;
import com.asbg.backend.domain.slot.dto.response.SlotsResponse.SlotResponse;
import com.asbg.backend.domain.slot.repository.ReservationSlotRepository;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.util.List;

@Service
@Profile("!smoke")
@Transactional(readOnly = true)
public class ReservationSlotService {
    private final ReservationSlotRepository slots;
    private final Clock clock;

    public ReservationSlotService(ReservationSlotRepository slots, Clock clock) {
        this.slots = slots;
        this.clock = clock;
    }

    // 아직 시작하지 않은 시간대가 있는 날짜만 보여줍니다. 날짜별 집계는 DB에서 합니다.
    public AvailableDatesResponse getAvailableDates() {
        LocalDateTime now = LocalDateTime.now(clock);
        List<DateResponse> dates = slots.findDateAvailabilityAfter(now).stream()
                .map(row -> new DateResponse(row.getDate(), row.getAvailable()))
                .toList();
        return new AvailableDatesResponse(dates);
    }

    // 해당 날짜에 시작하는 시간대를 시작 시각 순으로 조회합니다.
    // 이미 시작한 시간대는 DB 값과 상관없이 예약 마감으로 보여줍니다.
    public SlotsResponse getSlotsByDate(LocalDate date) {
        LocalDateTime now = LocalDateTime.now(clock);
        List<SlotResponse> slotResponses = slots
                .findAllByStartAtGreaterThanEqualAndStartAtLessThanOrderByStartAtAsc(
                        date.atStartOfDay(), date.plusDays(1).atStartOfDay())
                .stream()
                .map(slot -> new SlotResponse(
                        slot.getSlotId(), slot.getStartAt(), slot.getEndAt(),
                        slot.isAvailable() && slot.getStartAt().isAfter(now)))
                .toList();
        return new SlotsResponse(slotResponses);
    }
}
