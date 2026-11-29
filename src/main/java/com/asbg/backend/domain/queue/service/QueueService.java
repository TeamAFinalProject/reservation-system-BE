package com.asbg.backend.domain.queue.service;

import com.asbg.backend.domain.queue.domain.QueueErrorCode;
import com.asbg.backend.domain.queue.dto.response.QueueStatusResponse;
import com.asbg.backend.domain.queue.repository.QueueRepository;
import com.asbg.backend.domain.queue.repository.QueueRepository.EnterResult;
import com.asbg.backend.global.config.SessionStoreConfig;
import com.asbg.backend.global.exception.BusinessException;
import com.asbg.backend.global.exception.ErrorCode;
import lombok.RequiredArgsConstructor;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Service;

import java.util.UUID;

@Service
@Profile(SessionStoreConfig.ENABLED_PROFILE)
@RequiredArgsConstructor
public class QueueService {

    private static final int UUID_LENGTH = 36;
    private final QueueRepository queue;

    /**
     * 예약을 위한 대기 화면 진입
     *
     * @param memberId  Principal의 요청 회원 ID
     * @param sessionId 세션 ID
     * @param browserId 브라우저 ID (X-Browser-Id)
     */
    public QueueStatusResponse enter(long memberId, String sessionId, String browserId) {
        EnterResult enterResult = queue.enter(memberId, sessionId, normalizeBrowserId(browserId));
        if (enterResult.alreadyReserved()) {
            throw new BusinessException(QueueErrorCode.ALREADY_RESERVED);
        }
        return QueueStatusResponse.waiting(enterResult.aheadCount());
    }

    /**
     * 신뢰할 수 없는 헤더 검증
     * (X-Browser-Id의 길이 검증 및 소문자 파싱)
     */
    private static String normalizeBrowserId(String browserId) {
        if (browserId == null || browserId.length() != UUID_LENGTH) {
            throw new BusinessException(ErrorCode.INVALID_INPUT_VALUE);
        }
        try {
            return UUID.fromString(browserId).toString();
        } catch (IllegalArgumentException e) {
            throw new BusinessException(ErrorCode.INVALID_INPUT_VALUE);
        }
    }
}
