package com.villaguard.resident;

import com.villaguard.security.AuthUser;

import org.springframework.security.core.annotation.AuthenticationPrincipal;
import org.springframework.web.bind.annotation.GetMapping;
import org.springframework.web.bind.annotation.RestController;

/**
 * U02 GET /api/me/home: 내 세대 현황. RESIDENT만 (/api/me/** 보안 설정).
 */
@RestController
public class MyHomeController {

	private final MyHomeService myHomeService;

	public MyHomeController(MyHomeService myHomeService) {
		this.myHomeService = myHomeService;
	}

	@GetMapping("/api/me/home")
	public MyHomeResponse home(@AuthenticationPrincipal AuthUser authUser) {
		return this.myHomeService.get(authUser);
	}

}
