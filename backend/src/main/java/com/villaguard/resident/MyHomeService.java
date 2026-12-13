package com.villaguard.resident;

import java.util.List;

import com.villaguard.common.error.ApiException;
import com.villaguard.common.error.ErrorCode;
import com.villaguard.resident.MyHomeResponse.LatestReview;
import com.villaguard.security.AuthUser;
import com.villaguard.telegram.TelegramLinkService;
import com.villaguard.user.MeResponse;
import com.villaguard.user.User;
import com.villaguard.user.UserRepository;

import org.springframework.data.domain.Limit;
import org.springframework.stereotype.Service;
import org.springframework.transaction.annotation.Transactional;

/**
 * U02 내 세대 현황. 홈 화면에 필요한 값을 한 번에 모은다.
 * 최근 이벤트와 텔레그램 상태는 각 API의 서비스를 그대로 불러 값이 어긋나지 않게 한다.
 * 읽기만 하며 열람·응답·신고는 기록하지 않는다(열람 기록은 U04 상세에서만, D-08).
 */
@Service
public class MyHomeService {

	private static final int RECENT_EVENTS = 2;

	private static final int UNANSWERED_PREVIEW_SIZE = 3;

	private static final MyEventFilter ALL = new MyEventFilter(null, null, null, null, null);

	private static final MyEventFilter UNANSWERED = new MyEventFilter(null, null, null, null, null, true);

	private final UserRepository userRepository;

	private final MyHomeRepository homeRepository;

	private final MyEventService eventService;

	private final TelegramLinkService telegramLinkService;

	public MyHomeService(UserRepository userRepository, MyHomeRepository homeRepository, MyEventService eventService,
			TelegramLinkService telegramLinkService) {
		this.userRepository = userRepository;
		this.homeRepository = homeRepository;
		this.eventService = eventService;
		this.telegramLinkService = telegramLinkService;
	}

	@Transactional(readOnly = true)
	public MyHomeResponse get(AuthUser resident) {
		if (resident == null || !resident.isResident() || resident.unitId() == null) {
			throw new ApiException(ErrorCode.FORBIDDEN);
		}
		Long unitId = resident.unitId();
		User user = this.userRepository.findWithUnitById(resident.userId())
			.orElseThrow(() -> new ApiException(ErrorCode.NOT_FOUND));
		List<MyEventItem> recentEvents = this.eventService.list(ALL, resident, 0, RECENT_EVENTS).items();
		LatestReview latestReview = this.homeRepository.findLatestReviews(unitId, Limit.of(1))
			.stream()
			.findFirst()
			.map(LatestReview::from)
			.orElse(null);
		long unansweredCount = this.homeRepository.countUnconfirmed(unitId);
		List<MyEventItem> unansweredEvents = unansweredCount == 0 ? List.of()
				: this.eventService.list(UNANSWERED, resident, 0, UNANSWERED_PREVIEW_SIZE).items();
		return new MyHomeResponse(MeResponse.from(user).unit(), unansweredCount,
				recentEvents, latestReview, this.telegramLinkService.status(resident.userId()), unansweredEvents);
	}

}
