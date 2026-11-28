package com.asbg.backend.domain.slot.controller;

import com.asbg.backend.domain.slot.domain.ReservationSlot;
import com.asbg.backend.domain.slot.repository.ReservationSlotRepository;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.web.servlet.MockMvc;

import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.List;

import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.notNullValue;
import static org.hamcrest.Matchers.nullValue;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.user;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
class ReservationSlotControllerTest {
    private static final String ADMISSION_TOKEN_HEADER = "X-Admission-Token";
    private static final String ADMISSION_TOKEN = "test-admission-token";
    private static final int CAPACITY = 6;

    @Autowired
    private MockMvc mvc;

    @Autowired
    private ReservationSlotRepository slots;

    // 서비스와 같은 기준(한국 시간)으로 날짜를 만듭니다.
    private final LocalDate today = LocalDate.now(ZoneId.of("Asia/Seoul"));
    private final LocalDate yesterday = today.minusDays(1);
    private final LocalDate tomorrow = today.plusDays(1);
    private final LocalDate dayAfterTomorrow = today.plusDays(2);

    @BeforeEach
    void setUp() {
        slots.deleteAll();
        slots.saveAll(List.of(
                // 어제: 지난 날짜라 날짜 목록에서 빠져야 함
                slot(yesterday, 11, true),
                // 내일: 하나는 마감, 하나는 가능 → 날짜는 예약 가능
                slot(tomorrow, 12, true),
                slot(tomorrow, 11, false),
                // 모레: 모두 마감 → 날짜는 예약 마감
                slot(dayAfterTomorrow, 11, false),
                slot(dayAfterTomorrow, 12, false)
        ));
    }

    @Test
    void returnsAvailableDatesFromTodayWithDailyAvailability() throws Exception {
        mvc.perform(get("/api/slots/dates")
                        .with(user("test-member"))
                        .header(ADMISSION_TOKEN_HEADER, ADMISSION_TOKEN))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.success").value(true))
                .andExpect(jsonPath("$.data.dates", hasSize(2)))
                .andExpect(jsonPath("$.data.dates[0].date").value(tomorrow.toString()))
                .andExpect(jsonPath("$.data.dates[0].isAvailable").value(true))
                .andExpect(jsonPath("$.data.dates[1].date").value(dayAfterTomorrow.toString()))
                .andExpect(jsonPath("$.data.dates[1].isAvailable").value(false));
    }

    @Test
    void returnsSlotsOfTheDateInStartTimeOrder() throws Exception {
        mvc.perform(get("/api/slots/")
                        .param("date", tomorrow.toString())
                        .with(user("test-member"))
                        .header(ADMISSION_TOKEN_HEADER, ADMISSION_TOKEN))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.success").value(true))
                .andExpect(jsonPath("$.data.slots", hasSize(2)))
                .andExpect(jsonPath("$.data.slots[0].slotId").value(notNullValue()))
                .andExpect(jsonPath("$.data.slots[0].startAt").value(tomorrow + "T11:00:00"))
                .andExpect(jsonPath("$.data.slots[0].endAt").value(tomorrow + "T12:00:00"))
                .andExpect(jsonPath("$.data.slots[0].isAvailable").value(false))
                .andExpect(jsonPath("$.data.slots[1].startAt").value(tomorrow + "T12:00:00"))
                .andExpect(jsonPath("$.data.slots[1].isAvailable").value(true))
                // 엔티티의 capacity는 응답에 나가지 않아야 함
                .andExpect(jsonPath("$.data.slots[0].capacity").doesNotExist());
    }

    @Test
    void acceptsSlotsPathWithoutTrailingSlash() throws Exception {
        mvc.perform(get("/api/slots")
                        .param("date", tomorrow.toString())
                        .with(user("test-member"))
                        .header(ADMISSION_TOKEN_HEADER, ADMISSION_TOKEN))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.slots", hasSize(2)));
    }

    @Test
    void returnsEmptySlotsWhenTheDateHasNoSlot() throws Exception {
        mvc.perform(get("/api/slots/")
                        .param("date", today.plusDays(10).toString())
                        .with(user("test-member"))
                        .header(ADMISSION_TOKEN_HEADER, ADMISSION_TOKEN))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.slots", hasSize(0)));
    }

    @Test
    void returnsForbiddenWithoutAdmissionToken() throws Exception {
        mvc.perform(get("/api/slots/dates").with(user("test-member")))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.success").value(false))
                .andExpect(jsonPath("$.code").value("SLOT_403_1"))
                .andExpect(jsonPath("$.message").value("입장 토큰이 없거나 유효하지 않습니다."))
                .andExpect(jsonPath("$.data").value(nullValue()));
        mvc.perform(get("/api/slots/")
                        .param("date", tomorrow.toString())
                        .with(user("test-member")))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("SLOT_403_1"));
    }

    @Test
    void returnsBadRequestForInvalidOrMissingDate() throws Exception {
        mvc.perform(get("/api/slots/")
                        .param("date", "2026/12/01")
                        .with(user("test-member"))
                        .header(ADMISSION_TOKEN_HEADER, ADMISSION_TOKEN))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.success").value(false))
                .andExpect(jsonPath("$.code").value("COMMON_400"));
        mvc.perform(get("/api/slots/")
                        .with(user("test-member"))
                        .header(ADMISSION_TOKEN_HEADER, ADMISSION_TOKEN))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.code").value("COMMON_400"));
    }

    @Test
    void returnsUnauthorizedWithoutLogin() throws Exception {
        mvc.perform(get("/api/slots/dates").header(ADMISSION_TOKEN_HEADER, ADMISSION_TOKEN))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("COMMON_401"));
    }

    private ReservationSlot slot(LocalDate date, int startHour, boolean isAvailable) {
        LocalDateTime startAt = date.atTime(startHour, 0);
        return new ReservationSlot(startAt, startAt.plusHours(1), CAPACITY, isAvailable);
    }
}
