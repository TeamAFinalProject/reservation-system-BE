package com.asbg.backend.global.config;

import org.springframework.boot.autoconfigure.condition.ConditionalOnProperty;
import org.springframework.context.annotation.Configuration;
import org.springframework.context.annotation.Profile;
import org.springframework.scheduling.annotation.EnableScheduling;

// booking 역할은 QUEUE_SCHEDULER_ENABLED 값과 무관하게 스케줄러를 켜지 않는다.
@Profile("!booking")
@Configuration(proxyBeanMethods = false)
@EnableScheduling
@ConditionalOnProperty(prefix = "app.queue.scheduler", name = "enabled", havingValue = "true", matchIfMissing = true)
public class SchedulingConfig {

}
