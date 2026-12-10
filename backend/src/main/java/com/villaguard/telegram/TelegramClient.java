package com.villaguard.telegram;

import java.time.Duration;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;

import com.villaguard.config.TelegramProperties;
import com.villaguard.telegram.TelegramApiException.Kind;

import org.springframework.core.NestedExceptionUtils;
import org.springframework.core.ParameterizedTypeReference;
import org.springframework.http.MediaType;
import org.springframework.web.client.RestClient;
import org.springframework.web.client.RestClientException;

/**
 * Telegram Bot API 클라이언트 (D-01). 알림 발송과 계정 연결(long polling)이 같이 쓴다.
 * 발송과 polling은 연결 풀과 시간 제한이 다른 RestClient를 따로 쓴다(TelegramConfig).
 * 새 라이브러리 없이 Spring RestClient로 부른다. 텔레그램이 꺼져 있으면 빈을 만들지 않는다(TelegramConfig).
 * <p>
 * 실패는 {@link TelegramApiException}으로 바꿔 던진다. 메시지에 토큰이 들어가지 않게 하고, 이 클래스는 로그를 남기지 않는다.
 * 네트워크·시간 초과·5xx·429는 일시적, 400·403은 최종, 401·404는 설정 문제, 409는 polling 충돌.
 * 그 밖의 4xx는 그 알림만의 문제로 보고 최종 실패로 둔다.
 */
public class TelegramClient {

	private static final ParameterizedTypeReference<TelegramResponse<Object>> ANY_RESULT = new ParameterizedTypeReference<>() {
	};

	private static final ParameterizedTypeReference<TelegramResponse<List<TelegramUpdate>>> UPDATES = new ParameterizedTypeReference<>() {
	};

	private static final String MASK = "***";

	/** sendMessage용 (발송 시간 제한) */
	private final RestClient sendClient;

	/** getUpdates용 (long polling 읽기 시간 제한) */
	private final RestClient pollClient;

	private final String token;

	/**
	 * 발송과 polling이 같은 빌더를 쓴다 (테스트에서 MockRestServiceServer에 묶은 빌더 하나로 부를 때).
	 */
	public TelegramClient(RestClient.Builder builder, TelegramProperties properties) {
		this(builder, builder, properties);
	}

	/**
	 * @param sendBuilder 발송용 빌더 (TelegramConfig: 발송 시간 제한, 따로 만든 HttpClient)
	 * @param pollBuilder polling용 빌더 (TelegramConfig: long polling 읽기 시간 제한, 따로 만든 HttpClient)
	 */
	public TelegramClient(RestClient.Builder sendBuilder, RestClient.Builder pollBuilder, TelegramProperties properties) {
		this.token = properties.botToken();
		String baseUrl = properties.apiBaseUrl() + "/bot" + this.token;
		this.sendClient = sendBuilder.baseUrl(baseUrl).build();
		this.pollClient = pollBuilder.baseUrl(baseUrl).build();
	}

	/**
	 * 글자 메시지를 보낸다. 링크 미리보기는 끈다 (주민 웹 미리보기가 알림 아래에 크게 붙지 않게).
	 * 성공하면 텔레그램이 접수한 것이다.
	 */
	public void sendMessage(long chatId, String text) {
		Map<String, Object> body = new LinkedHashMap<>();
		body.put("chat_id", chatId);
		body.put("text", text);
		body.put("link_preview_options", Map.of("is_disabled", true));
		call(this.sendClient, "sendMessage", body, ANY_RESULT);
	}

	/**
	 * 새 메시지를 가져온다(long polling). 새 메시지가 없으면 timeoutSeconds 동안 기다렸다가 빈 목록을 돌려준다.
	 * offset을 넘기면 그보다 앞의 업데이트는 확인된 것으로 처리되어 다시 오지 않는다.
	 *
	 * @param offset 마지막으로 처리한 update_id + 1. 처음이면 null
	 * @param timeoutSeconds 텔레그램 쪽 대기 시간. polling 읽기 시간 제한(TelegramConfig.POLL_READ_TIMEOUT)보다 짧아야 한다
	 */
	public List<TelegramUpdate> getUpdates(Long offset, int timeoutSeconds) {
		Map<String, Object> body = new LinkedHashMap<>();
		if (offset != null) {
			body.put("offset", offset);
		}
		body.put("timeout", timeoutSeconds);
		body.put("allowed_updates", List.of("message"));
		List<TelegramUpdate> updates = call(this.pollClient, "getUpdates", body, UPDATES);
		return (updates != null) ? updates : List.of();
	}

	private <T> T call(RestClient restClient, String method, Map<String, Object> body,
			ParameterizedTypeReference<TelegramResponse<T>> type) {
		try {
			return restClient.post()
				.uri("/" + method)
				.contentType(MediaType.APPLICATION_JSON)
				.body(body)
				.exchange((request, response) -> {
					int status = response.getStatusCode().value();
					TelegramResponse<T> parsed;
					try {
						parsed = response.bodyTo(type);
					}
					catch (RuntimeException e) {
						// 5xx 프록시 HTML 등 JSON이 아닌 본문
						parsed = null;
					}
					if (response.getStatusCode().is2xxSuccessful() && parsed != null && parsed.ok()) {
						return parsed.result();
					}
					throw toException(method, status, parsed);
				});
		}
		catch (TelegramApiException e) {
			throw e;
		}
		catch (RestClientException e) {
			// 메시지에 토큰이 든 URL이 있어서 예외 이름만 남긴다
			String cause = NestedExceptionUtils.getMostSpecificCause(e).getClass().getSimpleName();
			throw new TelegramApiException(Kind.TRANSIENT, null, null,
					"텔레그램 " + method + " 실패 (네트워크): " + cause);
		}
	}

	private TelegramApiException toException(String method, int status, TelegramResponse<?> parsed) {
		if (parsed == null && status >= 200 && status < 300) {
			return new TelegramApiException(Kind.TRANSIENT, status, null,
					"텔레그램 " + method + " 실패 (" + status + "): 응답을 읽을 수 없음");
		}
		int code = (parsed != null && parsed.errorCode() != null) ? parsed.errorCode() : status;
		String description = (parsed != null && parsed.description() != null) ? mask(parsed.description())
				: "HTTP " + status;
		Duration retryAfter = (parsed != null && parsed.parameters() != null
				&& parsed.parameters().retryAfter() != null) ? Duration.ofSeconds(parsed.parameters().retryAfter())
						: null;
		return new TelegramApiException(kindOf(code), code, retryAfter,
				"텔레그램 " + method + " 실패 (" + code + "): " + description);
	}

	private static Kind kindOf(int code) {
		if (code == 429 || code >= 500) {
			return Kind.TRANSIENT;
		}
		if (code == 401 || code == 404) {
			// 토큰이 틀림. 알림 하나의 문제가 아니라 봇 설정 문제
			return Kind.CONFIG;
		}
		if (code == 409) {
			return Kind.CONFLICT;
		}
		return Kind.PERMANENT;
	}

	private String mask(String text) {
		return (this.token != null) ? text.replace(this.token, MASK) : text;
	}

}
