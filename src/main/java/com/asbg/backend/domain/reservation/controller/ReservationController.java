package com.asbg.backend.domain.reservation.controller;

import com.asbg.backend.domain.member.domain.MemberPrincipal;
import com.asbg.backend.domain.reservation.dto.response.MyReservationsResponse;
import com.asbg.backend.domain.reservation.service.ReservationService;
import com.asbg.backend.global.presentation.BaseResponse;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.ExampleObject;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import org.springframework.context.annotation.Profile;
import org.springframework.http.MediaType;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/reservations")
@Profile("!smoke")
public class ReservationController {
    private static final String ERROR_SCHEMA = "#/components/schemas/BaseResponse";

    // Swagger 문서 예시입니다. 실제 응답과 같은지는 ReservationControllerTest에서 확인합니다.
    private static final String SUCCESS_EXAMPLE = """
            {"success": true, "code": "COMMON_SUCCESS", "message": "요청에 성공했습니다.", "data": {"reservations": [
              {"reservationId": 152, "reservationNumber": "20261201000152", "status": "CONFIRMED",
               "startAt": "2026-12-01T10:00:00", "endAt": "2026-12-01T11:00:00", "cancelledAt": null},
              {"reservationId": 125, "reservationNumber": "20261120000125", "status": "CANCELLED",
               "startAt": "2026-12-02T13:00:00", "endAt": "2026-12-02T14:00:00", "cancelledAt": "2026-11-21T15:30:00"}
            ]}}""";
    private static final String INTERNAL_ERROR_EXAMPLE = """
            {"success": false, "code": "COMMON_500", "message": "서버 내부 오류가 발생했습니다.", "data": null}""";
    private static final String UNAVAILABLE_EXAMPLE = """
            {"success": false, "code": "COMMON_503", "message": "서비스를 일시적으로 이용할 수 없습니다.", "data": null}""";

    private final ReservationService reservations;

    public ReservationController(ReservationService reservations) {
        this.reservations = reservations;
    }

    @GetMapping("/me")
    @Operation(summary = "내 예약 조회", description = "확정·취소 예약을 모두 최근에 만든 순서로 반환합니다. "
            + "다른 곳에서 로그인해 교체된 세션은 401 MEMBER_401_3을 반환합니다.")
    @SecurityRequirement(name = "sessionCookie")
    @ApiResponse(responseCode = "200", description = "내 예약 조회 성공 (예약이 없으면 빈 배열)",
            useReturnTypeSchema = true,
            content = @Content(examples = @ExampleObject(name = "확정·취소 예약", value = SUCCESS_EXAMPLE)))
    @ApiResponse(responseCode = "401", ref = "#/components/responses/Unauthorized")
    @ApiResponse(responseCode = "500", description = "COMMON_500 서버 내부 오류",
            content = @Content(mediaType = MediaType.APPLICATION_JSON_VALUE,
                    schema = @Schema(ref = ERROR_SCHEMA),
                    examples = @ExampleObject(name = "COMMON_500", value = INTERNAL_ERROR_EXAMPLE)))
    @ApiResponse(responseCode = "503", description = "COMMON_503 인증 저장소 이용 불가",
            content = @Content(mediaType = MediaType.APPLICATION_JSON_VALUE,
                    schema = @Schema(ref = ERROR_SCHEMA),
                    examples = @ExampleObject(name = "COMMON_503", value = UNAVAILABLE_EXAMPLE)))
    public BaseResponse<MyReservationsResponse> getMyReservations(
            @AuthenticationPrincipal MemberPrincipal principal) {
        return BaseResponse.success(reservations.getMyReservations(principal.memberId()));
    }
}
