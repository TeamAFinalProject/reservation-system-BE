package com.asbg.backend.global.config;

import com.asbg.backend.domain.queue.repository.QueueRepository;
import com.asbg.backend.domain.queue.service.AdmissionTokenVerifier;
import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;

import java.time.Clock;

import static org.mockito.Mockito.mock;

/**
 * Valkey가 없는 test 프로필용 입장 토큰 검증기 (모든 토큰을 거부)
 * 슬롯 컨트롤러는 test 프로필에서도 뜨지만 실제 검증기는 Valkey 빈이라 꺼져 있음
 */
@Configuration(proxyBeanMethods = false)
@Profile("test & !valkey-test & !smoke")
public class NoValkeyAdmissionTokenConfig {

    @Bean
    AdmissionTokenVerifier admissionTokenVerifier() {
        return new AdmissionTokenVerifier(mock(QueueRepository.class), Clock.systemUTC());
    }
}
