package com.villaguard.telegram;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.content;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.method;
import static org.springframework.test.web.client.match.MockRestRequestMatchers.requestTo;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withException;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withStatus;
import static org.springframework.test.web.client.response.MockRestResponseCreators.withSuccess;

import java.net.SocketTimeoutException;
import java.time.Duration;
import java.util.List;

import com.villaguard.config.TelegramProperties;
import com.villaguard.telegram.TelegramApiException.Kind;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

import org.springframework.http.HttpMethod;
import org.springframework.http.HttpStatus;
import org.springframework.http.MediaType;
import org.springframework.test.web.client.MockRestServiceServer;
import org.springframework.web.client.RestClient;

/**
 * Bot API 호출과 실패 분류. 텔레그램 서버 대신 MockRestServiceServer를 쓴다.
 * 분류: 네트워크·시간 초과·5xx·429는 일시적, 400·403은 최종, 401·404는 설정 문제, 409는 polling 충돌.
 */
class TelegramClientTest {

	private static final String TOKEN = "123456:test-only-token-abcdefghij";

	private static final String BASE = "https://api.telegram.org/bot" + TOKEN;

	private MockRestServiceServer server;

	private TelegramClient client;

	@BeforeEach
	void setUp() {
		RestClient.Builder builder = RestClient.builder();
		this.server = MockRestServiceServer.bindTo(builder).build();
		this.client = new TelegramClient(builder,
				new TelegramProperties(TOKEN, "villa_guard_dev_bot", null, "http://localhost:5173", null));
	}

	private static String error(int code, String description) {
		return """
				{"ok":false,"error_code":%d,"description":"%s"}""".formatted(code, description);
	}

	private TelegramApiException sendFails() {
		return catchThrowableOfType(TelegramApiException.class, () -> this.client.sendMessage(42L, "안녕하세요"));
	}

	@Test
	@DisplayName("sendMessage: POST /bot{토큰}/sendMessage, chat_id·text를 JSON으로 보내고 링크 미리보기는 끔")
	void sendMessage() {
		this.server.expect(requestTo(BASE + "/sendMessage"))
			.andExpect(method(HttpMethod.POST))
			.andExpect(content().contentTypeCompatibleWith(MediaType.APPLICATION_JSON))
			.andExpect(content().json("""
					{"chat_id":42,"text":"안녕하세요","link_preview_options":{"is_disabled":true}}"""))
			.andRespond(withSuccess("""
					{"ok":true,"result":{"message_id":7,"chat":{"id":42,"type":"private"},"date":1762300000}}""",
					MediaType.APPLICATION_JSON));

		this.client.sendMessage(42L, "안녕하세요");

		this.server.verify();
	}

	@Test
	@DisplayName("getUpdates: offset·timeout·allowed_updates를 보내고 /start 메시지를 읽는다")
	void getUpdates() {
		this.server.expect(requestTo(BASE + "/getUpdates"))
			.andExpect(method(HttpMethod.POST))
			.andExpect(content().json("""
					{"offset":101,"timeout":25,"allowed_updates":["message"]}"""))
			.andRespond(withSuccess("""
					{"ok":true,"result":[
					  {"update_id":101,"message":{"message_id":5,"date":1762300000,
					    "chat":{"id":42,"type":"private","first_name":"테스트"},
					    "from":{"id":42,"is_bot":false},"text":"/start Ab3dEf9h"}},
					  {"update_id":102,"edited_message":{"message_id":6}}
					]}""", MediaType.APPLICATION_JSON));

		List<TelegramUpdate> updates = this.client.getUpdates(101L, 25);

		assertThat(updates).hasSize(2);
		TelegramUpdate first = updates.get(0);
		assertThat(first.updateId()).isEqualTo(101L);
		assertThat(first.message().chat().id()).isEqualTo(42L);
		assertThat(first.message().chat().type()).isEqualTo("private");
		assertThat(first.message().text()).isEqualTo("/start Ab3dEf9h");
		// message가 아닌 업데이트도 offset을 넘기려고 받아 둔다
		assertThat(updates.get(1).updateId()).isEqualTo(102L);
		assertThat(updates.get(1).message()).isNull();
	}

	@Test
	@DisplayName("getUpdates: 처음(offset 없음)에는 offset을 보내지 않는다")
	void getUpdatesWithoutOffset() {
		this.server.expect(requestTo(BASE + "/getUpdates")).andExpect(content().json("""
				{"timeout":25,"allowed_updates":["message"]}""", true))
			.andRespond(withSuccess("""
					{"ok":true,"result":[]}""", MediaType.APPLICATION_JSON));

		assertThat(this.client.getUpdates(null, 25)).isEmpty();
	}

	@Test
	@DisplayName("403(봇 차단)은 최종 실패. 텔레그램 설명을 담는다")
	void forbiddenIsPermanent() {
		this.server.expect(requestTo(BASE + "/sendMessage"))
			.andRespond(withStatus(HttpStatus.FORBIDDEN).contentType(MediaType.APPLICATION_JSON)
				.body(error(403, "Forbidden: bot was blocked by the user")));

		TelegramApiException e = sendFails();

		assertThat(e.kind()).isEqualTo(Kind.PERMANENT);
		assertThat(e.httpStatus()).isEqualTo(403);
		assertThat(e.getMessage()).contains("bot was blocked by the user");
	}

