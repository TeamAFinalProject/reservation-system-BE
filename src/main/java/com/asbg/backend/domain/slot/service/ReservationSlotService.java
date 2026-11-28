package com.asbg.backend.domain.slot.service;

import com.asbg.backend.domain.slot.domain.ReservationSlot;
import com.asbg.backend.domain.slot.dto.response.AvailableDatesResponse;
import com.asbg.backend.domain.slot.dto.response.AvailableDatesResponse.DateResponse;
import com.asbg.backend.domain.slot.dto.response.SlotsResponse;
import com.asbg.backend.domain.slot.dto.response.SlotsResponse.SlotResponse;
import com.asbg.backend.domain.slot.repository.ReservationSlotRepository;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.List;
import java.util.Map;
import java.util.TreeMap;

@Service
@Profile("!smoke")
@Transactional(readOnly = true)
public class ReservationSlotService {
    // 운영 서버(AWS)는 UTC라서 "오늘"을 한국 시간 기준으로 계산합니다.
    private static final ZoneId SERVICE_ZONE = ZoneId.of("Asia/Seoul");

    private final ReservationSlotRepository slots;

    public ReservationSlotService(ReservationSlotRepository slots) {
        this.slots = slots;
    }

    // 오늘부터의 날짜 목록. 그날 예약 가능한 시간대가 하나라도 있으면 예약 가능, 없으면 마감입니다.
    public AvailableDatesResponse getAvailableDates() {
        LocalDateTime startOfToday = LocalDate.now(SERVICE_ZONE).atStartOfDay();

        Map<LocalDate, Boolean> availabilityByDate = new TreeMap<>();
        for (ReservationSlot slot : slots.findAllByStartAtGreaterThanEqualOrderByStartAtAsc(startOfToday)) {
            availabilityByDate.merge(slot.getStartAt().toLocalDate(), slot.isAvailable(), Boolean::logicalOr);
        }

        List<DateResponse> dates = availabilityByDate.entrySet().stream()
                .map(entry -> new DateResponse(entry.getKey(), entry.getValue()))
                .toList();
        return new AvailableDatesResponse(dates);
    }

    // 해당 날짜 0시 이상, 다음 날 0시 미만에 시작하는 시간대를 시작 시각 순으로 조회합니다.
    public SlotsResponse getSlotsByDate(LocalDate date) {
        List<SlotResponse> slotResponses = slots
                .findAllByStartAtGreaterThanEqualAndStartAtLessThanOrderByStartAtAsc(
                        date.atStartOfDay(), date.plusDays(1).atStartOfDay())
                .stream()
                .map(slot -> new SlotResponse(
                        slot.getSlotId(), slot.getStartAt(), slot.getEndAt(), slot.isAvailable()))
                .toList();
        return new SlotsResponse(slotResponses);
    }
}
