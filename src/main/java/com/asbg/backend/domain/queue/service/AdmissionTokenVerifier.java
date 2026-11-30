package com.asbg.backend.domain.queue.service;

import com.asbg.backend.domain.queue.domain.QueueErrorCode;
import com.asbg.backend.domain.queue.repository.QueueRepository;
import com.asbg.backend.domain.queue.repository.QueueRepository.AdmissionToken;
import com.asbg.backend.global.config.SessionStoreConfig;
import com.asbg.backend.global.exception.BusinessException;
import lombok.RequiredArgsConstructor;
import org.springframework.context.annotation.Profile;
import org.springframework.stereotype.Component;

import java.time.Clock;
import java.util.regex.Pattern;

/**
 * 입장 토큰 검증기 (슬롯 조회, 예약 API가 호출)
 */
@Component
@Profile(SessionStoreConfig.ENABLED_PROFILE)
@RequiredArgsConstructor
public class AdmissionTokenVerifier {

    private final QueueRepository queue;
    private final Clock clock;

    // 스케줄러가 발급하는 토큰 형식 (UUID.randomUUID().toString())
    private static final Pattern ISSUED_TOKEN =
            Pattern.compile("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}");
    
    /**
     * 토큰이 이 회원에게 발급됐고 아직 유효하면 통과, 아니면 BusinessException
     */
    public void verify(long memberId, String token) {
        if (token == null || !ISSUED_TOKEN.matcher(token).matches()) {
            throw new BusinessException(QueueErrorCode.NOT_ADMITTED);
        }
        AdmissionToken admission = queue.findAdmission(token)
                .orElseThrow(() -> new BusinessException(QueueErrorCode.NOT_ADMITTED));
        if (admission.memberId() != memberId) { // 자신의 토큰을 보냈는지
            throw new BusinessException(QueueErrorCode.NOT_ADMITTED);
        }
        if (!clock.instant().isBefore(admission.expiresAt())) { // 토큰이 만료되지 않았는지
            throw new BusinessException(QueueErrorCode.TOKEN_EXPIRED);
        }
    }
}
