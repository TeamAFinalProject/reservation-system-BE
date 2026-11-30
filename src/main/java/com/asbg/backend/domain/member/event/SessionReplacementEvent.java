package com.asbg.backend.domain.member.event;

public record SessionReplacementEvent(long memberId, String replacedSessionId) {
}
