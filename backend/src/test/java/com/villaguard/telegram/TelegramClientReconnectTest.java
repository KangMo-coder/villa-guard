package com.villaguard.telegram;

import static org.assertj.core.api.Assertions.assertThat;
import static org.assertj.core.api.Assertions.catchThrowableOfType;

import java.io.BufferedInputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.nio.charset.StandardCharsets;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CompletableFuture;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.function.BiFunction;

import com.villaguard.config.TelegramProperties;
import com.villaguard.telegram.TelegramApiException.Kind;
import org.junit.jupiter.api.AfterEach;
import org.junit.jupiter.api.DisplayName;
import org.junit.jupiter.api.Test;

/**
 * 연결이 응답 없이 끊겼을 때의 복구. TelegramConfig가 만드는 실제 클라이언트(JDK HttpClient)를 로컬 가짜 서버에 붙인다.
 * 가짜 서버는 연결 번호·Bot API 메서드에 따라 응답하거나, 요청을 받고 응답 없이 연결만 붙잡는다(끊긴 경로처럼).
 * 시간 제한은 테스트에서 짧게 준다(발송 1초, polling 3초).
 */
class TelegramClientReconnectTest {

	private static final String TOKEN = "123456:test-only-token-abcdefghij";

	private static final Duration SEND_TIMEOUT = Duration.ofSeconds(1);

	private static final Duration POLL_READ_TIMEOUT = Duration.ofSeconds(3);

	private FakeBotApi server;

	@AfterEach
	void tearDown() throws IOException {
		if (this.server != null) {
			this.server.close();
		}
	}

	private TelegramClient client() {
		return TelegramConfig.create(
				new TelegramProperties(TOKEN, "villa_guard_dev_bot", null, "http://localhost:5173", this.server.baseUrl()),
				SEND_TIMEOUT, POLL_READ_TIMEOUT);
	}

	@Test
	@DisplayName("sendMessage가 응답 없이 시간 초과되면 그 연결을 버리고, 다음 발송은 새 연결로 바로 성공한다")
	void sendRecoversOnNewConnection() throws IOException {
		this.server = new FakeBotApi(Duration.ZERO,
				(connection, method) -> (connection == 1) ? FakeBotApi.Reply.HANG : FakeBotApi.Reply.OK);
		TelegramClient client = client();

		TelegramApiException e = catchThrowableOfType(TelegramApiException.class, () -> client.sendMessage(42L, "첫 알림"));
		assertThat(e.kind()).isEqualTo(Kind.TRANSIENT);
		assertThat(e.getMessage()).contains("HttpTimeoutException").doesNotContain(TOKEN);

		client.sendMessage(42L, "다음 알림");

		assertThat(this.server.connections()).isEqualTo(2);
	}

	@Test
	@DisplayName("polling 연결이 응답 없이 막혀 있어도 발송은 다른 연결로 바로 성공한다")
	void sendNotBlockedByPolling() throws Exception {
		this.server = new FakeBotApi(Duration.ZERO,
				(connection, method) -> "getUpdates".equals(method) ? FakeBotApi.Reply.HANG : FakeBotApi.Reply.OK);
		TelegramClient client = client();
		CompletableFuture<Void> polling = CompletableFuture.runAsync(() -> {
			try {
				client.getUpdates(null, 25);
			}
			catch (TelegramApiException ignored) {
				// 3초 뒤 시간 초과. 이 테스트에서는 결과를 보지 않는다
			}
		});
		assertThat(this.server.awaitGetUpdates()).isTrue();

		client.sendMessage(42L, "알림");

		assertThat(this.server.connections()).isEqualTo(2);
		polling.get(10, TimeUnit.SECONDS);
	}

	@Test
	@DisplayName("발송과 polling은 시간 제한이 따로다: 1.5초 걸리는 응답이 발송(1초)은 시간 초과, polling(3초)은 성공")
	void separateTimeouts() throws IOException {
		this.server = new FakeBotApi(Duration.ofMillis(1500), (connection, method) -> FakeBotApi.Reply.OK);
		TelegramClient client = client();

		TelegramApiException e = catchThrowableOfType(TelegramApiException.class, () -> client.sendMessage(42L, "알림"));
		assertThat(e.kind()).isEqualTo(Kind.TRANSIENT);
		assertThat(e.getMessage()).contains("HttpTimeoutException");

		assertThat(client.getUpdates(null, 1)).isEmpty();
	}

	/**
	 * 텔레그램 대신 쓰는 아주 작은 HTTP/1.1 서버. 연결마다 스레드 하나로 요청을 읽고 plan에 따라 응답한다.
	 */
	static final class FakeBotApi implements AutoCloseable {

		enum Reply {

			/** delay만큼 기다린 뒤 ok=true로 응답 */
			OK,
			/** 응답 없이 연결만 붙잡는다. 클라이언트가 연결을 닫으면 끝난다 */
			HANG

		}

		private final ServerSocket serverSocket;

