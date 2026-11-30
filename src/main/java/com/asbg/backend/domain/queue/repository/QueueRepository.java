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
    private static final long REJECTED_OTHER_SESSION = -2L;

    // 대기열 진입 Valkey 스크립트
    @SuppressWarnings("rawtypes")
    private static final RedisScript<List> ENTER =
            RedisScript.of(new ClassPathResource("redis/queue/enter.lua"), List.class);

    // 대기열 이탈 Valkey 스크립트
    private static final RedisScript<Long> LEAVE =
            RedisScript.of(new ClassPathResource("redis/queue/leave.lua"), Long.class);

    private final StringRedisTemplate redis;

    public EnterResult enter(long memberId, String sessionId, String browserId, String replaceableSessionId) {
        List<?> result = redis.execute(
                ENTER,
                List.of(QueueRedisKeys.SEQ,
                        QueueRedisKeys.LINE,
                        QueueRedisKeys.HEARTBEAT,
                        QueueRedisKeys.waiting(memberId),
                        QueueRedisKeys.reserved(memberId),
                        QueueRedisKeys.admissionByMember(memberId),
                        QueueRedisKeys.ADMITTED),
                Long.toString(memberId), sessionId, browserId, QueueRedisKeys.admission(""),
                replaceableSessionId == null ? "" : replaceableSessionId);
        if ((Long) result.get(0) == REJECTED_RESERVED) {
            return EnterResult.REJECTED;
        }
        if ((Long) result.get(0) == REJECTED_OTHER_SESSION) {
            return EnterResult.ownedBy((String) result.get(2));
        }
        return EnterResult.registered((Long) result.get(1));
    }

    public boolean leave(long memberId, String sessionId) {
        Long removed = redis.execute(
                LEAVE,
                List.of(QueueRedisKeys.waiting(memberId),
                        QueueRedisKeys.LINE,
                        QueueRedisKeys.HEARTBEAT,
                        QueueRedisKeys.ADMITTED,
                        QueueRedisKeys.admissionByMember(memberId)),
                Long.toString(memberId), sessionId, QueueRedisKeys.ADMISSION_PREFIX);
        return Long.valueOf(1).equals(removed);
    }

    // 대기 상태
    public record EnterResult(boolean alreadyReserved, long aheadCount, String otherSessionId) {
        static final EnterResult REJECTED = new EnterResult(true, 0, null);

        static EnterResult registered(long aheadCount) {
            return new EnterResult(false, aheadCount, null);
        }

        static EnterResult ownedBy(String otherSessionId) {
            return new EnterResult(false, 0, otherSessionId);
        }
    }
}
