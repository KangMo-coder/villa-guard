package com.villaguard.support;

import static org.mockito.BDDMockito.given;

import java.nio.charset.StandardCharsets;
import java.time.Instant;
import java.util.Optional;

import javax.crypto.spec.SecretKeySpec;

import com.villaguard.auth.AuthService;
import com.villaguard.camera.CameraConfigService;
import com.villaguard.camera.heartbeat.CameraHeartbeatService;
import com.villaguard.clip.ClipPlaybackService;
import com.villaguard.clip.ClipUploadService;
import com.villaguard.event.EventDetailService;
import com.villaguard.event.EventIngestService;
import com.villaguard.operator.OperatorCatalogService;
import com.villaguard.operator.ExportService;
import com.villaguard.operator.ExportZipWriter;
import com.villaguard.operator.OperatorEventService;
import com.villaguard.operator.OperatorReportService;
import com.villaguard.operator.VerdictService;
import com.villaguard.operator.ZoneService;
import com.villaguard.resident.EventResponseService;
import com.villaguard.resident.MyEventService;
import com.villaguard.resident.MyHomeService;
import com.villaguard.security.JwtConfig;
import com.villaguard.security.JwtTokenProvider;
import com.villaguard.security.SecurityConfig;
import com.villaguard.settings.AlertSettingsService;
import com.villaguard.telegram.TelegramLinkService;
import com.villaguard.user.Building;
import com.villaguard.user.Role;
import com.villaguard.user.Unit;
import com.villaguard.user.User;
import com.villaguard.user.UserRepository;
import org.junit.jupiter.api.BeforeEach;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.webmvc.test.autoconfigure.WebMvcTest;
import org.springframework.context.annotation.Import;
import org.springframework.security.crypto.bcrypt.BCryptPasswordEncoder;
import org.springframework.security.oauth2.jose.jws.MacAlgorithm;
import org.springframework.security.oauth2.jwt.JwsHeader;
import org.springframework.security.oauth2.jwt.JwtClaimsSet;
import org.springframework.security.oauth2.jwt.JwtEncoder;
import org.springframework.security.oauth2.jwt.JwtEncoderParameters;
import org.springframework.security.oauth2.jwt.NimbusJwtEncoder;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.bean.override.mockito.MockitoBean;
import org.springframework.test.util.ReflectionTestUtils;
import org.springframework.test.web.servlet.MockMvc;

/**
 * 웹 계층 테스트 공통 설정.
 * 컨트롤러 + 실제 보안 설정(SecurityConfig·JwtConfig)을 올리고, DB 대신 UserRepository를 목으로 바꾼다.
 * @WebMvcTest는 모든 컨트롤러를 올리므로, 컨트롤러가 쓰는 서비스도 여기서 목으로 둔다(없으면 컨텍스트가 뜨지 않음).
 * 서비스 목은 기본으로 null을 돌려준다 → 보안·입력 검증만 보는 테스트는 따로 설정하지 않아도 된다.
 * 시드는 BE-7 기준(세대당 대표 계정)과 같은 모양으로 주민 1명·운영자 1명을 만든다.
 */
@WebMvcTest
@ActiveProfiles("test")
@Import({ SecurityConfig.class, JwtConfig.class, JwtTokenProvider.class, AuthService.class })
public abstract class WebSecurityTestSupport {

	protected static final String PASSWORD = "password1234";

	/** 테스트 속도를 위해 해시는 한 번만 만든다 */
	private static final String PASSWORD_HASH = new BCryptPasswordEncoder().encode(PASSWORD);

	protected static final String RESIDENT_LOGIN_ID = "resident201";

	protected static final String OPERATOR_LOGIN_ID = "operator01";

	protected static final long RESIDENT_ID = 3L;

	protected static final long OPERATOR_ID = 1L;

	protected static final long UNIT_ID = 2L;

	protected static final long BUILDING_ID = 1L;

	/** 주민·운영자 API용 오류 문구 (openapi Unauthorized·Forbidden) */
	protected static final String MSG_UNAUTHORIZED = "다시 로그인해 주세요.";

	protected static final String MSG_FORBIDDEN = "접근 권한이 없어요.";

	@Autowired
	protected MockMvc mockMvc;

	@Autowired
	protected JwtTokenProvider tokenProvider;

	@Autowired
	protected JwtEncoder jwtEncoder;

	@MockitoBean
	protected UserRepository userRepository;

	/** @WebMvcTest가 모든 컨트롤러를 올리므로 워커 이벤트 컨트롤러(BE-4)의 서비스도 목으로 둔다 */
	@MockitoBean
	protected EventIngestService eventIngestService;

	// BE-8 서비스 (컨트롤러 테스트에서 given(...)으로 응답을 정함)
	@MockitoBean
	protected CameraConfigService cameraConfigService;

