package com.asbg.backend.domain.reservation.service;

import com.asbg.backend.domain.member.domain.Member;
import com.asbg.backend.domain.member.repository.MemberRepository;
import com.asbg.backend.domain.queue.domain.QueueErrorCode;
import com.asbg.backend.domain.reservation.domain.Reservation;
import com.asbg.backend.domain.reservation.domain.ReservationErrorCode;
import com.asbg.backend.domain.reservation.domain.ReservationStatus;
import com.asbg.backend.domain.reservation.dto.response.MyReservationsResponse;
import com.asbg.backend.domain.reservation.dto.response.MyReservationsResponse.ReservationResponse;
import com.asbg.backend.domain.reservation.dto.response.ReservationConfirmResponse;
import com.asbg.backend.domain.reservation.event.ReservationConfirmedEvent;
import com.asbg.backend.domain.reservation.repository.ReservationRepository;
import com.asbg.backend.domain.slot.domain.ReservationSlot;
import com.asbg.backend.domain.slot.repository.ReservationSlotRepository;
import com.asbg.backend.global.exception.BusinessException;
import org.hibernate.exception.ConstraintViolationException;
import org.springframework.context.ApplicationEventPublisher;
import org.springframework.context.annotation.Profile;
import org.springframework.dao.DataIntegrityViolationException;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

import com.asbg.backend.domain.reservation.dto.response.ReservationCancelResponse;
import com.asbg.backend.domain.reservation.event.ReservationCancelledEvent;


import java.time.Clock;
import java.time.LocalDateTime;
import java.time.format.DateTimeFormatter;
import java.util.Locale;

@Service
@Profile("!smoke")
public class ReservationService {
    // 1인 1매를 거는 부분 유니크 인덱스 이름 (운영 DDL과 같아야 합니다)
    private static final String CONFIRMED_MEMBER_INDEX = "uk_reservation_confirmed_member";
    private static final String UNIQUE_VIOLATION_SQL_STATE = "23505";

    // 예약번호 순번은 6자리까지 (이용일 8자리 + 순번 6자리 = 14자리)
    private static final long MAX_RESERVATION_SEQUENCE = 999_999L;

    private final ReservationRepository reservations;
    private final ReservationSlotRepository slots;
    private final MemberRepository members;
    private final ApplicationEventPublisher eventPublisher;
    private final Clock clock;

    public ReservationService(ReservationRepository reservations, ReservationSlotRepository slots,
                              MemberRepository members, ApplicationEventPublisher eventPublisher, Clock clock) {
        this.reservations = reservations;
        this.slots = slots;
        this.members = members;
        this.eventPublisher = eventPublisher;
        this.clock = clock;
    }

    @Transactional(readOnly = true)
    public MyReservationsResponse getMyReservations(long memberId) {
        return new MyReservationsResponse(reservations.findAllByMemberMemberIdOrderByReservationIdDesc(memberId)
                .stream()
                .map(this::toResponse)
                .toList());
    }

    // 예약 확정 (입장 토큰 검증은 컨트롤러에서 끝낸 뒤 호출)
    // @param sessionId: 확정 요청 세션 ID (확정 뒤 이 세션의 대기열 기록을 정리하는 데 사용)
    @Transactional
    public ReservationConfirmResponse confirm(long memberId, long slotId, String sessionId) {
        // 같은 시간대로 동시에 들어온 요청이 정원을 넘지 않도록 슬롯 행을 잠그고 시작합니다.
        ReservationSlot slot = slots.findLockedById(slotId)
                .orElseThrow(() -> new BusinessException(ReservationErrorCode.SLOT_NOT_FOUND));
        LocalDateTime now = LocalDateTime.now(clock);

        if (reservations.existsByMemberMemberIdAndStatus(memberId, ReservationStatus.CONFIRMED)) {
            throw new BusinessException(QueueErrorCode.ALREADY_RESERVED);
        }

        long confirmedCount = reservations.countBySlotSlotIdAndStatus(slotId, ReservationStatus.CONFIRMED);
        if (!slot.isAvailable() || !slot.getStartAt().isAfter(now) || confirmedCount >= slot.getCapacity()) {
            throw new BusinessException(ReservationErrorCode.SLOT_CLOSED);
        }

        Member member = members.getReferenceById(memberId);
        Reservation reservation = save(new Reservation(member, slot, nextReservationNumber(slot), now));

        // 방금 확정으로 정원이 찼다면 조회 API가 마감으로 보여주도록 표시합니다.
        if (confirmedCount + 1 >= slot.getCapacity()) {
            slot.close();
        }

        // 대기열 정리는 커밋이 끝난 뒤 queue 쪽 리스너가 처리합니다.
        eventPublisher.publishEvent(new ReservationConfirmedEvent(memberId, sessionId));

        return new ReservationConfirmResponse(
                reservation.getReservationId(),
                reservation.getReservationNumber(),
                reservation.getStatus(),
                slot.getStartAt(),
                slot.getEndAt());
    }

