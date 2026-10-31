package com.villaguard;

import com.villaguard.common.time.KstTime;

import org.springframework.boot.SpringApplication;
import org.springframework.boot.autoconfigure.SpringBootApplication;

@SpringBootApplication
public class VillaGuardApplication {

	public static void main(String[] args) {
		// 배포 환경 설정과 관계없이 JVM 기본 시간대를 한국 시간으로 고정 (LocalDateTime.now()가 KST가 되게)
		KstTime.useAsJvmDefault();
		SpringApplication.run(VillaGuardApplication.class, args);
	}

}
