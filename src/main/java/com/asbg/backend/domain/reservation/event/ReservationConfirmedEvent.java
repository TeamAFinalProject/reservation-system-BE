package com.asbg.backend.domain.reservation.event;

// 예약이 확정(커밋)된 뒤 대기열 정리를 맡은 쪽(queue 도메인)에 알리는 이벤트입니다.
// reservation 도메인이 queue 저장소를 직접 다루지 않도록 이벤트로 분리했습니다.
public record ReservationConfirmedEvent(long memberId, String sessionId) {
}