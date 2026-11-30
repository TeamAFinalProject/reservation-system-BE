package com.asbg.backend.domain.reservation.service;

import com.asbg.backend.domain.reservation.domain.Reservation;
import com.asbg.backend.domain.reservation.dto.response.MyReservationsResponse;
import com.asbg.backend.domain.reservation.dto.response.MyReservationsResponse.ReservationResponse;
import com.asbg.backend.domain.reservation.repository.ReservationRepository;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

@Service
@Profile("!smoke")
public class ReservationService {
    private final ReservationRepository reservations;

    public ReservationService(ReservationRepository reservations) {
        this.reservations = reservations;
    }

    @Transactional(readOnly = true)
    public MyReservationsResponse getMyReservations(long memberId) {
        return new MyReservationsResponse(reservations.findAllByMemberMemberIdOrderByReservationIdDesc(memberId)
                .stream()
                .map(this::toResponse)
                .toList());
    }

    private ReservationResponse toResponse(Reservation reservation) {
        return new ReservationResponse(
                reservation.getReservationId(),
                reservation.getReservationNumber(),
                reservation.getStatus().name(),
                reservation.getSlot().getStartAt(),
                reservation.getSlot().getEndAt(),
                reservation.getCancelledAt());
    }
}
