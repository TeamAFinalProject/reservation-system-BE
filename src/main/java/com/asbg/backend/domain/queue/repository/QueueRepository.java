package com.asbg.backend.domain.queue.repository;

import com.asbg.backend.global.config.SessionStoreConfig;
import lombok.RequiredArgsConstructor;
import org.springframework.context.annotation.Profile;
import org.springframework.core.io.ClassPathResource;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.RedisScript;
import org.springframework.stereotype.Repository;

import java.util.List;

@Repository
@Profile(SessionStoreConfig.ENABLED_PROFILE)
@RequiredArgsConstructor
public class QueueRepository {

    private static final long REJECTED_RESERVED = -1L;

    // 대기열 진입 Valkey 스크립트
    @SuppressWarnings("rawtypes")
    private static final RedisScript<List> ENTER =
            RedisScript.of(new ClassPathResource("redis/queue/enter.lua"), List.class);

    private final StringRedisTemplate redis;

    public EnterResult enter(long memberId, String sessionId, String browserId) {
        List<?> result = redis.execute(
                ENTER,
                List.of(QueueRedisKeys.SEQ,
                        QueueRedisKeys.LINE,
                        QueueRedisKeys.HEARTBEAT,
                        QueueRedisKeys.waiting(memberId),
                        QueueRedisKeys.reserved(memberId),
                        QueueRedisKeys.admissionByMember(memberId),
                        QueueRedisKeys.ADMITTED),
                Long.toString(memberId), sessionId, browserId, QueueRedisKeys.admission(""));
        if ((Long) result.get(0) == REJECTED_RESERVED) {
            return EnterResult.REJECTED;
        }
        return EnterResult.registered((Long) result.get(1));
    }

    // 대기 상태
    public record EnterResult(boolean alreadyReserved, long aheadCount) {
        static final EnterResult REJECTED = new EnterResult(true, 0);

        static EnterResult registered(long aheadCount) {
            return new EnterResult(false, aheadCount);
        }
    }
}
