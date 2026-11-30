package com.asbg.backend.domain.reservation.controller;

import com.asbg.backend.domain.member.domain.Member;
import com.asbg.backend.domain.member.domain.MemberPrincipal;
import com.asbg.backend.domain.slot.domain.ReservationSlot;
import jakarta.persistence.EntityManager;
import jakarta.persistence.EntityManagerFactory;
import org.hibernate.SessionFactory;
import org.hibernate.stat.Statistics;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.jdbc.core.JdbcTemplate;
import org.springframework.security.authentication.UsernamePasswordAuthenticationToken;
import org.springframework.security.core.Authentication;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.json.JsonCompareMode;
import org.springframework.test.web.servlet.MockMvc;
import org.springframework.transaction.annotation.Transactional;

import java.time.LocalDateTime;
import java.util.List;

import static org.assertj.core.api.Assertions.assertThat;
import static org.hamcrest.Matchers.hasSize;
import static org.hamcrest.Matchers.nullValue;
import static org.springframework.security.test.web.servlet.request.SecurityMockMvcRequestPostProcessors.authentication;
import static org.springframework.test.web.servlet.request.MockMvcRequestBuilders.get;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.content;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.jsonPath;
import static org.springframework.test.web.servlet.result.MockMvcResultMatchers.status;

@SpringBootTest(properties = "spring.jpa.properties.hibernate.generate_statistics=true")
@AutoConfigureMockMvc
@ActiveProfiles("test")
@Transactional
class ReservationControllerTest {
    private static final String MY_RESERVATIONS = "/api/reservations/me";

    @Autowired
    private MockMvc mvc;

    @Autowired
    private EntityManager entityManager;

    @Autowired
    private EntityManagerFactory entityManagerFactory;

    @Autowired
    private JdbcTemplate jdbc;

    private Member me;
    private Member other;
    private ReservationSlot firstSlot;
    private ReservationSlot secondSlot;

    @BeforeEach
    void setUp() {
        me = persist(new Member("query-me", "hashed-password"));
        other = persist(new Member("query-other", "hashed-password"));
        firstSlot = persist(slot(LocalDateTime.of(2026, 12, 1, 10, 0)));
        secondSlot = persist(slot(LocalDateTime.of(2026, 12, 2, 13, 0)));
    }

    // 나중에 만든 예약(ID가 큰 쪽)이 먼저 나옵니다. 시작 시각 순서와는 무관합니다.
    @Test
    void returnsMyConfirmedAndCancelledReservationsNewestFirst() throws Exception {
        long cancelled = insertReservation(me, secondSlot, "20261120000125", "CANCELLED",
                LocalDateTime.of(2026, 11, 21, 15, 30));
        long confirmed = insertReservation(me, firstSlot, "20261201000152", "CONFIRMED", null);

        getMyReservations(me)
                .andExpect(status().isOk())
                .andExpect(content().json("""
                        {
                          "success": true,
                          "code": "COMMON_SUCCESS",
                          "message": "요청에 성공했습니다.",
                          "data": {
                            "reservations": [
                              {
                                "reservationId": %d,
                                "reservationNumber": "20261201000152",
                                "status": "CONFIRMED",
                                "startAt": "2026-12-01T10:00:00",
                                "endAt": "2026-12-01T11:00:00",
                                "cancelledAt": null
                              },
                              {
                                "reservationId": %d,
                                "reservationNumber": "20261120000125",
                                "status": "CANCELLED",
                                "startAt": "2026-12-02T13:00:00",
                                "endAt": "2026-12-02T14:00:00",
                                "cancelledAt": "2026-11-21T15:30:00"
                              }
                            ]
                          }
                        }
                        """.formatted(confirmed, cancelled), JsonCompareMode.STRICT));
    }

    @Test
    void doesNotExposeReservationsOfOtherMembers() throws Exception {
        insertReservation(other, firstSlot, "20261201000001", "CONFIRMED", null);
        insertReservation(me, firstSlot, "20261201000002", "CONFIRMED", null);

        getMyReservations(me)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.reservations", hasSize(1)))
                .andExpect(jsonPath("$.data.reservations[0].reservationNumber").value("20261201000002"));
    }

    @Test
    void returnsEmptyListWhenIHaveNoReservation() throws Exception {
        insertReservation(other, firstSlot, "20261201000001", "CONFIRMED", null);

        getMyReservations(me)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.reservations", hasSize(0)));
    }

    @Test
    void returnsUnauthorizedWithoutLogin() throws Exception {
        mvc.perform(get(MY_RESERVATIONS))
                .andExpect(status().isUnauthorized())
                .andExpect(jsonPath("$.code").value("COMMON_401"))
                .andExpect(jsonPath("$.data").value(nullValue()));
    }

    @Test
    void loadsReservationsAndSlotsWithSingleQuery() throws Exception {
        insertReservation(me, firstSlot, "20261201000001", "CANCELLED", LocalDateTime.of(2026, 11, 21, 15, 30));
        insertReservation(me, secondSlot, "20261201000002", "CONFIRMED", null);
        Statistics statistics = entityManagerFactory.unwrap(SessionFactory.class).getStatistics();
        statistics.clear();

        getMyReservations(me)
                .andExpect(status().isOk())
                .andExpect(jsonPath("$.data.reservations", hasSize(2)));

        assertThat(statistics.getPrepareStatementCount()).isEqualTo(1);
    }

    private org.springframework.test.web.servlet.ResultActions getMyReservations(Member member) throws Exception {
        // 실제 로그인(MemberSessionService)이 만드는 것과 같은 모양의 로그인 정보입니다.
        Authentication login = UsernamePasswordAuthenticationToken.authenticated(
                new MemberPrincipal(member.getMemberId(), member.getUsername()), null, List.of());
        return mvc.perform(get(MY_RESERVATIONS).with(authentication(login)));
    }

    // 확정·취소 기능과 무관하게 조회만 검증하도록 ERD 컬럼에 직접 저장합니다.
    private long insertReservation(Member member, ReservationSlot slot, String number, String status,
                                   LocalDateTime cancelledAt) {
        jdbc.update("""
                        INSERT INTO reservation
                            (member_id, slot_id, reservation_number, status, confirmed_at, cancelled_at)
                        VALUES (?, ?, ?, ?, ?, ?)
                        """,
                member.getMemberId(), slot.getSlotId(), number, status,
                LocalDateTime.of(2026, 11, 20, 9, 0), cancelledAt);
        return jdbc.queryForObject(
                "SELECT reservation_id FROM reservation WHERE reservation_number = ?", Long.class, number);
    }

    // 영속성 컨텍스트를 비워야 조회 때 슬롯을 다시 읽으므로 N+1 문제가 가려지지 않습니다.
    private <T> T persist(T entity) {
        entityManager.persist(entity);
        entityManager.flush();
        entityManager.clear();
        return entity;
    }

    private ReservationSlot slot(LocalDateTime startAt) {
        return new ReservationSlot(startAt, startAt.plusHours(1), 6, true);
    }
}
