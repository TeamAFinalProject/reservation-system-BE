package com.asbg.backend.domain.queue.service;

import com.asbg.backend.domain.member.event.SessionLogoutEvent;
import com.asbg.backend.domain.member.event.SessionReplacementEvent;
import com.asbg.backend.domain.queue.repository.QueueRepository;
import com.asbg.backend.global.config.SessionStoreConfig;
import lombok.RequiredArgsConstructor;
import org.springframework.context.annotation.Profile;
import org.springframework.context.event.EventListener;
import org.springframework.stereotype.Component;

/**
 * 회원 세션 변화에 맞춰 대기열 기록 정리
 */
@Component
@Profile(SessionStoreConfig.ENABLED_PROFILE)
@RequiredArgsConstructor
public class QueueSessionEventListener {

    private final QueueRepository queue;

    /**
     * 교체된 세션의 순번과 입장 토큰 회수
     * (새 세션은 진입 API로 맨 뒤에 다시 등록)
     */
    @EventListener
    public void onSessionReplaced(SessionReplacementEvent event) {
        queue.leave(event.memberId(), event.replacedSessionId());
    }

    // 종료된 세션의 기록만 정리해 늦게 도착한 이벤트로부터 새 세션의 대기 기록을 보호
    @EventListener
    public void onSessionLoggedOut(SessionLogoutEvent event) {
        queue.leave(event.memberId(), event.sessionId());
    }
}
