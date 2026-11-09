package com.villaguard.support;

import com.villaguard.common.time.KstTime;
import org.testcontainers.mysql.MySQLContainer;
import org.testcontainers.utility.DockerImageName;

import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.test.context.ActiveProfiles;
import org.springframework.test.context.DynamicPropertyRegistry;
import org.springframework.test.context.DynamicPropertySource;

/**
 * DB 테스트 공통 설정 (BE-7).
 * 실제 MySQL 8.4 컨테이너를 띄우고 앱 전체를 올려 Flyway가 스키마(V1)·기본 시드(V1.1)·샘플 시드(V1.2)·
 * 시연 영역(V1.3, cam-01 영역을 시연 영상에 맞춤)을 적용하게 한다.
 * H2는 schema.sql의 REGEXP_LIKE·JSON·CHECK 때문에 쓰지 않는다 (tables.md 1.1 A6).
 *
 * <p>
 * 하위 테스트 클래스에는 {@code @Testcontainers(disabledWithoutDocker = true)}를 붙인다.
 * Docker가 꺼져 있으면 DB 테스트만 건너뛰고(skipped) 나머지 테스트는 그대로 돈다.
 *
 * <p>
 * 컨테이너는 처음 쓰일 때 한 번만 띄우고 테스트 클래스끼리 같이 쓴다.
 * 클래스마다 다시 띄우면 Spring이 캐시한 컨텍스트가 꺼진 컨테이너를 가리키게 되기 때문이다.
 * 테스트가 끝나면 Testcontainers(Ryuk)가 컨테이너를 정리한다.
 *
 * <p>
 * {@code @SpringBootTest}는 {@code main()}을 거치지 않으므로, main과 같은 {@link KstTime#useAsJvmDefault()}를 여기서도
 * 불러 배포와 같은 조건(JVM 기본 시간대 Asia/Seoul)에서 돌게 한다. 노트북이 어떤 시간대든 결과가 같다.
 */
@SpringBootTest
@ActiveProfiles({ "test", "dbtest" })
public abstract class MySqlTestSupport {

	static {
		KstTime.useAsJvmDefault();
	}

	/** 시드 계정 공통 비밀번호 (db/seed-base/V1_1__seed_base.sql) */
	protected static final String SEED_PASSWORD = "villa1234!";

	/** 로컬 docker-compose.yml과 같은 이미지·DB 이름. JDBC 시간대 옵션도 application-local.yml과 같게 둔다 */
	private static final MySQLContainer MYSQL = new MySQLContainer(DockerImageName.parse("mysql:8.4"))
		.withDatabaseName("villa_guard")
		.withUsername("villa")
		.withPassword("villa")
		.withUrlParam("connectionTimeZone", "Asia/Seoul")
		.withUrlParam("forceConnectionTimeZoneToSession", "true")
		.withUrlParam("characterEncoding", "UTF-8");

	@DynamicPropertySource
	static void mysqlProperties(DynamicPropertyRegistry registry) {
		// 이미 떠 있으면 아무것도 하지 않음
		MYSQL.start();
		registry.add("spring.datasource.url", MYSQL::getJdbcUrl);
		registry.add("spring.datasource.username", MYSQL::getUsername);
		registry.add("spring.datasource.password", MYSQL::getPassword);
	}

}
