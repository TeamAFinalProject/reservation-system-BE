package com.asbg.backend.domain.slot.controller;

import com.asbg.backend.domain.member.domain.MemberPrincipal;
import com.asbg.backend.domain.queue.service.AdmissionTokenVerifier;
import com.asbg.backend.domain.slot.dto.response.AvailableDatesResponse;
import com.asbg.backend.domain.slot.dto.response.SlotsResponse;
import com.asbg.backend.domain.slot.service.ReservationSlotService;
import com.asbg.backend.global.presentation.BaseResponse;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.enums.ParameterIn;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import lombok.RequiredArgsConstructor;
import org.springframework.context.annotation.Profile;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.ResponseEntity;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.*;

import java.time.LocalDate;

@RestController
@RequestMapping("/api/slots")
@Profile("!smoke & !queue")
@RequiredArgsConstructor
public class ReservationSlotController {
    private static final String ADMISSION_TOKEN_HEADER = "X-Admission-Token";

    private final ReservationSlotService slots;
    private final AdmissionTokenVerifier admissionTokenVerifier;

    @GetMapping("/dates")
    @Operation(summary = "예약 가능 날짜 조회", description = "로그인과 X-Admission-Token 헤더가 필요합니다.")
    @SecurityRequirement(name = "sessionCookie")
    @Parameter(name = ADMISSION_TOKEN_HEADER, in = ParameterIn.HEADER, required = true, description = "대기열 입장 토큰")
    @ApiResponse(responseCode = "200", description = "예약 가능 날짜 조회 성공", useReturnTypeSchema = true)
    @ApiResponse(responseCode = "401", description = "COMMON_401 인증되지 않은 사용자")
    @ApiResponse(responseCode = "403", description = "QUEUE_403_1 입장 토큰이 없거나 유효하지 않음, QUEUE_403_2 입장 토큰 만료")
    public ResponseEntity<BaseResponse<AvailableDatesResponse>> getAvailableDates(
            @AuthenticationPrincipal MemberPrincipal principal,
            @RequestHeader(name = ADMISSION_TOKEN_HEADER, required = false) String admissionToken
    ) {
        admissionTokenVerifier.verify(principal.memberId(), admissionToken);
        return ResponseEntity.ok(BaseResponse.success(slots.getAvailableDates()));
    }

    // API 명세의 주소는 끝에 "/"가 붙은 /api/slots/ 입니다. 끝의 "/" 없이 요청해도 같은 API로 처리합니다.
    @GetMapping({"/", ""})
    @Operation(summary = "날짜별 예약 시간대 조회", description = "로그인과 X-Admission-Token 헤더가 필요합니다.")
    @SecurityRequirement(name = "sessionCookie")
    @Parameter(name = ADMISSION_TOKEN_HEADER, in = ParameterIn.HEADER, required = true, description = "대기열 입장 토큰")
    @ApiResponse(responseCode = "200", description = "예약 시간대 조회 성공", useReturnTypeSchema = true)
    @ApiResponse(responseCode = "400", description = "COMMON_400 날짜 형식 오류 또는 date 누락")
    @ApiResponse(responseCode = "401", description = "COMMON_401 인증되지 않은 사용자")
    @ApiResponse(responseCode = "403", description = "QUEUE_403_1 입장 토큰이 없거나 유효하지 않음, QUEUE_403_2 입장 토큰 만료")
    public ResponseEntity<BaseResponse<SlotsResponse>> getSlotsByDate(
            @AuthenticationPrincipal MemberPrincipal principal,
            @RequestHeader(name = ADMISSION_TOKEN_HEADER, required = false) String admissionToken,
            @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate date
    ) {
        admissionTokenVerifier.verify(principal.memberId(), admissionToken);
        return ResponseEntity.ok(BaseResponse.success(slots.getSlotsByDate(date)));
    }
}