    // 예약 취소 (본인 예약만, 이용 시작 전까지만 가능)
    // 취소 가능 시점 정책은 팀 검토 중
    // 시점 검사는 이 메서드의 한 곳에만 둡니다.
    @Transactional
    public ReservationCancelResponse cancel(long memberId, long reservationId) {
        // 본인 예약인지 먼저 확인합니다. (남의 예약 번호로 호출해도 슬롯 락을 잡지 않도록)
        ReservationRepository.ReservationOwnerSlot target = reservations.findOwnerAndSlotById(reservationId)
                .orElseThrow(() -> new BusinessException(ReservationErrorCode.RESERVATION_NOT_FOUND));
        if (target.getMemberId() != memberId) {
            throw new BusinessException(ReservationErrorCode.NOT_RESERVATION_OWNER);
        }

        Long slotId = target.getSlotId();
        // 확정과 같은 슬롯 락을 잡아 확정·취소가 정원 계산을 엇갈리게 하지 않도록 합니다.
        // 같은 예약의 동시 취소도 여기서 직렬화되며, 예약 엔티티는 락을 잡은 뒤에 읽으므로 최신 상태를 봅니다.
        ReservationSlot slot = slots.findLockedById(slotId)
                .orElseThrow(() -> new BusinessException(ReservationErrorCode.SLOT_NOT_FOUND));
        Reservation reservation = reservations.findById(reservationId)
                .orElseThrow(() -> new BusinessException(ReservationErrorCode.RESERVATION_NOT_FOUND));

        if (reservation.getStatus() == ReservationStatus.CANCELLED) {
            throw new BusinessException(ReservationErrorCode.ALREADY_CANCELLED);
        }
        LocalDateTime now = LocalDateTime.now(clock);
        if (!slot.getStartAt().isAfter(now)) {
            throw new BusinessException(ReservationErrorCode.CANCEL_NOT_ALLOWED);
        }

        // 정원이 차서 닫혔던 시간대만 다시 엽니다. (다른 이유로 닫힌 시간대는 건드리지 않음)
        long confirmedCount = reservations.countBySlotSlotIdAndStatus(slotId, ReservationStatus.CONFIRMED);
        reservation.cancel(now);
        if (!slot.isAvailable() && confirmedCount >= slot.getCapacity()) {
            slot.reopen();
        }

        // 예약 완료 표시 해제는 커밋이 끝난 뒤 queue 쪽 리스너가 처리합니다.
        eventPublisher.publishEvent(new ReservationCancelledEvent(memberId));

        return new ReservationCancelResponse(
                reservation.getReservationId(),
                reservation.getReservationNumber(),
                reservation.getStatus(),
                reservation.getCancelledAt());
    }

    // 예약번호: 이용일(yyyyMMdd) + 시퀀스 6자리 (예: 20261201000152)
    // 날짜 기준(이용일/확정일)이 바뀌면 여기만 고치면 됩니다.
    private String nextReservationNumber(ReservationSlot slot) {
        String date = slot.getStartAt().toLocalDate().format(DateTimeFormatter.BASIC_ISO_DATE);
        long sequence = reservations.nextReservationSequence();
        if (sequence > MAX_RESERVATION_SEQUENCE) {
            // 순번이 6자리를 넘으면 예약번호 형식이 달라지므로 조용히 넘기지 않고 실패시킵니다. (트랜잭션 롤백)
            throw new IllegalStateException("예약번호 순번이 6자리 한도를 넘었습니다. sequence=" + sequence);
        }
        return date + String.format("%06d", sequence);
    }

    // 확인과 저장 사이에 같은 회원의 다른 확정 요청이 끼어들면 DB의 부분 유니크 인덱스가 막아 줍니다.
    private Reservation save(Reservation reservation) {
        try {
            return reservations.saveAndFlush(reservation);
        } catch (DataIntegrityViolationException exception) {
            if (isConfirmedMemberViolation(exception)) {
                throw new BusinessException(QueueErrorCode.ALREADY_RESERVED);
            }
            throw exception;
        }
    }

    private boolean isConfirmedMemberViolation(DataIntegrityViolationException exception) {
        for (Throwable cause = exception.getCause(); cause != null; cause = cause.getCause()) {
            if (cause instanceof ConstraintViolationException constraint) {
                String name = constraint.getConstraintName();
                return UNIQUE_VIOLATION_SQL_STATE.equals(constraint.getSQLState())
                        && name != null
                        && name.toLowerCase(Locale.ROOT).contains(CONFIRMED_MEMBER_INDEX);
            }
        }
        return false;
    }

    private ReservationResponse toResponse(Reservation reservation) {
        return new ReservationResponse(
                reservation.getReservationId(),
                reservation.getReservationNumber(),
                reservation.getStatus(),
                reservation.getSlot().getStartAt(),
                reservation.getSlot().getEndAt(),
                reservation.getCancelledAt());
    }
}