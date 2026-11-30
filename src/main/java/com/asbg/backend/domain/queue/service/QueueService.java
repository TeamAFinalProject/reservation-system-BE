package com.asbg.backend.domain.queue.service;

import com.asbg.backend.domain.member.domain.MemberErrorCode;
import com.asbg.backend.domain.queue.domain.QueueErrorCode;
import com.asbg.backend.domain.queue.dto.response.QueueStatusResponse;
import com.asbg.backend.domain.queue.repository.QueueRepository;
import com.asbg.backend.domain.queue.repository.QueueRepository.EnterResult;
import com.asbg.backend.global.config.SessionStoreConfig;
import com.asbg.backend.global.exception.BusinessException;
import com.asbg.backend.global.exception.ErrorCode;
import com.asbg.backend.global.security.ActiveMemberSessions;
import com.asbg.backend.global.security.ActiveMemberSessions.SessionStatus;
import lombok.RequiredArgsConstructor;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Service;

import java.util.Locale;

@Service
@Profile(SessionStoreConfig.ENABLED_PROFILE)
@RequiredArgsConstructor
public class QueueService {

    private final QueueRepository queue;
    private final ActiveMemberSessions activeSessions;

    /**
     * 예약을 위한 대기 화면 진입
     *
     * @param memberId  Principal의 요청 회원 ID
     * @param sessionId 세션 ID
     * @param browserId 브라우저 ID (X-Browser-Id)
     */
    public QueueStatusResponse enter(long memberId, String sessionId, String browserId) {
        String normalizedBrowserId = normalizeBrowserId(browserId);
        EnterResult enterResult = queue.enter(memberId, sessionId, normalizedBrowserId, null);
        if (enterResult.otherSessionId() != null) {
            requireStillActive(memberId, sessionId);
            enterResult = queue.enter(memberId, sessionId, normalizedBrowserId, enterResult.otherSessionId());
            if (enterResult.otherSessionId() != null) {
                throw new BusinessException(MemberErrorCode.DUPLICATE_SESSION);
            }
        }
        if (enterResult.alreadyReserved()) {
            throw new BusinessException(QueueErrorCode.ALREADY_RESERVED);
        }
        requireStillActive(memberId, sessionId);
        return QueueStatusResponse.waiting(enterResult.aheadCount());
    }

    /**
     * 같은 탭을 같은 값으로 비교할 수 있도록 소문자로 통일
     */
    private static String normalizeBrowserId(String browserId) {
        return browserId.toLowerCase(Locale.ROOT);
    }

    /**
     * 진입 도중 세션이 교체되거나 로그아웃되었다면 방금 쓴 기록을 되돌림
     * (세션 키와 대기열 키는 Cluster 슬롯이 달라 한 스크립트에서 함께 확인할 수 없음)
     */
    private void requireStillActive(long memberId, String sessionId) {
        SessionStatus status = activeSessions.status(memberId, sessionId);
        if (status == SessionStatus.ACTIVE) {
            return;
        }
        queue.leave(memberId, sessionId);
        throw new BusinessException(status == SessionStatus.REPLACED
                ? MemberErrorCode.DUPLICATE_SESSION
                : ErrorCode.UNAUTHORIZED);
    }
}
