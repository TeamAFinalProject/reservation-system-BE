package com.asbg.backend.domain.reservation.event;

// 예약 취소가 커밋된 뒤 대기열 쪽(queue 도메인)에 알리는 이벤트입니다.
// 취소된 회원이 다시 대기열에 들어올 수 있도록 '예약 완료' 표시를 지우는 데 사용합니다.
public record ReservationCancelledEvent(long memberId) {
}