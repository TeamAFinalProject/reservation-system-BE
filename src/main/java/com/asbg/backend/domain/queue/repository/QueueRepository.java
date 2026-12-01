package com.asbg.backend.domain.queue.repository;

import com.asbg.backend.global.config.SessionStoreConfig;
import lombok.RequiredArgsConstructor;
import org.springframework.context.annotation.Profile;
import org.springframework.core.io.ClassPathResource;
import org.springframework.data.redis.core.StringRedisTemplate;
import org.springframework.data.redis.core.script.RedisScript;
import org.springframework.stereotype.Repository;

import java.time.Duration;
import java.time.Instant;
import java.util.ArrayList;
import java.util.List;
import java.util.Optional;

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

    // 예약 완료 표시 (이후 대기열 진입은 거부됨). 예약 취소 때 이 키를 지우는 것은 취소 담당이 추가
    public void markReserved(long memberId) {
        redis.opsForValue().set(QueueRedisKeys.reserved(memberId), "1");
    }

    // 예약 완료 표시 해제 (예약이 취소되면 다시 대기열에 들어올 수 있음)
    public void clearReserved(long memberId) {
        redis.delete(QueueRedisKeys.reserved(memberId));
    }

    // 대기열 이탈 Valkey 스크립트
    private static final RedisScript<Long> LEAVE =
            RedisScript.of(new ClassPathResource("redis/queue/leave.lua"), Long.class);

    // 입장 처리 Valkey 스크립트
    @SuppressWarnings("rawtypes")
    private static final RedisScript<List> ADMIT =
            RedisScript.of(new ClassPathResource("redis/queue/admit.lua"), List.class);

    // 입장 토큰 조회 Valkey 스크립트 (Valkey 기준 현재 시각도 함께 반환)
    @SuppressWarnings("rawtypes")
    private static final RedisScript<List> FIND_ADMISSION =
            RedisScript.of(new ClassPathResource("redis/queue/find_admission.lua"), List.class);

    private final StringRedisTemplate redis;

    // 대기열 입장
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
                Long.toString(memberId), sessionId, browserId, QueueRedisKeys.ADMISSION_PREFIX,
                replaceableSessionId == null ? "" : replaceableSessionId);
        if ((Long) result.get(0) == REJECTED_RESERVED) {
            return EnterResult.REJECTED;
        }
        if ((Long) result.get(0) == REJECTED_OTHER_SESSION) {
            return EnterResult.ownedBy((String) result.get(2));
        }
        return EnterResult.registered((Long) result.get(1));
    }

    // 대기열 이탈 (해당 세션의 대기, 입장 기록을 모두 제거)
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

    /**
     * 만료된 입장자를 정리하고 빈 자리만큼 대기열 앞에서 입장시킴
     *
     * @param capacity 동시 입장 최대 인원
     * @param ttl      입장 토큰 유효 시간
     * @param grace    만료 후 토큰 키를 남겨 두는 시간
     * @param tokens   발급할 토큰 후보 (앞에서부터 입장 순서대로 사용)
     */
    public AdmitResult admit(int capacity, Duration ttl, Duration grace, List<String> tokens) {
        ArrayList<String> args = new ArrayList<>(6 + tokens.size());
        args.add(Integer.toString(capacity));
        args.add(Long.toString(ttl.toMillis()));
        args.add(Long.toString(grace.toMillis()));
        args.add(QueueRedisKeys.ADMISSION_PREFIX);
        args.add(QueueRedisKeys.ADMISSION_MEMBER_PREFIX);
        args.add(QueueRedisKeys.WAITING_PREFIX);
        args.addAll(tokens);

        List<?> result = redis.execute(
                ADMIT,
                List.of(QueueRedisKeys.LINE, QueueRedisKeys.ADMITTED, QueueRedisKeys.HEARTBEAT),
                args.toArray());
        return new AdmitResult((Long) result.get(0), (Long) result.get(1));
    }

    // 입장 토큰 조회 (키가 없거나 필드 빠졌으면 empty)
    public Optional<AdmissionToken> findAdmission(String token) {
        List<?> result = redis.execute(FIND_ADMISSION, List.of(QueueRedisKeys.admission(token)));
        if (result.isEmpty()) {
            return Optional.empty();
        }
        return Optional.of(new AdmissionToken(
                Long.parseLong((String) result.get(0)),
                Instant.ofEpochMilli(Long.parseLong((String) result.get(1))),
                Instant.ofEpochMilli((Long) result.get(2))
        ));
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

    // 입장 처리 결과
    public record AdmitResult(long admitted, long expired) {
    }

    // 입장 토큰
    public record AdmissionToken(long memberId, Instant expiresAt, Instant checkedAt) {
    }
}
