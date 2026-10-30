package com.villaguard.db;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.within;

import java.math.BigDecimal;
import java.time.LocalDateTime;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.UUID;

import com.villaguard.camera.Camera;
import com.villaguard.camera.CameraHealthStatus;
import com.villaguard.camera.DoorLockPoint;
import com.villaguard.camera.NormalizedRect;
import com.villaguard.camera.Zone;
import com.villaguard.camera.ZoneType;
import com.villaguard.camera.ZoneUnit;
import com.villaguard.camera.ZoneUnitId;
import com.villaguard.event.ClipStatus;
import com.villaguard.event.Event;
import com.villaguard.event.EventAction;
import com.villaguard.event.EventLevel;
import com.villaguard.event.EventStatus;
import com.villaguard.event.EventView;
import com.villaguard.event.EventViewId;
import com.villaguard.event.FpReport;
import com.villaguard.event.OperatorVerdict;
import com.villaguard.event.ReportReason;
import com.villaguard.event.ReportStatus;
import com.villaguard.event.ResponseType;
import com.villaguard.event.UserResponse;
import com.villaguard.event.VerdictType;
import com.villaguard.notification.Notification;
import com.villaguard.notification.NotificationStatus;
import com.villaguard.notification.NotificationType;
import com.villaguard.support.MySqlTestSupport;
import com.villaguard.telegram.TelegramLinkCode;
import com.villaguard.user.Building;
import com.villaguard.user.Role;
import com.villaguard.user.Unit;
import com.villaguard.user.User;
import jakarta.persistence.EntityManager;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.testcontainers.junit.jupiter.Testcontainers;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.transaction.annotation.Transactional;

/**
 * 엔티티로 새 행을 저장·조회할 수 있는지 확인 (BE-7). 각 테스트는 롤백되어 시드에 영향이 없다.
 * <ul>
 * <li>DB 기본값 컬럼(created_at 등)은 INSERT에서 빠지고 저장 후 DB 값으로 채워지는지 (@Generated)</li>
 * <li>엔티티 기본값(status 등)이 CHECK 제약을 통과하는지</li>
 * </ul>
 */
@Testcontainers(disabledWithoutDocker = true)
@Transactional
class EntityMappingTest extends MySqlTestSupport {

	private static final ZoneId KST = ZoneId.of("Asia/Seoul");

	@Autowired
	private EntityManager em;

	/** 저장 → DB 반영 → 1차 캐시 비우기 (다음 조회가 DB에서 읽게) */
	private void flushAndClear() {
		this.em.flush();
		this.em.clear();
	}

	private static BigDecimal d(String value) {
		return new BigDecimal(value);
	}

	@Test
	@DisplayName("건물·세대·사용자: 생성 시각은 DB가 KST로 채우고, 텔레그램은 미연결·주의 알림은 OFF가 기본")
	void buildingUnitUser() {
		Building building = new Building("테스트빌라", "경기도 성남시");
		this.em.persist(building);
		Unit unit = new Unit(building, "301호");
		this.em.persist(unit);
		User user = new User(unit, Role.RESIDENT, "mapping-test-301", "x".repeat(60));
		this.em.persist(user);
		flushAndClear();

		User loaded = this.em.find(User.class, user.getId());
		LocalDateTime now = LocalDateTime.now(KST);
		assertThat(loaded.getUnitId()).isEqualTo(unit.getId());
		assertThat(loaded.getTokenVersion()).isZero();
		assertThat(loaded.getTelegramChatId()).isNull();
		assertThat(loaded.getTelegramLinkedAt()).isNull();
		assertThat(loaded.isCautionAlertEnabled()).isFalse();
		assertThat(loaded.getCreatedAt()).isCloseTo(now, within(1, ChronoUnit.MINUTES));
		assertThat(loaded.getUpdatedAt()).isNotNull();
		assertThat(this.em.find(Building.class, building.getId()).getCreatedAt()).isNotNull();
		assertThat(this.em.find(Unit.class, unit.getId()).getCreatedAt()).isNotNull();
	}

	@Test
	@DisplayName("카메라·영역·영역-세대 매핑: 상태 기본값 NORMAL, 도어락 위치는 PRIVATE에 있고 COMMON은 null 가능")
	void cameraZoneMapping() {
		Building building = this.em.find(Building.class, 1L);
		Unit unit = this.em.find(Unit.class, 1L);
		Camera camera = new Camera("cam-test", building, "테스트 카메라", 1280, 720);
		this.em.persist(camera);
		Zone privateZone = new Zone("zone-test-door", camera, "테스트 현관", ZoneType.PRIVATE,
				new NormalizedRect(d("0.1"), d("0.1"), d("0.3"), d("0.5")), new DoorLockPoint(d("0.2"), d("0.3")));
		Zone commonZone = new Zone("zone-test-common", camera, "테스트 공용", ZoneType.COMMON,
				new NormalizedRect(d("0.5"), d("0.1"), d("0.4"), d("0.8")), null);
		this.em.persist(privateZone);
		this.em.persist(commonZone);
		this.em.persist(new ZoneUnit(privateZone, unit));
		flushAndClear();

		Camera loadedCamera = this.em.find(Camera.class, "cam-test");
		assertThat(loadedCamera.getHealthStatus()).isEqualTo(CameraHealthStatus.NORMAL);
		assertThat(loadedCamera.getLastHeartbeatAt()).isNull();
		assertThat(loadedCamera.getConfigUpdatedAt()).isNotNull();
		assertThat(this.em.find(Zone.class, "zone-test-door").getDoorLockPoint().getX()).isEqualByComparingTo("0.2");
		assertThat(this.em.find(Zone.class, "zone-test-common").getDoorLockPoint()).isNull();
		ZoneUnit mapping = this.em.find(ZoneUnit.class, new ZoneUnitId("zone-test-door", unit.getId()));
		assertThat(mapping.getUnit().getName()).isEqualTo("101호");
		assertThat(mapping.getCreatedAt()).isNotNull();
	}

