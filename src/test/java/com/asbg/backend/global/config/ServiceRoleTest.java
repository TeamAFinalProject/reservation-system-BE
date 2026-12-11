package com.asbg.backend.global.config;

import com.asbg.backend.domain.queue.controller.QueueController;
import com.asbg.backend.domain.queue.service.AdmissionTokenVerifier;
import com.asbg.backend.domain.queue.service.QueueAdmissionScheduler;
import com.asbg.backend.domain.queue.service.QueueReservationEventListener;
import com.asbg.backend.domain.queue.service.QueueSessionEventListener;
import com.asbg.backend.domain.reservation.controller.ReservationController;
import com.asbg.backend.domain.slot.controller.ReservationSlotController;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Nested;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.beans.factory.annotation.Qualifier;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.context.ApplicationContext;
import org.springframework.scheduling.annotation.ScheduledAnnotationBeanPostProcessor;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.web.method.HandlerMethod;
import org.springframework.web.servlet.mvc.method.RequestMappingInfo;
import org.springframework.web.servlet.mvc.method.annotation.RequestMappingHandlerMapping;

import java.lang.annotation.Retention;
import java.lang.annotation.RetentionPolicy;
import java.util.Set;
import java.util.stream.Collectors;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 역할별(booking / queue / 통합) 실제 빈 등록·URL 매핑·스케줄링 등록 검증.
 * Valkey 연결은 지연 생성이라 서버 없이 컨텍스트만 올린다.
 */
class ServiceRoleTest {

    @Retention(RetentionPolicy.RUNTIME)
    @SpringBootTest(properties = {
            "spring.data.redis.host=127.0.0.1",
            "spring.datasource.url=jdbc:h2:mem:service-role;MODE=PostgreSQL;DB_CLOSE_DELAY=-1",
            // 잘못된 환경변수 조합(스케줄러 켜짐)에서도 booking은 막혀야 한다.
            "app.queue.scheduler.enabled=true"
    })
    @interface NoServer {
    }

    private static Set<String> controllers(RequestMappingHandlerMapping mapping) {
        return mapping.getHandlerMethods().values().stream()
                .map(HandlerMethod::getBeanType).map(Class::getSimpleName).collect(Collectors.toSet());
    }

    private static Set<String> paths(RequestMappingHandlerMapping mapping) {
        return mapping.getHandlerMethods().keySet().stream()
                .map(RequestMappingInfo::getPathPatternsCondition)
                .flatMap(c -> c.getPatternValues().stream()).collect(Collectors.toSet());
    }

    @Nested
    @NoServer
    @ActiveProfiles({"test", "valkey-test", "booking"})
    @DisplayName("booking 역할")
    class Booking {
        @Autowired ApplicationContext context;
        @Autowired @Qualifier("requestMappingHandlerMapping") RequestMappingHandlerMapping mapping;

        @Test
        void 예약_시간대_인증_API만_열리고_대기열_API는_닫힌다() {
            assertThat(controllers(mapping)).contains("ReservationController", "ReservationSlotController",
                    "MemberAuthController", "MemberController").doesNotContain("QueueController");
            assertThat(paths(mapping)).contains("/api/reservations", "/api/reservations/me",
                    "/api/reservations/{reservationId}", "/api/slots", "/api/slots/dates")
                    .noneMatch(p -> p.startsWith("/api/queue"));
        }

        @Test
        void 입장토큰_검증과_예약_이벤트_리스너는_유지된다() {
            assertThat(context.getBeanNamesForType(AdmissionTokenVerifier.class)).hasSize(1);
            assertThat(context.getBeanNamesForType(QueueReservationEventListener.class)).hasSize(1);
            assertThat(context.getBeanNamesForType(QueueSessionEventListener.class)).hasSize(1);
        }

        @Test
        void 스케줄러_설정이_켜져_있어도_스케줄링이_등록되지_않는다() {
            assertThat(context.getBeanNamesForType(ScheduledAnnotationBeanPostProcessor.class)).isEmpty();
            assertThat(context.getBeanNamesForType(SchedulingConfig.class)).isEmpty();
        }
    }

    @Nested
    @NoServer
    @ActiveProfiles({"test", "valkey-test", "queue"})
    @DisplayName("queue 역할")
    class Queue {
        @Autowired ApplicationContext context;
        @Autowired @Qualifier("requestMappingHandlerMapping") RequestMappingHandlerMapping mapping;

        @Test
        void 대기열_API와_스케줄러만_켜지고_예약_API는_닫힌다() {
            assertThat(controllers(mapping)).contains("QueueController")
                    .doesNotContain("ReservationController", "ReservationSlotController");
            assertThat(context.getBeanNamesForType(ScheduledAnnotationBeanPostProcessor.class)).hasSize(1);
            assertThat(context.getBeanNamesForType(QueueAdmissionScheduler.class)).hasSize(1);
        }
    }

    @Nested
    @NoServer
    @ActiveProfiles({"test", "valkey-test"})
    @DisplayName("통합 실행(기존 호환)")
    class Combined {
        @Autowired @Qualifier("requestMappingHandlerMapping") RequestMappingHandlerMapping mapping;

        @Test
        void 모든_컨트롤러가_열린다() {
            assertThat(controllers(mapping)).contains("QueueController", "ReservationController",
                    "ReservationSlotController");
        }
    }
}
