package com.asbg.backend.domain.member.event;

public record SessionLogoutEvent(long memberId, String sessionId) {
}