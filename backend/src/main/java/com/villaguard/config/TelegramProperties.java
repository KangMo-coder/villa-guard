package com.villaguard.config;

import org.springframework.boot.context.properties.ConfigurationProperties;

/**
 * 텔레그램 봇 설정 (app.telegram.*, D-01, D-10). 값은 모두 환경 변수로만 받고 레포에 넣지 않는다.
 * <p>
 * 토큰이나 봇 이름 중 하나라도 비어 있으면 텔레그램 꺼짐으로 본다. 꺼져 있으면 polling·발송 작업자를 만들지 않고
 * 연결 시작(POST /api/me/telegram)은 503이다. 앱은 정상 기동한다(테스트·다른 팀원 로컬).
 * <p>
 * 개발용 봇과 시연용 봇은 토큰이 다르다. 같은 토큰으로 두 곳에서 polling하면 텔레그램이 한쪽에 409를 준다.
 *
 * @param botToken Bot API 토큰 (TELEGRAM_BOT_TOKEN). 로그·응답·DB에 남기지 않는다
 * @param botUsername 봇 사용자 이름, @ 없이 (TELEGRAM_BOT_USERNAME). 딥링크 https://t.me/{봇 이름}?start={코드}에 쓴다
 * @param operatorChatId 운영자 알림 수신처 (TELEGRAM_OPERATOR_CHAT_ID). 화면 없이 설정값(D-10). 없으면 운영자 알림을 만들지 않는다
 * @param frontUrl 주민 웹 주소 (FRONT_URL). 알림 링크 {FRONT_URL}/events/{event_id} (contracts 5장). 끝의 /는 뺀다
 * @param apiBaseUrl Bot API 주소. 기본 https://api.telegram.org (테스트에서만 바꾼다)
 */
@ConfigurationProperties("app.telegram")
public record TelegramProperties(String botToken, String botUsername, Long operatorChatId, String frontUrl,
		String apiBaseUrl) {

	private static final String DEFAULT_API_BASE_URL = "https://api.telegram.org";

	public TelegramProperties {
		botToken = blankToNull(botToken);
		botUsername = blankToNull(botUsername);
		frontUrl = withoutTrailingSlash(blankToNull(frontUrl));
		apiBaseUrl = withoutTrailingSlash((blankToNull(apiBaseUrl) != null) ? apiBaseUrl.strip() : DEFAULT_API_BASE_URL);
		if (botToken != null && botUsername != null && frontUrl == null) {
			throw new IllegalStateException("텔레그램을 켜려면 app.telegram.front-url(FRONT_URL)이 필요합니다 (알림 링크)");
		}
	}

	/** 토큰과 봇 이름이 모두 있으면 켜짐 */
	public boolean enabled() {
		return this.botToken != null && this.botUsername != null;
	}

	/** 토큰·운영자 chat_id는 빼고 보여 준다 (설정 객체가 로그에 찍혀도 새지 않게) */
	@Override
	public String toString() {
		return "TelegramProperties[enabled=" + enabled() + ", botUsername=" + this.botUsername + ", operatorChatId="
				+ ((this.operatorChatId != null) ? "(설정됨)" : null) + ", frontUrl=" + this.frontUrl + ", apiBaseUrl="
				+ this.apiBaseUrl + "]";
	}

	private static String blankToNull(String value) {
		return (value == null || value.isBlank()) ? null : value.strip();
	}

	private static String withoutTrailingSlash(String value) {
		if (value == null) {
			return null;
		}
		String result = value;
		while (result.endsWith("/")) {
			result = result.substring(0, result.length() - 1);
		}
		return result;
	}

}
