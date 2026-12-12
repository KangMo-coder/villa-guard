package com.villaguard.db;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.assertThatThrownBy;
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
import com.villaguard.common.time.KstTime;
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
import jakarta.persistence.PersistenceException;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;
import org.testcontainers.junit.jupiter.Testcontainers;

import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.data.jpa.repository.support.SimpleJpaRepository;
import org.springframework.test.util.ReflectionTestUtils;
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
		// 주민 알림은 level 필수 (ck_notification_level). 시드 주민은 텔레그램 미연결이라 residentIntrusion()을 쓸 수 없어 필드에 직접 넣는다
		ReflectionTestUtils.setField(notification, "level", EventLevel.SUSPECT);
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

	@Test
	@DisplayName("DB 기본값으로 처음 채운 컬럼도 앱이 값을 바꿔 저장할 수 있다 (next_attempt_at·config_updated_at·last_viewed_at)")
	void generatedColumnsCanBeUpdated() {
		// 처음 INSERT 때는 DB 기본값(CURRENT_TIMESTAMP)이 들어가고, 이후 UPDATE에서는 앱 값이 저장되어야 함
		// (BE-9 알림 재시도 시각, BE-8 영역 변경 시각, BE-10 다시 열람한 시각)
		LocalDateTime later = KstTime.now().plusMinutes(5);
		User resident = this.em.find(User.class, 3L);
		Event event = this.em.find(Event.class, "e0000000-0000-4000-8000-000000000002");
		Notification notification = new Notification(NotificationType.RESIDENT_INTRUSION, event, null, resident,
				123456789L, "RESIDENT_INTRUSION:update-test");
		ReflectionTestUtils.setField(notification, "level", event.getLevel());
		this.em.persist(notification);
		flushAndClear();

		Notification savedNotification = this.em.find(Notification.class, notification.getId());
		Camera camera = this.em.find(Camera.class, "cam-02");
		EventView view = this.em.find(EventView.class,
				new EventViewId("e0000000-0000-4000-8000-000000000002", 3L));
		// 상태를 바꾸는 메서드는 각 기능 작업에서 추가하므로 여기서는 필드에 직접 넣는다
		ReflectionTestUtils.setField(savedNotification, "nextAttemptAt", later);
		ReflectionTestUtils.setField(camera, "configUpdatedAt", later);
		ReflectionTestUtils.setField(view, "lastViewedAt", later);
		flushAndClear();

		assertThat(this.em.find(Notification.class, notification.getId()).getNextAttemptAt()).isEqualTo(later);
		assertThat(this.em.find(Camera.class, "cam-02").getConfigUpdatedAt()).isEqualTo(later);
		assertThat(this.em.find(EventView.class, new EventViewId("e0000000-0000-4000-8000-000000000002", 3L))
			.getLastViewedAt()).isEqualTo(later);
	}

	@Test
	@DisplayName("id를 직접 넣는 엔티티: save()는 새 객체를 항상 INSERT로 저장하고, 같은 id면 덮어쓰지 않고 예외가 난다")
	void assignedIdSaveNeverOverwrites() {
		// Spring Data 저장소와 같은 동작 (BE-4·9에서 만들 저장소도 이 방식으로 저장됨)
		SimpleJpaRepository<Event, String> events = new SimpleJpaRepository<>(Event.class, this.em);
		Camera camera = this.em.find(Camera.class, "cam-01");
		Zone zone = this.em.find(Zone.class, "zone-201-door");

		Event fresh = newEvent(UUID.randomUUID().toString(), camera, zone);
		assertThat(fresh.isNew()).isTrue();
		events.save(fresh);
		events.flush();
		assertThat(fresh.isNew()).isFalse();
		assertThat(this.em.find(Event.class, "e0000000-0000-4000-8000-000000000001").isNew()).isFalse();

		// 같은 event_id로 다시 들어온 이벤트 (contracts 1.4 재전송): merge로 덮어쓰지 않고 PK 중복으로 실패
		this.em.clear();
		Event duplicate = newEvent("e0000000-0000-4000-8000-000000000001", camera, zone);
		assertThatThrownBy(() -> {
			events.save(duplicate);
			events.flush();
		}).isInstanceOf(PersistenceException.class);
	}

	private static Event newEvent(String id, Camera camera, Zone zone) {
		return new Event(id, camera, zone, EventLevel.SUSPECT, EventAction.INTRUSION_ATTEMPT,
				KstTime.now().minusMinutes(1), d("0.900"), "test-model", null);
	}

}
