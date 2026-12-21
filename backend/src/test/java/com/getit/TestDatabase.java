package com.getit;

import java.sql.Connection;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.stream.Collectors;
import javax.sql.DataSource;

/**
 * 컨텍스트의 DATABASE를 마이그레이션 직후 상태로 되돌린다. {@code flyway_schema_history}를 뺀 모든 테이블을 비운다
 * — 마이그레이션이 남기는 행은 그것뿐이다.
 *
 * <p><b>왜 클래스마다 지울 테이블을 적지 않는가.</b> 같은 컨텍스트를 쓰는 클래스들은 DATABASE를 공유한다. 클래스가
 * 자기가 쓰는 테이블만 지우면, 앞서 돈 클래스가 남긴 다른 테이블의 행이 FK에 걸리거나 조회 결과에 섞인다. 클래스별
 * 정리였을 때 실행 순서를 무작위로 섞자(JUnit {@code ClassOrderer$Random}, seed 1) 1040건 중 65건이 실패했다 — 6개
 * 클래스, 예: {@code PurchaseCompensationApiTest}가 남긴 {@code refund}가 {@code PurchaseApiTest}의 삭제를 FK로 막았다
 * (2026-12-19). 기본 순서(이름순)에서 통과하는 것은 순서 덕이었다.
 * 테이블이 새로 생겨도 목록을 고칠 곳이 없다. 부르는 곳은 {@link TestDatabaseResetListener}다(테스트 메서드마다).
 *
 * <p><b>왜 빈 테이블은 건너뛰는가.</b> 테이블이 40개 가까이 된다. 매번 전부 {@code DELETE}하면 테스트마다 왕복이 그만큼
 * 생긴다. 행이 있는 테이블을 한 번의 질의로 찾고 그것만 지운다.
 */
public class TestDatabase {

	private final DataSource dataSource;

	private volatile String probe;

	public TestDatabase(DataSource dataSource) {
		this.dataSource = dataSource;
	}

	public void reset() {
		try (Connection connection = dataSource.getConnection();
				Statement statement = connection.createStatement()) {
			List<String> dirty = new ArrayList<>();
			try (ResultSet rs = statement.executeQuery(probe(statement))) {
				while (rs.next()) {
					dirty.add(rs.getString(1));
				}
			}
			if (dirty.isEmpty()) {
				return;
			}
			// 세션 변수다. 풀로 돌아가는 커넥션이므로 반드시 되돌린다.
			statement.execute("SET FOREIGN_KEY_CHECKS = 0");
			try {
				for (String table : dirty) {
					statement.execute("DELETE FROM `" + table + "`");
				}
			} finally {
				statement.execute("SET FOREIGN_KEY_CHECKS = 1");
			}
		} catch (SQLException e) {
			throw new IllegalStateException("테스트 데이터베이스 초기화 실패", e);
		}
	}

	/** 행이 하나라도 있는 테이블 이름을 돌려주는 질의. 테이블 목록은 컨텍스트 안에서 바뀌지 않는다. */
	private String probe(Statement statement) throws SQLException {
		if (probe == null) {
			List<String> tables = new ArrayList<>();
			try (ResultSet rs = statement.executeQuery("SELECT TABLE_NAME FROM information_schema.TABLES"
					+ " WHERE TABLE_SCHEMA = DATABASE() AND TABLE_TYPE = 'BASE TABLE'"
					+ " AND TABLE_NAME <> 'flyway_schema_history' ORDER BY TABLE_NAME")) {
				while (rs.next()) {
					tables.add(rs.getString(1));
				}
			}
			if (tables.isEmpty()) {
				throw new IllegalStateException("초기화할 테이블이 없다 — 마이그레이션이 적용되지 않았다");
			}
			probe = tables.stream()
					.map(t -> "SELECT '" + t + "' FROM (SELECT 1 FROM `" + t + "` LIMIT 1) AS x")
					.collect(Collectors.joining(" UNION ALL "));
		}
		return probe;
	}
}
