package com.asbg.backend.domain.reservation.controller;

import com.asbg.backend.domain.member.domain.MemberPrincipal;
import com.asbg.backend.domain.reservation.dto.response.MyReservationsResponse;
import com.asbg.backend.domain.reservation.service.ReservationService;
import com.asbg.backend.global.presentation.BaseResponse;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import org.springframework.context.annotation.Profile;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/reservations")
@Profile("!smoke")
public class ReservationController {
    private final ReservationService reservations;

    public ReservationController(ReservationService reservations) {
        this.reservations = reservations;
    }

    @GetMapping("/me")
    @Operation(summary = "내 예약 조회", description = "확정·취소 예약을 모두 최근에 만든 순서로 반환합니다.")
    @SecurityRequirement(name = "sessionCookie")
    @ApiResponse(responseCode = "200", description = "내 예약 조회 성공 (예약이 없으면 빈 배열)",
            useReturnTypeSchema = true)
    @ApiResponse(responseCode = "401", description = "COMMON_401 미인증, MEMBER_401_3 다른 곳에서 로그인됨")
    @ApiResponse(responseCode = "500", description = "COMMON_500 서버 내부 오류")
    @ApiResponse(responseCode = "503", description = "COMMON_503 인증 저장소 이용 불가")
    public BaseResponse<MyReservationsResponse> getMyReservations(
            @AuthenticationPrincipal MemberPrincipal principal) {
        return BaseResponse.success(reservations.getMyReservations(principal.memberId()));
    }
}
