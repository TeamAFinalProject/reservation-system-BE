package com.asbg.backend.domain.queue.service;

import com.asbg.backend.domain.queue.repository.QueueRepository;
import com.asbg.backend.domain.reservation.event.ReservationConfirmedEvent;
import com.asbg.backend.global.config.SessionStoreConfig;
import lombok.RequiredArgsConstructor;
import lombok.extern.slf4j.Slf4j;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;
import org.springframework.transaction.event.TransactionPhase;
import org.springframework.transaction.event.TransactionalEventListener;
import com.asbg.backend.domain.reservation.event.ReservationCancelledEvent;

/**
 * 예약 확정 뒤 대기열 기록 정리
 * (DB 커밋이 끝난 뒤에만 실행하므로, 예약이 롤백되면 Valkey는 건드리지 않음)
 */
@Slf4j
@Component
@Profile(SessionStoreConfig.ENABLED_PROFILE)
@RequiredArgsConstructor
public class QueueReservationEventListener {
    private final QueueRepository queue;

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    public void onReservationConfirmed(ReservationConfirmedEvent event) {
        // 예약은 이미 확정됐으므로 여기서 실패해도 응답을 되돌리지 않고 경고만 남김
        // (남은 입장 토큰은 만료 시각에 자동으로 정리되고, 중복 예약은 DB 제약이 막음)
        try {
            queue.markReserved(event.memberId());
            queue.leave(event.memberId(), event.sessionId());
        } catch (RuntimeException exception) {
            log.warn("예약 확정 후 대기열 정리에 실패했습니다. memberId={}", event.memberId(), exception);
        }
    }

    @TransactionalEventListener(phase = TransactionPhase.AFTER_COMMIT)
    public void onReservationCancelled(ReservationCancelledEvent event) {
        // 취소는 이미 커밋됐으므로 실패해도 응답을 되돌리지 않고 경고만 남김
        // (이 경우 예약 완료 표시가 남아 대기열 진입이 막힐 수 있어 로그로 확인할 수 있게 함)
        try {
            queue.clearReserved(event.memberId());
        } catch (RuntimeException exception) {
            log.warn("예약 취소 후 예약 완료 표시 해제에 실패했습니다. memberId={}", event.memberId(), exception);
        }
    }
}