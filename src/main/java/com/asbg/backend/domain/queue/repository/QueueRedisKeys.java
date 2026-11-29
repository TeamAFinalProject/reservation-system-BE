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

    public static String waiting(long memberId) {
        return PREFIX + "waiting:" + memberId;
    }

    public static String reserved(long memberId) {
        return PREFIX + "reserved:" + memberId;
    }

    public static String admission(String token) {
        return PREFIX + "admission:" + token;
    }

    public static String admissionByMember(long memberId) {
        return PREFIX + "admission:member:" + memberId;
    }

    public static String stock(long slotId) {
        return PREFIX + "stock:" + slotId;
    }
}
