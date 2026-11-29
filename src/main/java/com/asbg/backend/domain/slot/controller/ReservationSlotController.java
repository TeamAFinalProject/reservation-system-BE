package com.asbg.backend.domain.slot.controller;

import com.asbg.backend.domain.slot.domain.SlotErrorCode;
import com.asbg.backend.domain.slot.dto.response.AvailableDatesResponse;
import com.asbg.backend.domain.slot.dto.response.SlotsResponse;
import com.asbg.backend.domain.slot.service.ReservationSlotService;
import com.asbg.backend.global.exception.BusinessException;
import com.asbg.backend.global.presentation.BaseResponse;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import org.springframework.context.annotation.Profile;
import org.springframework.format.annotation.DateTimeFormat;
import org.springframework.http.ResponseEntity;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RequestParam;
import org.springframework.web.bind.annotation.RestController;

import java.time.LocalDate;

@RestController
@RequestMapping("/api/slots")
@Profile("!smoke")
public class ReservationSlotController {
    private static final String ADMISSION_TOKEN_HEADER = "X-Admission-Token";

    private final ReservationSlotService slots;

    public ReservationSlotController(ReservationSlotService slots) {
        this.slots = slots;
    }

    @GetMapping("/dates")
    @Operation(summary = "예약 가능 날짜 조회", description = "로그인과 X-Admission-Token 헤더가 필요합니다.")
    @ApiResponse(responseCode = "200", description = "예약 가능 날짜 조회 성공", useReturnTypeSchema = true)
    @ApiResponse(responseCode = "401", description = "COMMON_401 인증되지 않은 사용자")
    @ApiResponse(responseCode = "403", description = "SLOT_403_1 입장 토큰이 없거나 유효하지 않음")
    @ApiResponse(responseCode = "410", description = "SLOT_410_1 입장 토큰 만료 (대기열 연동 후 적용)")
    public ResponseEntity<BaseResponse<AvailableDatesResponse>> getAvailableDates(
            @RequestHeader(name = ADMISSION_TOKEN_HEADER, required = false) String admissionToken) {
        requireAdmissionToken(admissionToken);
        return ResponseEntity.ok(BaseResponse.success(slots.getAvailableDates()));
    }

    // API 명세의 주소는 끝에 "/"가 붙은 /api/slots/ 입니다. 끝의 "/" 없이 요청해도 같은 API로 처리합니다.
    @GetMapping({"/", ""})
    @Operation(summary = "날짜별 예약 시간대 조회", description = "로그인과 X-Admission-Token 헤더가 필요합니다.")
    @ApiResponse(responseCode = "200", description = "예약 시간대 조회 성공", useReturnTypeSchema = true)
    @ApiResponse(responseCode = "400", description = "COMMON_400 날짜 형식 오류 또는 date 누락")
    @ApiResponse(responseCode = "401", description = "COMMON_401 인증되지 않은 사용자")
    @ApiResponse(responseCode = "403", description = "SLOT_403_1 입장 토큰이 없거나 유효하지 않음")
    @ApiResponse(responseCode = "410", description = "SLOT_410_1 입장 토큰 만료 (대기열 연동 후 적용)")
    public ResponseEntity<BaseResponse<SlotsResponse>> getSlotsByDate(
            @RequestHeader(name = ADMISSION_TOKEN_HEADER, required = false) String admissionToken,
            @RequestParam @DateTimeFormat(iso = DateTimeFormat.ISO.DATE) LocalDate date) {
        requireAdmissionToken(admissionToken);
        return ResponseEntity.ok(BaseResponse.success(slots.getSlotsByDate(date)));
    }

    // 임시 검증: 입장 토큰 헤더가 있는지만 확인합니다.
    // 토큰 유효성(403)과 만료(410) 검증은 대기열 입장 토큰 구현 후 연동합니다.
    private void requireAdmissionToken(String admissionToken) {
        if (admissionToken == null || admissionToken.isBlank()) {
            throw new BusinessException(SlotErrorCode.ADMISSION_TOKEN_INVALID);
        }
    }
}
