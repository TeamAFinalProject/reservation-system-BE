package com.asbg.backend.global.config;

import com.asbg.backend.global.exception.ErrorCode;
import com.asbg.backend.global.presentation.BaseResponse;
import jakarta.servlet.Filter;
import jakarta.servlet.ServletRequest;
import jakarta.servlet.http.HttpServletRequest;
import jakarta.servlet.http.HttpServletResponse;
import lombok.extern.slf4j.Slf4j;
import org.springframework.beans.factory.annotation.Value;
import org.springframework.boot.web.servlet.FilterRegistrationBean;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;
import org.springframework.core.Ordered;
import org.springframework.core.env.Environment;
import org.springframework.core.env.Profiles;
import org.springframework.dao.DataAccessException;
import org.springframework.data.redis.RedisSystemException;
import org.springframework.http.HttpHeaders;
import org.springframework.http.MediaType;
import org.springframework.session.FlushMode;
import org.springframework.session.config.SessionRepositoryCustomizer;
import org.springframework.session.data.redis.RedisSessionRepository;
import org.springframework.session.data.redis.config.annotation.web.http.EnableRedisHttpSession;
import org.springframework.session.web.http.DefaultCookieSerializer;
import org.springframework.session.web.http.SessionRepositoryFilter;
import org.springframework.web.util.ContentCachingResponseWrapper;
import org.springframework.web.util.UrlPathHelper;
import tools.jackson.databind.json.JsonMapper;

import java.time.Duration;
import java.util.ArrayList;
import java.util.List;
import java.util.function.BooleanSupplier;

@Configuration(proxyBeanMethods = false)
@Profile(SessionStoreConfig.ENABLED_PROFILE)
@EnableRedisHttpSession(redisNamespace = SessionStoreConfig.SESSION_NAMESPACE, flushMode = FlushMode.IMMEDIATE)
@Slf4j
public class SessionStoreConfig {
    public static final String ENABLED_PROFILE = "!smoke & (!test | valkey-test)";
    public static final String SESSION_NAMESPACE = "asbg:auth:session";
    public static final String SESSION_COOKIE = "ASBG_SESSION";
    private static final String LOGIN_COMPLETION = SessionStoreConfig.class.getName() + ".LOGIN_COMPLETION";

    public static void completeLoginAfterSessionSave(HttpServletRequest request, BooleanSupplier confirm, Runnable revoke) {
        request.setAttribute(LOGIN_COMPLETION, new LoginCompletion(confirm, revoke));
    }

    @Bean
    SessionRepositoryCustomizer<RedisSessionRepository> redisSessionCustomizer(@Value("${app.auth.idle-timeout}") Duration idleTimeout,
                           @Value("${app.auth.absolute-timeout}") Duration absoluteTimeout) {
        if (idleTimeout.toSeconds() < 1 || idleTimeout.toSeconds() > Integer.MAX_VALUE
                || absoluteTimeout.toSeconds() < 1) {
            throw new IllegalArgumentException("세션 만료 시간은 1초 이상이어야 합니다.");
        }
        return repository -> repository.setDefaultMaxInactiveInterval(idleTimeout);
    }

    @Bean
    DefaultCookieSerializer cookieSerializer(Environment environment) {
        DefaultCookieSerializer serializer = new DefaultCookieSerializer();
        serializer.setCookieName(SESSION_COOKIE);
        serializer.setCookiePath("/");
        serializer.setSameSite("Lax");
        serializer.setUseHttpOnlyCookie(true);
        serializer.setUseSecureCookie(environment.acceptsProfiles(Profiles.of("prod")));
        return serializer;
    }

    @Bean
    FilterRegistrationBean<SessionRepositoryFilter<?>> redisSessionFilter(SessionRepositoryFilter<?> filter) {
        var registration = new FilterRegistrationBean<SessionRepositoryFilter<?>>(filter);
        registration.setName("springSessionRepositoryFilter");
        registration.setOrder(SessionRepositoryFilter.DEFAULT_ORDER);
        return registration;
    }

    @Bean
    FilterRegistrationBean<Filter> sessionStoreFailureFilter(JsonMapper mapper) {
        Filter filter = (request, response, chain) -> {
            var httpRequest = (HttpServletRequest) request;
            var httpResponse = (HttpServletResponse) response;
            // Hold the login response until Spring Session's final save has succeeded.
            var loginResponse = "POST".equals(httpRequest.getMethod())
                    && "/api/auth/login".equals(UrlPathHelper.defaultInstance.getPathWithinApplication(httpRequest))
                    ? new LoginResponse(httpResponse) : null;
            try {
                chain.doFilter(request, loginResponse == null ? response : loginResponse);
                if (loginResponse != null) {
                    var completion = (LoginCompletion) request.getAttribute(LOGIN_COMPLETION);
                    if (completion == null || (loginResponse.getStatus() >= 200 && loginResponse.getStatus() < 300)) {
                        if (completion != null && (!loginResponse.hasSessionCookie() || !completion.confirm().getAsBoolean())) {
                            throw new RedisSystemException("Login session could not be confirmed", null);
                        }
                        loginResponse.publishSessionCookies();
                    } else {
                        revokeLogin(request);
                    }
                    loginResponse.copyBodyToResponse();
                    request.removeAttribute(LOGIN_COMPLETION);
                }
            } catch (DataAccessException exception) {
                revokeLogin(request);
                if (httpResponse.isCommitted()) {
                    throw exception;
                }
                var unavailable = ErrorCode.SERVICE_UNAVAILABLE;
                byte[] body = mapper.writeValueAsBytes(BaseResponse.failure(unavailable, null));
                httpResponse.resetBuffer();
                httpResponse.setStatus(unavailable.status().value());
                httpResponse.setContentType(MediaType.APPLICATION_JSON_VALUE);
                httpResponse.setContentLength(body.length);
                httpResponse.getOutputStream().write(body);
            } finally {
                revokeLogin(request);
            }
        };
        var registration = new FilterRegistrationBean<>(filter);
        registration.setOrder(Ordered.HIGHEST_PRECEDENCE + 20);
        return registration;
    }

    private static void revokeLogin(ServletRequest request) {
        var completion = (LoginCompletion) request.getAttribute(LOGIN_COMPLETION);
        if (completion != null) {
            request.removeAttribute(LOGIN_COMPLETION);
            try {
                completion.revoke().run();
            } catch (RuntimeException exception) {
                log.warn("Failed to clean up an incomplete login session ({})", exception.getClass().getSimpleName());
            }
        }
    }

    private record LoginCompletion(BooleanSupplier confirm, Runnable revoke) {
    }

    private static final class LoginResponse extends ContentCachingResponseWrapper {
        private final List<String> sessionCookies = new ArrayList<>();

        private LoginResponse(HttpServletResponse response) {
            super(response);
        }

        @Override
        public void addHeader(String name, String value) {
            if (HttpHeaders.SET_COOKIE.equalsIgnoreCase(name) && value.startsWith(SESSION_COOKIE + "=")) {
                sessionCookies.add(value);
                return;
            }
            super.addHeader(name, value);
        }

        private void publishSessionCookies() {
            sessionCookies.forEach(cookie -> super.addHeader(HttpHeaders.SET_COOKIE, cookie));
        }

        private boolean hasSessionCookie() {
            return !sessionCookies.isEmpty();
        }
    }
}
