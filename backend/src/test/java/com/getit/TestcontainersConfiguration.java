package com.getit;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicInteger;
import org.flywaydb.core.Flyway;
import org.springframework.boot.amqp.autoconfigure.RabbitConnectionDetails;
import org.springframework.boot.jdbc.autoconfigure.JdbcConnectionDetails;
import org.springframework.boot.test.context.TestConfiguration;
import org.springframework.context.annotation.Bean;
import org.testcontainers.lifecycle.Startables;
import org.testcontainers.mysql.MySQLContainer;
import org.testcontainers.rabbitmq.RabbitMQContainer;
import org.testcontainers.utility.DockerImageName;

/**
 * 테스트 전체가 공유하는 MySQL 서버 하나 + 스프링 컨텍스트마다 별도 DATABASE.
 * 정본은 backend-spring-convention.md §8이다.
 *
 * <p><b>왜 서버를 공유하는가.</b> 테스트 클래스마다 {@code @MockitoBean} 조합이 달라 컨텍스트가 별개로
 * 만들어지고, 컨텍스트 캐시는 이전 것을 살려 둔다. 컨테이너를 {@code @Bean}으로 두면 컨텍스트마다
 * 하나씩 붙어 누적된다 — 실측 23개. InnoDB 인스턴스마다 AIO 컨텍스트를 예약하므로 Docker VM의
 * {@code fs.aio-max-nr}(기본 65,536)가 차고, 그 뒤에 뜨는 컨테이너는 전부 {@code io_setup() EAGAIN}으로
 * InnoDB 초기화에 실패한다. 스위트가 한 클래스도 완료하지 못한 채 실패한 컨테이너만 쌓인 전례가 있다.
 *
 * <p><b>왜 DATABASE는 나누는가.</b> 서버 하나에 스키마까지 하나로 합치면 깨진다. 각 테스트 클래스의
 * {@code DELETE FROM} 정리는 <b>자기가 쓰는 테이블만</b> 지우므로 다른 클래스가 남긴 행은 못 치운다.
 * 실측: {@code PerformanceCatalogApiTest}의 {@code DELETE FROM performance}가 {@code AgentApiTest}가
 * 남긴 {@code agent} 행의 {@code fk_agent_performance}에 걸려 126개가 실패했다. 컨텍스트마다 DATABASE를
 * 주면 기존 정리 스크립트를 하나도 고치지 않고 격리가 유지된다. 같은 컨텍스트를 쓰는 클래스끼리는 여전히
 * DATABASE를 공유하므로 테스트마다 {@link TestDatabaseResetListener}가 테이블 전체를 비운다.
 *
 * <p><b>왜 컨테이너를 빈으로 두지 않는가.</b> 공유 인스턴스를 {@code @ServiceConnection} 빈으로 두면 컨텍스트 하나가
 * 닫힐 때 스프링이 그것을 멈춰 남은 컨텍스트를 깨뜨린다. Boot는 reuse로 표시된 컨테이너만 파괴에서
 * 제외하는데({@code TestcontainersLifecycleBeanPostProcessor#isReusedContainer}), 라이프사이클을
 * {@code withReuse}의 부작용에 기대면 JVM 사이에 더러운 DB가 재사용될 수도 있다. 그래서 컨테이너를
 * 스프링에서 빼고 접속 정보만 넘긴다. 회수는 Ryuk이 JVM 종료 시에 한다.
 */
@TestConfiguration(proxyBeanMethods = false)
public class TestcontainersConfiguration {

	/** DATABASE를 만들려면 root가 필요하다. username이 root면 컨테이너가 별도 유저를 만들지 않는다. */
	private static final MySQLContainer MYSQL =
			new MySQLContainer(DockerImageName.parse("mysql:8.4"))
					.withUsername("root")
					// 데이터 파일을 메모리(tmpfs)에 두고 커밋마다 디스크 동기화를 하지 않는다. 엔진은 그대로 MySQL이다
					// (H2 대체 금지와 무관). 컨텍스트마다 DATABASE를 만드는 DDL이 빨라진다 — 원본 복사를 넣기 전
					// 로컬 전체 실행 292초→275초, Flyway 합 78초→63초(2026-12-18). 컨테이너는 테스트 뒤 버린다.
					.withTmpFs(Map.of("/var/lib/mysql", "rw"))
					// 컨텍스트마다 Hikari 풀이 붙는다. 서버는 하나이므로 기본 151로는 모자라
					// 컨텍스트 로딩이 "Too many connections"로 깨진다.
					.withCommand("--max-connections=500", "--innodb-flush-log-at-trx-commit=0", "--skip-log-bin");

	/** MySQL과 같은 이유로 정적 공유다. 알림 큐 토폴로지 테스트와 릴레이 테스트가 쓴다(설계 §4.2). */
	private static final RabbitMQContainer RABBIT =
			new RabbitMQContainer(DockerImageName.parse("rabbitmq:4.3-management-alpine"));

	private static final AtomicInteger CONTEXTS = new AtomicInteger();

