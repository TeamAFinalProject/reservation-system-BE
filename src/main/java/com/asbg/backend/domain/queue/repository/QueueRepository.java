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

    // 대기열 상태 조회 Valkey 스크립트
    @SuppressWarnings("rawtypes")
    private static final RedisScript<List> STATUS =
            RedisScript.of(new ClassPathResource("redis/queue/status.lua"), List.class);

    // 대기열 직접 취소 Valkey 스크립트
    private static final RedisScript<Long> CANCEL =
            RedisScript.of(new ClassPathResource("redis/queue/cancel.lua"), Long.class);

    // 하트비트가 만료된 대기자 정리 Valkey 스크립트
    private static final RedisScript<Long> EXPIRE_WAITING =
            RedisScript.of(new ClassPathResource("redis/queue/expire_waiting.lua"), Long.class);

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

    /**
     * 세션과 탭이 대기 기록의 소유자인지 확인하고 현재 대기열 상태 조회
     * 대기 중이면 하트비트를 갱신하고 내 앞 대기 인원 수 반환
     * 입장 가능하면 입장 토큰과 만료 시각 반환
     * Lua 반환 목록 첫 번째 값은 결과 코드
     */
    public StatusResult status(long memberId, String sessionId, String browserId) {
        List<?> result = redis.execute(
                STATUS,
                List.of(
                        QueueRedisKeys.waiting(memberId),
                        QueueRedisKeys.LINE,
                        QueueRedisKeys.HEARTBEAT,
                        QueueRedisKeys.admissionByMember(memberId)
                ),
                Long.toString(memberId), sessionId, browserId, QueueRedisKeys.ADMISSION_PREFIX
        );
        int code = Math.toIntExact((Long) result.get(0));
        return switch (code) {
            case -1 -> new StatusResult(StatusOutcome.NOT_IN_QUEUE, 0, null, null);
            case -2 -> new StatusResult(StatusOutcome.ANOTHER_TAB_ACTIVE, 0, null, null);
            case -3 -> new StatusResult(StatusOutcome.TOKEN_EXPIRED, 0, null, null);
            case 1 -> new StatusResult(StatusOutcome.WAITING, (Long) result.get(1), null, null);
            case 2 -> new StatusResult(
                    StatusOutcome.ADMITTED,
                    0,
                    (String) result.get(1),
                    Instant.ofEpochMilli((Long) result.get(2))
            );
            default -> throw new IllegalStateException("알 수 없는 대기열 조회 결과 코드: " + code);
        };
    }

    // 세션과 탭이 일치하면 대기, 입장 기록 제거
    public CancelResult cancel(long memberId, String sessionId, String browserId) {
        Long result = redis.execute(
                CANCEL,
                List.of(
                        QueueRedisKeys.waiting(memberId),
                        QueueRedisKeys.LINE,
                        QueueRedisKeys.HEARTBEAT,
                        QueueRedisKeys.ADMITTED,
                        QueueRedisKeys.admissionByMember(memberId)
                ),
                Long.toString(memberId), sessionId, QueueRedisKeys.ADMISSION_PREFIX, browserId
        );

        if (Long.valueOf(1).equals(result)) {
            return CancelResult.CANCELLED;
        }
        if (Long.valueOf(-1).equals(result)) {
            return CancelResult.NOT_IN_QUEUE;
        }
        if (Long.valueOf(-2).equals(result)) {
            return CancelResult.ANOTHER_TAB_ACTIVE;
        }
        throw new IllegalStateException("알 수 없는 대기열 취소 결과 코드: " + result);
    }

    // 마지막 조회 시각이 만료된 회원을 대기 줄에서 제거
    public long expireWaiting(Duration timeout, int batchSize) {
        Long removed = redis.execute(
                EXPIRE_WAITING,
                List.of(QueueRedisKeys.LINE, QueueRedisKeys.HEARTBEAT),
                Long.toString(timeout.toMillis()),
                Integer.toString(batchSize),
                QueueRedisKeys.WAITING_PREFIX
        );
        return removed;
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

    public enum StatusOutcome {
        NOT_IN_QUEUE, ANOTHER_TAB_ACTIVE, TOKEN_EXPIRED, WAITING, ADMITTED
    }

    // 상태 조회 결과
    // 대기 중이면 aheadCount를, 입장 가능하면 token과 expiresAt을 사용한다.
    public record StatusResult(StatusOutcome outcome, long aheadCount, String token, Instant expiresAt) {
    }

    public enum CancelResult {
        CANCELLED, NOT_IN_QUEUE, ANOTHER_TAB_ACTIVE
    }
}
