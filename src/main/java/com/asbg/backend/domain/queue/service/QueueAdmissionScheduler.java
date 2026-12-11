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
import java.util.ArrayList;
import java.util.List;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicLong;

@Component
@Profile(SessionStoreConfig.ENABLED_PROFILE)
@Slf4j
public class QueueAdmissionScheduler {

    private final QueueRepository queue;
    private final int capacity;
    private final Duration ttl;
    private final Duration grace;

    // 요약 로그용 집계 (1분마다 기록 후 0으로 초기화)
    private final AtomicLong runCount = new AtomicLong();
    private final AtomicLong admittedCount = new AtomicLong();
    private final AtomicLong expiredCount = new AtomicLong();
    private final AtomicLong failureCount = new AtomicLong();

    public QueueAdmissionScheduler(QueueRepository queue,
                                   @Value("${app.queue.admission-capacity}") int capacity,
                                   @Value("${app.queue.admission-ttl}") Duration ttl,
                                   @Value("${app.queue.admission-grace}") Duration grace) {
        if (capacity < 1) {
            throw new IllegalArgumentException("입장 정원은 1 이상이어야 합니다.");
        }
        if (ttl.toMillis() < 1) {
            throw new IllegalArgumentException("입장 유효 시간은 1ms 이상이어야 합니다.");
        }
        if (grace.isNegative()) {
            throw new IllegalArgumentException("입장 grace는 0 이상이어야 합니다.");
        }
        this.queue = queue;
        this.capacity = capacity;
        this.ttl = ttl;
        this.grace = grace;
    }

    /**
     * 만료된 입장자를 정리하고 빈 자리만큼 대기열 앞에서 입장시킨다.
     * 여러 인스턴스가 동시에 실행해도 admit.lua가 원자적으로 정원을 지킨다.
     */
    @Scheduled(fixedDelayString = "${app.queue.admit-interval}")
    public void admitWaitingMembers() {
        runCount.incrementAndGet();
        try {
            QueueRepository.AdmitResult result = queue.admit(capacity, ttl, grace, newTokens());
            admittedCount.addAndGet(result.admitted());
            expiredCount.addAndGet(result.expired());
            if (result.admitted() > 0 || result.expired() > 0) {
                log.info("입장 처리: 입장 {}명, 만료 정리 {}명", result.admitted(), result.expired());
            }
        } catch (DataAccessException e) {
            failureCount.incrementAndGet();
            log.warn("입장 처리 실패 ({})", e.getClass().getSimpleName());
        }
    }

    /**
     * 대기자가 없어도 1분마다 요약 로그를 남긴다.
     * 이 로그가 끊기면 스케줄러가 멈춘 것으로 판단할 수 있다 (CloudWatch Logs Insights에서 확인).
     */
    @Scheduled(initialDelay = 1, fixedRate = 1, timeUnit = TimeUnit.MINUTES)
    public void logSummary() {
        log.info("입장 처리 요약: 최근 1분 실행 {}회, 입장 {}명, 만료 정리 {}명, 실패 {}회",
                runCount.getAndSet(0), admittedCount.getAndSet(0),
                expiredCount.getAndSet(0), failureCount.getAndSet(0));
    }

    private List<String> newTokens() {
        var tokens = new ArrayList<String>(capacity);
        for (int i = 0; i < capacity; i++) {
            tokens.add(UUID.randomUUID().toString());
        }
        return tokens;
    }
}