	/**
	 * 마이그레이션을 JVM마다 한 번만 적용해 두는 원본 DATABASE. 컨텍스트마다 이 구조와 행을 복사한다.
	 *
	 * <p><b>왜.</b> 컨텍스트마다 빈 DATABASE에 Flyway 마이그레이션 41개를 다시 적용하면 컨텍스트 기동 시간의
	 * 절반 가까이가 거기에 든다(2026-12-18 실측: macOS 회당 2.0초, 홈서버 6.6초). 최종 구조를 {@code SHOW
	 * CREATE TABLE}로 한 번에 만들면 ALTER로 테이블을 다시 짓는 중간 단계가 없다. {@code flyway_schema_history}도
	 * 복사하므로 컨텍스트가 뜰 때 앱의 Flyway는 검증만 하고 넘어간다(체크섬이 맞지 않으면 그대로 실패한다).
	 */
	private static final String TEMPLATE = "getit_test_template";

	private static List<String> templateTables;

	private static List<String> templateCopies;

	// 둘을 동시에 띄운다. 차례로 띄우면 CI에서 MySQL(받기 10.2초 + 생성·기동 13.9초) 뒤에 RabbitMQ(받기 3.3초 +
	// 기동 4.9초)가 줄을 섰다(2026-12-18 PR #16 로그). 백엔드 CI 잡마다 이 시간을 낸다. 이미지는 CI가 잡 시작 때
	// 미리 받아 둔다(.github/workflows/ci.yml) — 그 단계가 이 파일의 DockerImageName.parse 문자열을 읽는다.
	static {
		Startables.deepStart(MYSQL, RABBIT).join();
	}

	/**
	 * 프로퍼티가 아니라 빈으로 준다. {@code @ServiceConnection}이 만드는 것도 이 타입이고, 빈이라
	 * 프로퍼티 소스 순서에 걸리지 않는다. {@code DynamicPropertyRegistrar}로 넘겼을 때는 자체
	 * {@code @DynamicPropertySource}를 가진 클래스({@code ChatApiTest})에서 적용되지 않아 그 컨텍스트가
	 * application.yml의 기본값을 따라 <b>개발 DB</b>에 붙었다.
	 *
	 * <p>Hikari 풀 크기는 건드리지 않는다. 컨텍스트 23개 × 기본 10 = 230으로 {@code max-connections=500}
	 * 안에 들어오고, 풀을 조이면 동시성 테스트({@code OfferConcurrencyTest})가 커넥션을 못 얻어 깨진다.
	 */
	@Bean
	JdbcConnectionDetails jdbcConnectionDetails() {
		// 이 메서드는 컨텍스트마다 한 번 실행된다. 그래서 DATABASE도 컨텍스트마다 하나다.
		String database = "getit_test_" + CONTEXTS.incrementAndGet();
		createDatabase(database);
		copyTemplate(database);
		String url = jdbcUrl(database);
		return new JdbcConnectionDetails() {
			@Override
			public String getJdbcUrl() {
				return url;
			}

			@Override
			public String getUsername() {
				return MYSQL.getUsername();
			}

			@Override
			public String getPassword() {
				return MYSQL.getPassword();
			}
		};
	}

	@Bean
	TestDatabase testDatabase(javax.sql.DataSource dataSource) {
		return new TestDatabase(dataSource);
	}

	/** 접속 정보를 빈으로 준다. MySQL과 같은 이유다. */
	@Bean
	RabbitConnectionDetails rabbitConnectionDetails() {
		return new RabbitConnectionDetails() {
			@Override
			public String getUsername() {
				return RABBIT.getAdminUsername();
			}

			@Override
			public String getPassword() {
				return RABBIT.getAdminPassword();
			}

			@Override
			public String getVirtualHost() {
				return null;
			}

			@Override
			public java.util.List<Address> getAddresses() {
				return java.util.List.of(new Address(RABBIT.getHost(), RABBIT.getAmqpPort()));
			}
		};
	}

	/**
	 * 공유 브로커 컨테이너 안에서 {@code rabbitmqctl}을 실행한다. 장애 주입 테스트가 {@code stop_app}·
	 * {@code start_app}으로 브로커를 껐다 켜는 데 쓴다. 끈 테스트는 반드시 {@code start_app}으로 되돌려야 한다.
	 */
	public static void rabbitCtl(String... args) {
		String[] command = new String[args.length + 1];
		command[0] = "rabbitmqctl";
		System.arraycopy(args, 0, command, 1, args.length);
		try {
			var result = RABBIT.execInContainer(command);
			if (result.getExitCode() != 0) {
				throw new IllegalStateException("rabbitmqctl " + String.join(" ", args) + " 실패: "
						+ result.getStderr() + result.getStdout());
			}
		} catch (java.io.IOException e) {
			throw new IllegalStateException("rabbitmqctl 실행 실패", e);
		} catch (InterruptedException e) {
			Thread.currentThread().interrupt();
			throw new IllegalStateException("rabbitmqctl 실행이 중단됐다", e);
		}
	}

	/** 관리 API 주소. 큐 인자 검증용이다. */
	public static String rabbitManagementUrl() {
		return "http://" + RABBIT.getHost() + ":" + RABBIT.getHttpPort();
	}

