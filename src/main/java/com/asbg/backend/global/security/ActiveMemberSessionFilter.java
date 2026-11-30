package com.asbg.backend.global.security;

import com.asbg.backend.domain.member.domain.MemberPrincipal;
import com.asbg.backend.global.security.ActiveMemberSessions.SessionStatus;
import jakarta.servlet.FilterChain;
import jakarta.servlet.ServletException;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import org.springframework.security.core.context.SecurityContextHolder;
import org.springframework.web.filter.OncePerRequestFilter;

import java.io.IOException;

final class ActiveMemberSessionFilter extends OncePerRequestFilter {

    static final String REPLACED_ATTRIBUTE = ActiveMemberSessionFilter.class.getName() + ".REPLACED";
    private final ActiveMemberSessions activeSessions;

    ActiveMemberSessionFilter(ActiveMemberSessions activeSessions) {
        this.activeSessions = activeSessions;
    }

    @Override
    protected void doFilterInternal(HttpServletRequest request, HttpServletResponse response, FilterChain filterChain)
            throws ServletException, IOException {
        var authentication = SecurityContextHolder.getContext().getAuthentication();

        if (authentication != null && authentication.getPrincipal() instanceof MemberPrincipal principal) {
            var session = request.getSession(false);

            var status = (session == null)
                    ? SessionStatus.ABSENT  // 세션 없으면 redis 조회 없이 바로 absent 판정
                    : activeSessions.status(principal.memberId(), session.getId());

            if (status != SessionStatus.ACTIVE) {
                SecurityContextHolder.clearContext();
                if (session != null) {
                    session.invalidate();
                }
                if (status == SessionStatus.REPLACED) {
                    request.setAttribute(REPLACED_ATTRIBUTE, Boolean.TRUE);
                }
            }
        }
        filterChain.doFilter(request, response);
    }
}
