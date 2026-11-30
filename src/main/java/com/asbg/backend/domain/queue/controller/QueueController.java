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
import org.springframework.web.bind.annotation.PostMapping;
import org.springframework.web.bind.annotation.RequestHeader;
import org.springframework.web.bind.annotation.RequestMapping;
import org.springframework.web.bind.annotation.RestController;

@RestController
@RequestMapping("/api/queue")
@Profile(SessionStoreConfig.ENABLED_PROFILE)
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
    @ApiResponse(responseCode = "503", description = "COMMON_503 저장소 이용 불가")
    public BaseResponse<QueueStatusResponse> enter(
            @AuthenticationPrincipal MemberPrincipal principal,
            @RequestHeader(BROWSER_ID_HEADER) @Pattern(regexp = UUID_PATTERN) String browserId,
            HttpSession session
    ) {
        return BaseResponse.success(queue.enter(principal.memberId(), session.getId(), browserId));
    }
}