	/**
	 * 쿼리 파라미터는 application.yml의 운영 URL과 같게 맞춘다. {@code serverTimezone}이 빠지면 커넥터가
	 * 커넥션 시간대를 JVM 기본값(KST)으로 잡아 테스트만 9시간 어긋난다({@link com.getit.common.time.Utc}).
	 */
	private static String jdbcUrl(String database) {
		return "jdbc:mysql://" + MYSQL.getHost() + ":" + MYSQL.getMappedPort(MySQLContainer.MYSQL_PORT)
				+ "/" + database + "?characterEncoding=UTF-8&serverTimezone=UTC&rewriteBatchedStatements=true";
	}

	private static void createDatabase(String database) {
		try (Connection connection = DriverManager.getConnection(
						MYSQL.getJdbcUrl(), MYSQL.getUsername(), MYSQL.getPassword());
				Statement statement = connection.createStatement()) {
			statement.execute("CREATE DATABASE IF NOT EXISTS `" + database
					+ "` CHARACTER SET utf8mb4 COLLATE utf8mb4_0900_ai_ci");
		} catch (SQLException e) {
			throw new IllegalStateException("테스트 데이터베이스 " + database + " 생성 실패", e);
		}
	}

	/**
	 * 원본의 테이블 구조와 행을 database에 복사한다. 외래 키 검사를 끄고 만들므로 테이블 순서는 상관없다.
	 * 행은 마이그레이션이 넣은 것(시드·{@code flyway_schema_history})뿐이다.
	 */
	private static void copyTemplate(String database) {
		prepareTemplate();
		try (Connection connection = DriverManager.getConnection(
						jdbcUrl(database), MYSQL.getUsername(), MYSQL.getPassword());
				Statement statement = connection.createStatement()) {
			statement.execute("SET FOREIGN_KEY_CHECKS = 0");
			for (String ddl : templateTables) {
				statement.execute(ddl);
			}
			for (String copy : templateCopies) {
				statement.execute(copy);
			}
		} catch (SQLException e) {
			throw new IllegalStateException("테스트 데이터베이스 " + database + "에 원본 복사 실패", e);
		}
	}

	private static synchronized void prepareTemplate() {
		if (templateTables != null) {
			return;
		}
		createDatabase(TEMPLATE);
		// 설정은 application.yml의 spring.flyway와 같다(빈 DATABASE라 out-of-order는 결과에 영향이 없다).
		Flyway.configure()
				.dataSource(jdbcUrl(TEMPLATE), MYSQL.getUsername(), MYSQL.getPassword())
				.locations("classpath:db/migration")
				.load()
				.migrate();
		List<String> tables = new ArrayList<>();
		List<String> copies = new ArrayList<>();
		try (Connection connection = DriverManager.getConnection(
						jdbcUrl(TEMPLATE), MYSQL.getUsername(), MYSQL.getPassword());
				Statement statement = connection.createStatement()) {
			List<String> names = new ArrayList<>();
			try (ResultSet rs = statement.executeQuery("SELECT TABLE_NAME FROM information_schema.TABLES"
					+ " WHERE TABLE_SCHEMA = '" + TEMPLATE + "' AND TABLE_TYPE = 'BASE TABLE' ORDER BY TABLE_NAME")) {
				while (rs.next()) {
					names.add(rs.getString(1));
				}
			}
			for (String name : names) {
				try (ResultSet rs = statement.executeQuery("SHOW CREATE TABLE `" + name + "`")) {
					rs.next();
					tables.add(rs.getString(2));
				}
				boolean hasRows;
				try (ResultSet rs = statement.executeQuery("SELECT EXISTS(SELECT 1 FROM `" + name + "`)")) {
					rs.next();
					hasRows = rs.getBoolean(1);
				}
				if (!hasRows) {
					continue;
				}
				// 생성 컬럼(V66 row_range 등)에는 값을 넣을 수 없다. EXTRA는 DEFAULT CURRENT_TIMESTAMP 컬럼도
				// DEFAULT_GENERATED로 적으므로 GENERATION_EXPRESSION으로 가린다.
				List<String> columns = new ArrayList<>();
				try (ResultSet rs = statement.executeQuery("SELECT COLUMN_NAME FROM information_schema.COLUMNS"
						+ " WHERE TABLE_SCHEMA = '" + TEMPLATE + "' AND TABLE_NAME = '" + name + "'"
						+ " AND GENERATION_EXPRESSION = '' ORDER BY ORDINAL_POSITION")) {
					while (rs.next()) {
						columns.add("`" + rs.getString(1) + "`");
					}
				}
				String list = String.join(", ", columns);
				copies.add("INSERT INTO `" + name + "` (" + list + ") SELECT " + list
						+ " FROM `" + TEMPLATE + "`.`" + name + "`");
			}
		} catch (SQLException e) {
			throw new IllegalStateException("원본 데이터베이스 " + TEMPLATE + " 읽기 실패", e);
		}
		templateCopies = List.copyOf(copies);
		templateTables = List.copyOf(tables);
	}

}
