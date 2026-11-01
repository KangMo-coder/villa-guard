package com.villaguard.common.health;

import java.util.Map;

import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * GET /health: 서버가 떠 있는지 확인 (인증 없음, openapi.yaml /health).
 * 배포 헬스 체크용이라 DB 상태는 보지 않는다. Nginx가 /health를 앱으로 넘김(PR #58).
 */
@RestController
public class HealthController {

	@GetMapping("/health")
	public Map<String, String> health() {
		return Map.of("status", "UP");
	}

}
