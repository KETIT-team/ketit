package com.getit;

import static org.assertj.core.api.Assertions.assertThat;

import java.util.List;
import org.junit.jupiter.api.BeforeEach;
import org.junit.jupiter.api.Test;
import org.springframework.beans.factory.annotation.Autowired;
import org.springframework.boot.test.context.SpringBootTest;
import org.springframework.boot.webmvc.test.autoconfigure.AutoConfigureMockMvc;
import org.springframework.context.annotation.Import;
import org.springframework.jdbc.core.simple.JdbcClient;
import org.springframework.test.context.TestPropertySource;

/**
 * 컨텍스트마다 받는 DATABASE가 마이그레이션 원본({@code getit_test_template})과 같은 구조인지 본다.
 * {@link TestcontainersConfiguration}은 Flyway를 원본에 한 번만 적용하고 컨텍스트마다 {@code SHOW CREATE TABLE}로
 * 복사한다. 마이그레이션에 뷰·트리거·프로시저·이벤트가 생기면 그 복사가 놓치므로 여기서 멈춘다.
 */
@SpringBootTest
@AutoConfigureMockMvc
@Import(TestcontainersConfiguration.class)
@TestPropertySource(properties = "getit.scheduling.enabled=false")
class SchemaTemplateCopyTest {

    private static final String TEMPLATE = "getit_test_template";

    @Autowired JdbcClient jdbc;

    private String copy;

    @BeforeEach
    void setUp() {
        copy = jdbc.sql("SELECT DATABASE()").query(String.class).single();
    }

    @Test
    void 원본에는_테이블_말고_복사가_놓치는_객체가_없다() {
        for (String sql : List.of(
                "SELECT TABLE_NAME FROM information_schema.VIEWS WHERE TABLE_SCHEMA = ?",
                "SELECT TRIGGER_NAME FROM information_schema.TRIGGERS WHERE TRIGGER_SCHEMA = ?",
                "SELECT ROUTINE_NAME FROM information_schema.ROUTINES WHERE ROUTINE_SCHEMA = ?",
                "SELECT EVENT_NAME FROM information_schema.EVENTS WHERE EVENT_SCHEMA = ?")) {
            assertThat(jdbc.sql(sql).param(TEMPLATE).query(String.class).list()).as(sql).isEmpty();
        }
    }

    @Test
    void 컬럼_인덱스_제약이_원본과_같다() {
        assertThat(copy).isNotEqualTo(TEMPLATE);
        for (String sql : List.of(
                "SELECT CONCAT_WS('|', TABLE_NAME, COLUMN_NAME, ORDINAL_POSITION, COLUMN_DEFAULT, IS_NULLABLE,"
                        + " COLUMN_TYPE, EXTRA, GENERATION_EXPRESSION, COLLATION_NAME)"
                        + " FROM information_schema.COLUMNS WHERE TABLE_SCHEMA = ? ORDER BY 1",
                "SELECT CONCAT_WS('|', TABLE_NAME, INDEX_NAME, SEQ_IN_INDEX, COLUMN_NAME, NON_UNIQUE)"
                        + " FROM information_schema.STATISTICS WHERE TABLE_SCHEMA = ? ORDER BY 1",
                "SELECT CONCAT_WS('|', TABLE_NAME, CONSTRAINT_NAME, CONSTRAINT_TYPE)"
                        + " FROM information_schema.TABLE_CONSTRAINTS WHERE TABLE_SCHEMA = ? ORDER BY 1",
                "SELECT CONCAT_WS('|', CONSTRAINT_NAME, CHECK_CLAUSE)"
                        + " FROM information_schema.CHECK_CONSTRAINTS WHERE CONSTRAINT_SCHEMA = ? ORDER BY 1",
                "SELECT CONCAT_WS('|', CONSTRAINT_NAME, UPDATE_RULE, DELETE_RULE, REFERENCED_TABLE_NAME)"
                        + " FROM information_schema.REFERENTIAL_CONSTRAINTS WHERE CONSTRAINT_SCHEMA = ? ORDER BY 1",
                "SELECT CONCAT_WS('|', TABLE_NAME, ENGINE, TABLE_COLLATION)"
                        + " FROM information_schema.TABLES WHERE TABLE_SCHEMA = ? ORDER BY 1")) {
            assertThat(fingerprint(sql, copy)).as(sql).isEqualTo(fingerprint(sql, TEMPLATE));
        }
        // 둘 다 비어서 같은 것이 아님을 확인한다.
        assertThat(fingerprint("SELECT COLUMN_NAME FROM information_schema.COLUMNS WHERE TABLE_SCHEMA = ?", copy))
                .hasSizeGreaterThan(100);
    }

    @Test
    void 외래_키는_원본이_아니라_자기_DATABASE를_가리킨다() {
        List<String> elsewhere = jdbc.sql("""
                SELECT CONCAT(TABLE_NAME, '.', CONSTRAINT_NAME, ' → ', REFERENCED_TABLE_SCHEMA)
                FROM information_schema.KEY_COLUMN_USAGE
                WHERE TABLE_SCHEMA = ? AND REFERENCED_TABLE_NAME IS NOT NULL AND REFERENCED_TABLE_SCHEMA <> ?
                """).params(copy, copy).query(String.class).list();
        assertThat(elsewhere).isEmpty();
    }

    @Test
    void 마이그레이션_이력이_원본과_같다() {
        String sql = "SELECT CONCAT_WS('|', installed_rank, version, script, checksum, success)"
                + " FROM `%s`.flyway_schema_history ORDER BY installed_rank";
        List<String> history = jdbc.sql(sql.formatted(copy)).query(String.class).list();
        assertThat(history).isNotEmpty().isEqualTo(jdbc.sql(sql.formatted(TEMPLATE)).query(String.class).list());
    }

    private List<String> fingerprint(String sql, String schema) {
        return jdbc.sql(sql).param(schema).query(String.class).list();
    }
}
