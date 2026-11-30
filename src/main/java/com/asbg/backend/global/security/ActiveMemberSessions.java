package com.asbg.backend.global.security;

import com.asbg.backend.global.config.SessionStoreConfig;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.context.annotation.Profile;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.RedisScript;
import org.springframework.stereotype.Component;

import java.time.Duration;
import java.util.List;

@Component
@Profile(SessionStoreConfig.ENABLED_PROFILE)
public class ActiveMemberSessions {

    private static final Duration PENDING_TIMEOUT = Duration.ofSeconds(10);

    private static final RedisScript<String> CONFIRM = RedisScript.of("""
            if redis.call('get', KEYS[2]) ~= ARGV[1] then
                return false
            end
            local previous = redis.call('get', KEYS[1])
            redis.call('psetex', KEYS[1], ARGV[2], ARGV[1])
            redis.call('del', KEYS[2])
            return previous or ''
            """, String.class);

    private static final RedisScript<Long> RELEASE = RedisScript.of("""
            local released = 0
            for i = 1, 2 do
                if redis.call('get', KEYS[i]) == ARGV[1] then
                    released = released + redis.call('del', KEYS[i])
                end
            end
            return released
            """, Long.class);

    private final StringRedisTemplate redis;
    private final Duration absoluteTimeout;

    public ActiveMemberSessions(StringRedisTemplate redis,
                                @Value("${app.auth.absolute-timeout}") Duration absoluteTimeout) {
        this.redis = redis;
        this.absoluteTimeout = absoluteTimeout;
    }

    public boolean isActive(long memberId, String sessionId) {
        return status(memberId, sessionId) == SessionStatus.ACTIVE;
    }

    public boolean claim(long memberId, String sessionId) {
        return Boolean.TRUE.equals(
                redis.opsForValue().setIfAbsent(pendingKey(memberId), sessionId, PENDING_TIMEOUT));
    }

    public Confirmation confirm(long memberId, String sessionId) {
        String previous = redis.execute(
                CONFIRM,
                List.of(activeKey(memberId), pendingKey(memberId)),
                sessionId, Long.toString(absoluteTimeout.toMillis()));
        if (previous == null) {
            return Confirmation.FAILED;
        }
        return new Confirmation(true, previous.isEmpty() ? null : previous);
    }

    public void release(long memberId, String sessionId) {
        redis.execute(RELEASE, List.of(activeKey(memberId), pendingKey(memberId)), sessionId);
    }

    public void revokeAll(long memberId) {
        redis.delete(List.of(activeKey(memberId), pendingKey(memberId)));
    }
    
    private static String activeKey(long memberId) {
        return "asbg:auth:active:{" + memberId + "}";
    }

    private static String pendingKey(long memberId) {
        return "asbg:auth:pending:{" + memberId + "}";
    }

    public record Confirmation(boolean confirmed, String replacedSessionId) {
        static final Confirmation FAILED = new Confirmation(false, null);
    }

    // Redis에서 세션의 상태를 조회
    public SessionStatus status(long memberId, String sessionId) {
        String active = redis.opsForValue().get(activeKey(memberId));
        if (active == null) {
            return SessionStatus.ABSENT;
        }
        return active.equals(sessionId) ? SessionStatus.ACTIVE : SessionStatus.REPLACED;
    }

    public enum SessionStatus {
        ACTIVE,   // 활성 키 존재
        REPLACED, // 다른 곳에서 로그인해 교체됨
        ABSENT    // 활성 키 없음
    }
}
