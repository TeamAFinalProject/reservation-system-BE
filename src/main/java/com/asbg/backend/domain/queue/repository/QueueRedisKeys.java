package com.asbg.backend.domain.queue.repository;

import lombok.AccessLevel;
import lombok.NoArgsConstructor;

/**
 * Redis 키를 발급하는 유틸 클래스
 */
@NoArgsConstructor(access = AccessLevel.PRIVATE)
public final class QueueRedisKeys {

    private static final String PREFIX = "asbg:queue:{q}:";

    public static final String SEQ = PREFIX + "seq";
    public static final String LINE = PREFIX + "line";
    public static final String ADMITTED = PREFIX + "admitted";
    public static final String HEARTBEAT = PREFIX + "heartbeat";

    public static final String WAITING_PREFIX = PREFIX + "waiting:";
    public static final String ADMISSION_PREFIX = PREFIX + "admission:";
    public static final String ADMISSION_MEMBER_PREFIX = PREFIX + "admission:member:";

    public static String waiting(long memberId) {
        return WAITING_PREFIX + memberId;
    }

    public static String reserved(long memberId) {
        return PREFIX + "reserved:" + memberId;
    }

    public static String admission(String token) {
        return ADMISSION_PREFIX + token;
    }

    public static String admissionByMember(long memberId) {
        return ADMISSION_MEMBER_PREFIX + memberId;
    }

    public static String stock(long slotId) {
        return PREFIX + "stock:" + slotId;
    }
}
