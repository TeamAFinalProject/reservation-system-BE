package com.asbg.backend.domain.reservation.controller;

import com.asbg.backend.domain.member.domain.MemberPrincipal;
import com.asbg.backend.domain.queue.service.AdmissionTokenVerifier;
import com.asbg.backend.domain.reservation.dto.request.ReservationConfirmRequest;
import com.asbg.backend.domain.reservation.dto.response.MyReservationsResponse;
import com.asbg.backend.domain.reservation.dto.response.ReservationCancelResponse;
import com.asbg.backend.domain.reservation.dto.response.ReservationConfirmResponse;
import com.asbg.backend.domain.reservation.service.ReservationService;
import com.asbg.backend.global.presentation.BaseResponse;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.enums.ParameterIn;
import io.swagger.v3.oas.annotations.media.Content;
import io.swagger.v3.oas.annotations.media.ExampleObject;
import io.swagger.v3.oas.annotations.media.Schema;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import jakarta.servlet.http.HttpSession;
import jakarta.validation.Valid;
import org.springframework.context.annotation.Profile;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

@RestController
@RequestMapping("/api/reservations")
@Profile("!smoke & !queue")
public class ReservationController {
    private static final String ERROR_SCHEMA = "#/components/schemas/BaseResponse";
    private static final String ADMISSION_TOKEN_HEADER = "X-Admission-Token";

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
    private final AdmissionTokenVerifier admissionTokenVerifier;

    public ReservationController(ReservationService reservations, AdmissionTokenVerifier admissionTokenVerifier) {
        this.reservations = reservations;
        this.admissionTokenVerifier = admissionTokenVerifier;
    }

    @PostMapping
    @Operation(summary = "예약 확정", description = "로그인, X-CSRF-TOKEN, X-Admission-Token 헤더가 필요합니다. "
            + "확정되면 입장 슬롯이 반납되고 대기열에 다시 들어갈 수 없습니다.")
    @SecurityRequirement(name = "sessionCookie")
    @Parameter(name = "X-CSRF-TOKEN", in = ParameterIn.HEADER, required = true, description = "CSRF 토큰")
    @Parameter(name = ADMISSION_TOKEN_HEADER, in = ParameterIn.HEADER, required = true, description = "대기열 입장 토큰")
    @ApiResponse(responseCode = "201", description = "예약 확정 성공", useReturnTypeSchema = true)
    @ApiResponse(responseCode = "400", ref = "#/components/responses/InvalidInput")
    @ApiResponse(responseCode = "401", ref = "#/components/responses/Unauthorized")
    @ApiResponse(responseCode = "403", description = "QUEUE_403_1 입장 토큰이 없거나 유효하지 않음, "
            + "QUEUE_403_2 입장 토큰 만료, COMMON_403 CSRF 토큰 오류")
    @ApiResponse(responseCode = "404", description = "RESERVATION_404_1 존재하지 않는 예약 시간대")
    @ApiResponse(responseCode = "409", description = "QUEUE_409_2 이미 예약이 존재함, "
            + "RESERVATION_409_1 해당 시간대의 예약이 마감됨")
    @ApiResponse(responseCode = "503", description = "COMMON_503 저장소 이용 불가")
    public ResponseEntity<BaseResponse<ReservationConfirmResponse>> confirm(
            @AuthenticationPrincipal MemberPrincipal principal,
            @RequestHeader(name = ADMISSION_TOKEN_HEADER, required = false) String admissionToken,
            @Valid @RequestBody ReservationConfirmRequest request,
            HttpSession session) {
        admissionTokenVerifier.verify(principal.memberId(), admissionToken);
        ReservationConfirmResponse response =
                reservations.confirm(principal.memberId(), request.slotId(), session.getId());
        return ResponseEntity.status(HttpStatus.CREATED)
                .body(BaseResponse.success(response));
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

    @DeleteMapping("/{reservationId}")
    @Operation(summary = "예약 취소", description = "로그인과 X-CSRF-TOKEN 헤더가 필요합니다. "
            + "본인의 예약만 이용 시작 전까지 취소할 수 있으며, 취소하면 같은 회원이 다시 예약할 수 있습니다.")
    @SecurityRequirement(name = "sessionCookie")
    @Parameter(name = "X-CSRF-TOKEN", in = ParameterIn.HEADER, required = true, description = "CSRF 토큰")
    @ApiResponse(responseCode = "200", description = "예약 취소 성공", useReturnTypeSchema = true)
    @ApiResponse(responseCode = "400", ref = "#/components/responses/InvalidInput")
    @ApiResponse(responseCode = "401", ref = "#/components/responses/Unauthorized")
    @ApiResponse(responseCode = "403", description = "RESERVATION_403_1 본인의 예약이 아님, COMMON_403 CSRF 토큰 오류")
    @ApiResponse(responseCode = "404", description = "RESERVATION_404_2 존재하지 않는 예약")
    @ApiResponse(responseCode = "409", description = "RESERVATION_409_2 이미 취소된 예약, "
            + "RESERVATION_409_3 이용이 시작되어 취소할 수 없음")
    @ApiResponse(responseCode = "500", description = "COMMON_500 서버 내부 오류")
    public BaseResponse<ReservationCancelResponse> cancel(
            @AuthenticationPrincipal MemberPrincipal principal,
            @Parameter(description = "취소할 예약 식별 ID", example = "152") @PathVariable Long reservationId) {
        return BaseResponse.success(reservations.cancel(principal.memberId(), reservationId));
    }
}