	@Test
	@DisplayName("400(채팅 없음 등)은 최종 실패")
	void badRequestIsPermanent() {
		this.server.expect(requestTo(BASE + "/sendMessage"))
			.andRespond(withStatus(HttpStatus.BAD_REQUEST).contentType(MediaType.APPLICATION_JSON)
				.body(error(400, "Bad Request: chat not found")));

		assertThat(sendFails().kind()).isEqualTo(Kind.PERMANENT);
	}

	@Test
	@DisplayName("429는 일시적 실패이고 retry_after(초)를 넘겨준다")
	void tooManyRequestsIsTransientWithRetryAfter() {
		this.server.expect(requestTo(BASE + "/sendMessage"))
			.andRespond(withStatus(HttpStatus.TOO_MANY_REQUESTS).contentType(MediaType.APPLICATION_JSON).body("""
					{"ok":false,"error_code":429,"description":"Too Many Requests: retry after 7",
					 "parameters":{"retry_after":7}}"""));

		TelegramApiException e = sendFails();

		assertThat(e.kind()).isEqualTo(Kind.TRANSIENT);
		assertThat(e.httpStatus()).isEqualTo(429);
		assertThat(e.retryAfter()).isEqualTo(Duration.ofSeconds(7));
	}

	@Test
	@DisplayName("5xx는 본문이 JSON이 아니어도 일시적 실패")
	void serverErrorIsTransient() {
		this.server.expect(requestTo(BASE + "/sendMessage"))
			.andRespond(withStatus(HttpStatus.BAD_GATEWAY).contentType(MediaType.TEXT_HTML).body("<html>502</html>"));

		TelegramApiException e = sendFails();

		assertThat(e.kind()).isEqualTo(Kind.TRANSIENT);
		assertThat(e.httpStatus()).isEqualTo(502);
		assertThat(e.retryAfter()).isNull();
	}

	@Test
	@DisplayName("409(다른 곳에서 같은 토큰으로 getUpdates 중)는 충돌")
	void conflict() {
		this.server.expect(requestTo(BASE + "/getUpdates"))
			.andRespond(withStatus(HttpStatus.CONFLICT).contentType(MediaType.APPLICATION_JSON)
				.body(error(409, "Conflict: terminated by other getUpdates request")));

		TelegramApiException e = catchThrowableOfType(TelegramApiException.class,
				() -> this.client.getUpdates(null, 25));

		assertThat(e.kind()).isEqualTo(Kind.CONFLICT);
		assertThat(e.httpStatus()).isEqualTo(409);
	}

	@Test
	@DisplayName("200인데 ok=false면 error_code로 분류한다")
	void okFalseWith200() {
		this.server.expect(requestTo(BASE + "/sendMessage"))
			.andRespond(withSuccess(error(400, "Bad Request: message text is empty"), MediaType.APPLICATION_JSON));

		TelegramApiException e = sendFails();

		assertThat(e.kind()).isEqualTo(Kind.PERMANENT);
		assertThat(e.httpStatus()).isEqualTo(400);
	}

	@Test
	@DisplayName("네트워크 오류·시간 초과는 일시적 실패이고, 메시지·원인 어디에도 토큰(요청 URL)이 없다")
	void networkErrorHidesToken() {
		this.server.expect(requestTo(BASE + "/sendMessage"))
			.andRespond(withException(new SocketTimeoutException("Read timed out")));

		TelegramApiException e = sendFails();

		assertThat(e.kind()).isEqualTo(Kind.TRANSIENT);
		assertThat(e.httpStatus()).isNull();
		assertThat(e.getMessage()).contains("SocketTimeoutException").doesNotContain(TOKEN);
		// RestClient 예외 메시지에는 토큰이 든 URL이 들어 있어서 원인으로 붙이지 않는다
		assertThat(e.getCause()).isNull();
		assertThat(e.toString()).doesNotContain(TOKEN);
	}

	@Test
	@DisplayName("401(토큰이 틀림)은 그 알림 문제가 아니라 설정 문제")
	void unauthorizedIsConfig() {
		this.server.expect(requestTo(BASE + "/sendMessage"))
			.andRespond(withStatus(HttpStatus.UNAUTHORIZED).contentType(MediaType.APPLICATION_JSON)
				.body(error(401, "Unauthorized")));

		TelegramApiException e = sendFails();

		assertThat(e.kind()).isEqualTo(Kind.CONFIG);
		assertThat(e.httpStatus()).isEqualTo(401);
	}

	@Test
	@DisplayName("404(토큰 형식이 틀려 봇 주소가 없음)도 설정 문제. polling도 같음")
	void notFoundIsConfig() {
		this.server.expect(requestTo(BASE + "/getUpdates"))
			.andRespond(withStatus(HttpStatus.NOT_FOUND).contentType(MediaType.APPLICATION_JSON)
				.body(error(404, "Not Found")));

		TelegramApiException e = catchThrowableOfType(TelegramApiException.class,
				() -> this.client.getUpdates(null, 25));

		assertThat(e.kind()).isEqualTo(Kind.CONFIG);
		assertThat(e.httpStatus()).isEqualTo(404);
	}

	@Test
	@DisplayName("텔레그램 설명에 토큰이 섞여 와도 지우고 담는다")
	void descriptionTokenMasked() {
		this.server.expect(requestTo(BASE + "/sendMessage"))
			.andRespond(withStatus(HttpStatus.UNAUTHORIZED).contentType(MediaType.APPLICATION_JSON)
				.body(error(401, "Unauthorized: " + TOKEN)));

		TelegramApiException e = sendFails();

		assertThat(e.kind()).isEqualTo(Kind.CONFIG);
		assertThat(e.getMessage()).doesNotContain(TOKEN).contains("Unauthorized");
	}

}
