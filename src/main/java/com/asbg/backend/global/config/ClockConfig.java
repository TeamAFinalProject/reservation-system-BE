package com.asbg.backend.global.config;

import org.springframework.context.annotation.Bean;
import org.springframework.context.annotation.Configuration;

import java.time.Clock;
import java.time.ZoneId;

@Configuration
public class ClockConfig {
    // 운영 서버(AWS)는 UTC라서 서비스 시간은 한국 시간 기준으로 계산합니다.
    // 테스트에서는 이 시계를 고정된 시계로 바꿔 끼울 수 있습니다.
    @Bean
    public Clock clock() {
        return Clock.system(ZoneId.of("Asia/Seoul"));
    }
}
