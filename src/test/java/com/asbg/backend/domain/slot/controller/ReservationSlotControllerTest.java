package com.asbg.backend.domain.slot.controller;

import com.asbg.backend.domain.member.domain.MemberPrincipal;
import com.asbg.backend.domain.queue.domain.QueueErrorCode;
import com.asbg.backend.domain.queue.service.AdmissionTokenVerifier;
import com.asbg.backend.domain.slot.domain.ReservationSlot;
import com.asbg.backend.domain.slot.repository.ReservationSlotRepository;
import com.asbg.backend.global.exception.BusinessException;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Import;
import org.springframework.context.annotation.Primary;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.web.servlet.MockMvc;

import java.time.Clock;
import java.time.LocalDate;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.util.List;

import static org.hamcrest.Matchers.*;
import static org.mockito.ArgumentMatchers.anyLong;
import static org.mockito.ArgumentMatchers.isNull;
import static org.mockito.Mockito.doThrow;
import static org.mockito.Mockito.verify;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.authentication;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Import(ReservationSlotControllerTest.FixedClockConfig.class)
class ReservationSlotControllerTest {
    private static final String ADMISSION_TOKEN_HEADER = "X-Admission-Token";
    private static final String ADMISSION_TOKEN = "test-admission-token";
    private static final int CAPACITY = 6;

    // 실제 로그인(MemberSessionService)이 만드는 것과 같은 모양의 로그인 정보입니다.
    private static final Authentication MEMBER = UsernamePasswordAuthenticationToken.authenticated(
            new MemberPrincipal(1L, "test-member"), null, List.of());

    @Autowired
    private MockMvc mvc;

    @Autowired
    private ReservationSlotRepository slots;

    @MockitoBean
    private AdmissionTokenVerifier admissionTokenVerifier;

    // 테스트에서는 "지금"을 2026-12-01 15:00(한국 시간)으로 고정합니다.
    private static final ZoneId SEOUL = ZoneId.of("Asia/Seoul");
    private static final LocalDate today = LocalDate.of(2026, 12, 1);
    private static final LocalDateTime NOW = today.atTime(15, 0);

    // 운영용 시계(ClockConfig) 대신 멈춘 시계를 꽂습니다.
    @TestConfiguration
    static class FixedClockConfig {
        @Bean
        @Primary
        Clock fixedClock() {
            return Clock.fixed(NOW.atZone(SEOUL).toInstant(), SEOUL);
        }
    }

    private final LocalDate yesterday = today.minusDays(1);
    private final LocalDate tomorrow = today.plusDays(1);
    private final LocalDate dayAfterTomorrow = today.plusDays(2);

    @BeforeEach
    void setUp() {
        slots.deleteAll();
        slots.saveAll(List.of(
                // 어제: 지난 날짜라 날짜 목록에서 빠져야 함
                slot(yesterday, 11, true),
                // 오늘: 둘 다 15시 전에 이미 시작해서 날짜 목록에서 빠져야 함
                slot(today, 10, true),
                slot(today, 14, true),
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
                        .with(authentication(MEMBER))
                        .header(ADMISSION_TOKEN_HEADER, ADMISSION_TOKEN))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.success").value(true))
                .andExpect(jsonPath("$.data.dates", hasSize(2)))
                .andExpect(jsonPath("$.data.dates[0].date").value(tomorrow.toString()))
                .andExpect(jsonPath("$.data.dates[0].isAvailable").value(true))
                .andExpect(jsonPath("$.data.dates[1].date").value(dayAfterTomorrow.toString()))
                .andExpect(jsonPath("$.data.dates[1].isAvailable").value(false));
        verify(admissionTokenVerifier).verify(1L, ADMISSION_TOKEN);
    }

    @Test
    void returnsSlotsOfTheDateInStartTimeOrder() throws Exception {
        mvc.perform(get("/api/slots/")
                        .param("date", tomorrow.toString())
                        .with(authentication(MEMBER))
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
                        .with(authentication(MEMBER))
                        .header(ADMISSION_TOKEN_HEADER, ADMISSION_TOKEN))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.slots", hasSize(2)));
    }

    @Test
    void marksAlreadyStartedSlotsAsUnavailable() throws Exception {
        // DB에는 둘 다 예약 가능(true)이지만, 지금(15시)보다 먼저 시작해서 마감으로 보여야 함
        mvc.perform(get("/api/slots/")
                        .param("date", today.toString())
                        .with(authentication(MEMBER))
                        .header(ADMISSION_TOKEN_HEADER, ADMISSION_TOKEN))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.slots", hasSize(2)))
                .andExpect(jsonPath("$.data.slots[0].isAvailable").value(false))
                .andExpect(jsonPath("$.data.slots[1].isAvailable").value(false));
    }

    @Test
    void returnsEmptySlotsWhenTheDateHasNoSlot() throws Exception {
        mvc.perform(get("/api/slots/")
                        .param("date", today.plusDays(10).toString())
                        .with(authentication(MEMBER))
                        .header(ADMISSION_TOKEN_HEADER, ADMISSION_TOKEN))
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.slots", hasSize(0)));
    }

    @Test
    void returnsForbiddenWithoutAdmissionToken() throws Exception {
        doThrow(new BusinessException(QueueErrorCode.NOT_ADMITTED))
                .when(admissionTokenVerifier).verify(anyLong(), isNull());

        mvc.perform(get("/api/slots/dates").with(authentication(MEMBER)))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.success").value(false))
                .andExpect(jsonPath("$.code").value("QUEUE_403_1"))
                .andExpect(jsonPath("$.data").value(nullValue()));
        mvc.perform(get("/api/slots/")
                        .param("date", tomorrow.toString())
                        .with(authentication(MEMBER)))
                .andExpect(status().isForbidden())
                .andExpect(jsonPath("$.code").value("QUEUE_403_1"));
    }

    @Test
    void returnsBadRequestForInvalidOrMissingDate() throws Exception {
        mvc.perform(get("/api/slots/")
                        .param("date", "2026/12/01")
                        .with(authentication(MEMBER))
                        .header(ADMISSION_TOKEN_HEADER, ADMISSION_TOKEN))
                .andExpect(status().isBadRequest())
                .andExpect(jsonPath("$.success").value(false))
                .andExpect(jsonPath("$.code").value("COMMON_400"));
        mvc.perform(get("/api/slots/")
                        .with(authentication(MEMBER))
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