	@MockitoBean
	protected OperatorReportService operatorReportService;

	@MockitoBean
	protected VerdictService verdictService;

	@MockitoBean
	protected ZoneService zoneService;

	@MockitoBean
	protected OperatorCatalogService operatorCatalogService;

	@MockitoBean
	protected OperatorEventService operatorEventService;

	@MockitoBean
	protected ExportService exportService;

	@MockitoBean
	protected ExportZipWriter exportZipWriter;

	// BE-9 클립 업로드·로컬 재생 서비스
	@MockitoBean
	protected ClipUploadService clipUploadService;

	@MockitoBean
	protected ClipPlaybackService clipPlaybackService;
	/** 텔레그램 연결 컨트롤러(BE-9)의 서비스 */
	@MockitoBean
	protected TelegramLinkService telegramLinkService;

	/** 주민 이벤트 목록 컨트롤러(U03)의 서비스 */
	@MockitoBean
	protected MyEventService myEventService;

	/** 주민 홈 현황 컨트롤러(U02)의 서비스 */
	@MockitoBean
	protected MyHomeService myHomeService;

	// BE-10 이벤트 상세(U04·A07·A08)와 주민 응답·오탐 신고(U04·U05) 서비스
	@MockitoBean
	protected EventDetailService eventDetailService;

	@MockitoBean
	protected EventResponseService eventResponseService;

	/** 주의 알림 설정 컨트롤러(U07 /api/me/settings)의 서비스 */
	@MockitoBean
	protected AlertSettingsService alertSettingsService;

	/** 워커 heartbeat 컨트롤러(contracts 3.5)의 서비스 */
	@MockitoBean
	protected CameraHeartbeatService cameraHeartbeatService;

	protected User resident;

	protected User operator;

	@BeforeEach
	void setUpUsers() {
		Building building = new Building("샘플빌라");
		ReflectionTestUtils.setField(building, "id", BUILDING_ID);
		Unit unit = new Unit(building, "201호");
		ReflectionTestUtils.setField(unit, "id", UNIT_ID);

		this.resident = new User(unit, Role.RESIDENT, RESIDENT_LOGIN_ID, PASSWORD_HASH);
		ReflectionTestUtils.setField(this.resident, "id", RESIDENT_ID);
		this.operator = new User(null, Role.OPERATOR, OPERATOR_LOGIN_ID, PASSWORD_HASH);
		ReflectionTestUtils.setField(this.operator, "id", OPERATOR_ID);

		for (User user : new User[] { this.resident, this.operator }) {
			given(this.userRepository.findByLoginId(user.getLoginId())).willReturn(Optional.of(user));
			given(this.userRepository.findById(user.getId())).willReturn(Optional.of(user));
			given(this.userRepository.findWithUnitById(user.getId())).willReturn(Optional.of(user));
		}
	}

	protected String bearer(User user) {
		return "Bearer " + this.tokenProvider.issue(user);
	}

	/** 이미 만료된 토큰 (서명은 정상) */
	protected String expiredBearer(User user) {
		Instant past = Instant.now().minusSeconds(8 * 24 * 3600);
		JwtClaimsSet claims = JwtClaimsSet.builder()
			.subject(String.valueOf(user.getId()))
			.issuedAt(past)
			.expiresAt(past.plusSeconds(7 * 24 * 3600))
			.claim(JwtTokenProvider.CLAIM_ROLE, user.getRole().name())
			.claim(JwtTokenProvider.CLAIM_TOKEN_VERSION, user.getTokenVersion())
			.build();
		return "Bearer " + encode(this.jwtEncoder, claims);
	}

	/** 다른 키로 서명한 토큰 (위조) */
	protected String foreignSignedBearer(User user) {
		JwtEncoder foreign = NimbusJwtEncoder
			.withSecretKey(new SecretKeySpec(
					"another-secret-key-not-used-by-server-0123".getBytes(StandardCharsets.UTF_8), "HmacSHA256"))
			.algorithm(MacAlgorithm.HS256)
			.build();
		JwtClaimsSet claims = JwtClaimsSet.builder()
			.subject(String.valueOf(user.getId()))
			.issuedAt(Instant.now())
			.expiresAt(Instant.now().plusSeconds(3600))
			.claim(JwtTokenProvider.CLAIM_TOKEN_VERSION, user.getTokenVersion())
			.build();
		return "Bearer " + encode(foreign, claims);
	}

	private static String encode(JwtEncoder encoder, JwtClaimsSet claims) {
		return encoder.encode(JwtEncoderParameters.from(JwsHeader.with(MacAlgorithm.HS256).build(), claims))
			.getTokenValue();
	}

}