	@Test
	@DisplayName("이벤트 → 열람 → NORMAL 응답 + 신고 → 판정 → 알림 작업을 엔티티로 저장할 수 있다")
	void eventFlow() {
		Camera camera = this.em.find(Camera.class, "cam-01");
		Zone zone = this.em.find(Zone.class, "zone-201-door");
		User resident = this.em.find(User.class, 3L);
		User operator = this.em.find(User.class, 1L);
		String eventId = UUID.randomUUID().toString();
		LocalDateTime startedAt = LocalDateTime.now(KST).minusMinutes(1).truncatedTo(ChronoUnit.SECONDS);

		Event event = new Event(eventId, camera, zone, EventLevel.SUSPECT, EventAction.INTRUSION_ATTEMPT,
				startedAt, d("0.876"), "test-model", "{\"frames\": 12}");
		this.em.persist(event);
		this.em.persist(new EventView(event, resident));
		UserResponse normal = new UserResponse(event, resident, ResponseType.NORMAL);
		this.em.persist(normal);
		this.em.persist(new FpReport(event, normal, ReportReason.OTHER, "테스트 신고", true));
		this.em.persist(new OperatorVerdict(event, operator, VerdictType.INCONCLUSIVE, "테스트 판정 근거"));
		Notification notification = new Notification(NotificationType.RESIDENT_INTRUSION, event, null, resident,
				123456789L, "RESIDENT_INTRUSION:" + eventId + ":" + resident.getId());
		this.em.persist(notification);
		flushAndClear();

		Event loaded = this.em.find(Event.class, eventId);
		assertThat(loaded.getStatus()).isEqualTo(EventStatus.OPEN);
		assertThat(loaded.getEndedAt()).isNull();
		assertThat(loaded.getStartedAt()).isEqualTo(startedAt);
		assertThat(loaded.getReceivedAt()).isNotNull();
		assertThat(loaded.getUpdatedAt()).isNotNull();
		assertThat(loaded.getClipStatus()).isEqualTo(ClipStatus.PREPARING);
		assertThat(loaded.getDebug()).contains("frames");

		EventView view = this.em.find(EventView.class, new EventViewId(eventId, resident.getId()));
		assertThat(view.getFirstViewedAt()).isNotNull();
		assertThat(view.getLastViewedAt()).isNotNull();

		FpReport report = this.em.createQuery("select r from FpReport r where r.event.id = :id", FpReport.class)
			.setParameter("id", eventId)
			.getSingleResult();
		assertThat(report.getStatus()).isEqualTo(ReportStatus.PENDING);
		assertThat(report.getResponse().getResponse()).isEqualTo(ResponseType.NORMAL);
		assertThat(report.isTrainingConsent()).isTrue();

		OperatorVerdict verdict = this.em
			.createQuery("select v from OperatorVerdict v where v.event.id = :id", OperatorVerdict.class)
			.setParameter("id", eventId)
			.getSingleResult();
		assertThat(verdict.getOperator().getRole()).isEqualTo(Role.OPERATOR);
		assertThat(verdict.getCreatedAt()).isNotNull();

		Notification loadedNotification = this.em.find(Notification.class, notification.getId());
		assertThat(loadedNotification.getStatus()).isEqualTo(NotificationStatus.PENDING);
		assertThat(loadedNotification.getAttemptCount()).isZero();
		assertThat(loadedNotification.getNextAttemptAt()).isNotNull();
	}

	@Test
	@DisplayName("텔레그램 연결 코드: 만료 시각이 생성 시각(DB, KST)보다 뒤면 저장된다")
	void telegramLinkCode() {
		User resident = this.em.find(User.class, 3L);
		LocalDateTime expiresAt = LocalDateTime.now(KST).plusMinutes(10).truncatedTo(ChronoUnit.SECONDS);
		this.em.persist(new TelegramLinkCode("test_code-01", resident, expiresAt));
		flushAndClear();

		TelegramLinkCode loaded = this.em.find(TelegramLinkCode.class, "test_code-01");
		assertThat(loaded.getUser().getId()).isEqualTo(3L);
		assertThat(loaded.getCreatedAt()).isBefore(loaded.getExpiresAt());
		assertThat(loaded.getUsedAt()).isNull();
	}

}
