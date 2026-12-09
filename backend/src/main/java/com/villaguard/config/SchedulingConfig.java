package com.villaguard.config;

import org.springframework.context.annotation.Configuration;
import org.springframework.scheduling.annotation.EnableScheduling;

/**
 * 주기 작업(@Scheduled)을 켠다. 알림 발송 작업자(BE-9)와 클립 30일 삭제(ClipRetentionJob, BE-19)가 쓰고, 카메라 끊김 점검도 여기에 더한다.
 * 스레드 수는 spring.task.scheduling.pool.size (application.yml).
 */
@Configuration(proxyBeanMethods = false)
@EnableScheduling
public class SchedulingConfig {

}