		private final Duration delay;

		/** (연결 번호(1부터), Bot API 메서드 이름) → 응답 방식 */
		private final BiFunction<Integer, String, Reply> plan;

		private final AtomicInteger connections = new AtomicInteger();

		private final List<Socket> sockets = new CopyOnWriteArrayList<>();

		private final CountDownLatch getUpdatesReceived = new CountDownLatch(1);

		FakeBotApi(Duration delay, BiFunction<Integer, String, Reply> plan) throws IOException {
			this.serverSocket = new ServerSocket(0, 50, InetAddress.getLoopbackAddress());
			this.delay = delay;
			this.plan = plan;
			Thread acceptor = new Thread(this::acceptLoop, "fake-bot-api");
			acceptor.setDaemon(true);
			acceptor.start();
		}

		String baseUrl() {
			return "http://" + this.serverSocket.getInetAddress().getHostAddress() + ":" + this.serverSocket.getLocalPort();
		}

		/** 지금까지 받은 TCP 연결 수 */
		int connections() {
			return this.connections.get();
		}

		boolean awaitGetUpdates() throws InterruptedException {
			return this.getUpdatesReceived.await(5, TimeUnit.SECONDS);
		}

		private void acceptLoop() {
			while (!this.serverSocket.isClosed()) {
				try {
					Socket socket = this.serverSocket.accept();
					int connection = this.connections.incrementAndGet();
					this.sockets.add(socket);
					Thread worker = new Thread(() -> serve(socket, connection), "fake-bot-api-" + connection);
					worker.setDaemon(true);
					worker.start();
				}
				catch (IOException e) {
					return;
				}
			}
		}

		private void serve(Socket socket, int connection) {
			try (socket) {
				InputStream in = new BufferedInputStream(socket.getInputStream());
				OutputStream out = socket.getOutputStream();
				while (true) {
					String method = readRequest(in);
					if (method == null) {
						return;
					}
					if ("getUpdates".equals(method)) {
						this.getUpdatesReceived.countDown();
					}
					if (this.plan.apply(connection, method) == Reply.HANG) {
						while (in.read() != -1) {
							// 클라이언트가 닫을 때까지 읽기만 한다
						}
						return;
					}
					Thread.sleep(this.delay);
					String body = "getUpdates".equals(method) ? "{\"ok\":true,\"result\":[]}"
							: "{\"ok\":true,\"result\":{\"message_id\":1}}";
					byte[] bytes = body.getBytes(StandardCharsets.UTF_8);
					out.write(("HTTP/1.1 200 OK\r\nContent-Type: application/json\r\nContent-Length: " + bytes.length
							+ "\r\n\r\n").getBytes(StandardCharsets.US_ASCII));
					out.write(bytes);
					out.flush();
				}
			}
			catch (IOException | InterruptedException e) {
				// 클라이언트가 연결을 닫음
			}
		}

		/** 요청 하나를 읽고 Bot API 메서드 이름(경로 마지막 부분)을 돌려준다. 연결이 닫혔으면 null */
		private static String readRequest(InputStream in) throws IOException {
			String requestLine = readLine(in);
			if (requestLine == null || requestLine.isEmpty()) {
				return null;
			}
			int length = 0;
			boolean chunked = false;
			String line;
			while ((line = readLine(in)) != null && !line.isEmpty()) {
				int colon = line.indexOf(':');
				if (colon <= 0) {
					continue;
				}
				String name = line.substring(0, colon).trim();
				String value = line.substring(colon + 1).trim();
				if (name.equalsIgnoreCase("Content-Length")) {
					length = Integer.parseInt(value);
				}
				else if (name.equalsIgnoreCase("Transfer-Encoding") && value.equalsIgnoreCase("chunked")) {
					chunked = true;
				}
			}
			if (chunked) {
				readChunked(in);
			}
			else {
				in.readNBytes(length);
			}
			String path = requestLine.split(" ")[1];
			return path.substring(path.lastIndexOf('/') + 1);
		}

		private static void readChunked(InputStream in) throws IOException {
			while (true) {
				String sizeLine = readLine(in);
				if (sizeLine == null) {
					return;
				}
				int size = Integer.parseInt(sizeLine.split(";")[0].trim(), 16);
				if (size == 0) {
					// 끝 표시 뒤 빈 줄(트레일러 없음)
					readLine(in);
					return;
				}
				in.readNBytes(size);
				readLine(in);
			}
		}

		private static String readLine(InputStream in) throws IOException {
			StringBuilder line = new StringBuilder();
			int c;
			while ((c = in.read()) != -1) {
				if (c == '\n') {
					return line.toString();
				}
				if (c != '\r') {
					line.append((char) c);
				}
			}
			return line.isEmpty() ? null : line.toString();
		}

		@Override
		public void close() throws IOException {
			this.serverSocket.close();
			for (Socket socket : this.sockets) {
				socket.close();
			}
		}

	}

}
