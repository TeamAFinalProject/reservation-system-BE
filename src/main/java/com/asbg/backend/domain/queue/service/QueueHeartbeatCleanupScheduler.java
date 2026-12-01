package com.asbg.backend.domain.queue.service;

import com.asbg.backend.domain.queue.repository.QueueRepository;
import com.asbg.backend.global.config.SessionStoreConfig;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Profile;
import org.springframework.dao.DataAccessException;
import org.springframework.scheduling.annotation.Scheduled;
import org.springframework.stereotype.Component;

import java.time.Duration;

@Component
@Profile(SessionStoreConfig.ENABLED_PROFILE)
@Slf4j
public class QueueHeartbeatCleanupScheduler {

    private final QueueRepository queue;
    private final Duration timeout;
    private final int batchSize;

    public QueueHeartbeatCleanupScheduler(
            QueueRepository queue,
            @Value("${app.queue.heartbeat-timeout}") Duration timeout,
            @Value("${app.queue.heartbeat-cleanup-batch-size}") int batchSize
    ) {
        if (timeout.toMillis() < 1) {
            throw new IllegalArgumentException("하트비트 만료 시간은 1ms 이상이어야 합니다.");
        }
        if (batchSize < 1) {
            throw new IllegalArgumentException("하트비트 정리 인원은 1명 이상이어야 합니다.");
        }
        this.queue = queue;
        this.timeout = timeout;
        this.batchSize = batchSize;
    }

    /**
     * 하트비트가 만료된 대기자를 정리한다.
     * 만료 판정과 삭제는 Lua에서 Valkey 시각을 기준으로 처리한다.
     */
    @Scheduled(fixedDelayString = "${app.queue.heartbeat-cleanup-interval}")
    public void cleanupExpiredWaitingMembers() {
        try {
            long removed = queue.expireWaiting(timeout, batchSize);
            if (removed > 0) {
                log.info("하트비트 만료 대기자 정리: {}명", removed);
            }
        } catch (DataAccessException e) {
            log.warn("하트비트 만료 대기자 정리 실패 ({})", e.getClass().getSimpleName());
        }
    }
}