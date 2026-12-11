package com.asbg.backend.domain.queue.controller;

import com.asbg.backend.domain.member.domain.MemberPrincipal;
import com.asbg.backend.domain.queue.dto.response.QueueStatusResponse;
import com.asbg.backend.domain.queue.service.QueueService;
import com.asbg.backend.global.config.SessionStoreConfig;
import com.asbg.backend.global.presentation.BaseResponse;
import io.swagger.v3.oas.annotations.Operation;
import io.swagger.v3.oas.annotations.Parameter;
import io.swagger.v3.oas.annotations.enums.ParameterIn;
import io.swagger.v3.oas.annotations.responses.ApiResponse;
import io.swagger.v3.oas.annotations.security.SecurityRequirement;
import jakarta.servlet.http.HttpSession;
import jakarta.validation.constraints.Pattern;
import lombok.RequiredArgsConstructor;
import org.springframework.context.annotation.Profile;
import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.DeleteMapping;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/queue")
@Profile(SessionStoreConfig.ENABLED_PROFILE + " & !booking")
@RequiredArgsConstructor
public class QueueController {

    private static final String BROWSER_ID_HEADER = "X-Browser-Id";
    private static final String UUID_PATTERN =
            "[0-9a-fA-F]{8}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{4}-[0-9a-fA-F]{12}";

    private final QueueService queue;

    @PostMapping
    @Operation(summary = "대기열 진입", description = "다시 호출하면 기존 순번과 입장 토큰을 잃고 맨 뒤로 이동합니다. 자동 재시도하지 마세요.")
    @SecurityRequirement(name = "sessionCookie")
    @Parameter(name = "X-CSRF-TOKEN", in = ParameterIn.HEADER, required = true, description = "CSRF 토큰")
    @Parameter(name = BROWSER_ID_HEADER, in = ParameterIn.HEADER, required = true, description = "탭별 UUID (sessionStorage)")
    @ApiResponse(responseCode = "200", description = "대기열 등록 성공", useReturnTypeSchema = true)
    @ApiResponse(responseCode = "400", description = "COMMON_400 X-Browser-Id 누락 또는 형식 오류")
    @ApiResponse(responseCode = "401", description = "COMMON_401 미인증, MEMBER_401_3 다른 곳에서 로그인됨")
    @ApiResponse(responseCode = "403", ref = "#/components/responses/Forbidden")
    @ApiResponse(responseCode = "409", description = "QUEUE_409_2 이미 예약 완료")
    @ApiResponse(responseCode = "503", ref = "#/components/responses/ServiceUnavailable")
    public BaseResponse<QueueStatusResponse> enter(
            @AuthenticationPrincipal MemberPrincipal principal,
            @RequestHeader(BROWSER_ID_HEADER) @Pattern(regexp = UUID_PATTERN) String browserId,
            HttpSession session
    ) {
        return BaseResponse.success(queue.enter(principal.memberId(), session.getId(), browserId));
    }

    @GetMapping
    @Operation(summary = "대기열 상태 조회", description = "대기 중이면 내 앞 인원 반환, 입장 가능하면 토큰과 만료 시각을 반환합니다.")
    @SecurityRequirement(name = "sessionCookie")
    @Parameter(name = BROWSER_ID_HEADER, in = ParameterIn.HEADER, required = true, description = "탭별 UUID (sessionStorage)")
    @ApiResponse(responseCode = "200", description = "대기열 상태 조회 성공", useReturnTypeSchema = true)
    @ApiResponse(responseCode = "400", description = "COMMON_400 X-Browser-Id 누락 또는 형식 오류")
    @ApiResponse(responseCode = "401", description = "COMMON_401 미인증, MEMBER_401_3 다른 곳에서 로그인됨")
    @ApiResponse(responseCode = "403", description = "QUEUE_403_2 입장 토큰 만료")
    @ApiResponse(responseCode = "404", description = "QUEUE_404_1 대기 기록 없음")
    @ApiResponse(responseCode = "409", description = "QUEUE_409_3 대기 기록의 세션 또는 탭 불일치")
    @ApiResponse(responseCode = "503", ref = "#/components/responses/ServiceUnavailable")
    public BaseResponse<QueueStatusResponse> status(
            @AuthenticationPrincipal MemberPrincipal principal,
            @RequestHeader(BROWSER_ID_HEADER) @Pattern(regexp = UUID_PATTERN) String browserId,
            HttpSession session
    ) {
        return BaseResponse.success(queue.status(principal.memberId(), session.getId(), browserId));
    }

    @DeleteMapping
    @Operation(summary = "대기열 취소", description = "현재 탭의 대기열 기록을 취소하고, 이미 입장한 경우 입장 자리를 반환합니다.")
    @SecurityRequirement(name = "sessionCookie")
    @Parameter(name = "X-CSRF-TOKEN", in = ParameterIn.HEADER, required = true, description = "CSRF 토큰")
    @Parameter(name = BROWSER_ID_HEADER, in = ParameterIn.HEADER, required = true, description = "탭별 UUID (sessionStorage)")
    @ApiResponse(responseCode = "200", description = "대기열 취소 성공", useReturnTypeSchema = true)
    @ApiResponse(responseCode = "400", description = "COMMON_400 X-Browser-Id 누락 또는 형식 오류")
    @ApiResponse(responseCode = "401", description = "COMMON_401 미인증, MEMBER_401_3 다른 곳에서 로그인됨")
    @ApiResponse(responseCode = "403", ref = "#/components/responses/Forbidden")
    @ApiResponse(responseCode = "404", description = "QUEUE_404_1 대기 기록 없음")
    @ApiResponse(responseCode = "409", description = "QUEUE_409_3 대기 기록의 세션 또는 탭 불일치")
    @ApiResponse(responseCode = "503", ref = "#/components/responses/ServiceUnavailable")
    public BaseResponse<Void> cancel(
            @AuthenticationPrincipal MemberPrincipal principal,
            @RequestHeader(BROWSER_ID_HEADER) @Pattern(regexp = UUID_PATTERN) String browserId,
            HttpSession session
    ) {
        queue.cancel(principal.memberId(), session.getId(), browserId);
        return BaseResponse.success(null);
    }
}
