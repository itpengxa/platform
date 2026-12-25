package com.caopan.platform.integration;

import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.output.MigrateResult;
import org.junit.jupiter.api.Test;
import org.testcontainers.containers.MySQLContainer;
import org.testcontainers.junit.jupiter.Container;
import org.testcontainers.junit.jupiter.Testcontainers;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.ResultSet;
import java.sql.Statement;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;

/**
 * Flyway 基线/迁移集成测试（GEO-004）。
 * <p>使用 Testcontainers MySQL 8；本机/CI 无 Docker 时由
 * {@code @Testcontainers(disabledWithoutDocker = true)} 自动跳过，不阻塞单元测试。</p>
 * <p>覆盖：非空旧库（模拟 001~008 手工基线）→ baseline 8 → V9（全局 ID 序列 + 导入批次台账）
 * → V10/V11（邮编来源注册表）→ V12（启用 CN，max_level=5）→ V13（邮编 admin2 列/索引）；并验证幂等（二次 migrate 无新增）。</p>
 */
@Testcontainers(disabledWithoutDocker = true)
class GeoDataMigrationsTest {

    @Container
    static final MySQLContainer<?> MYSQL = new MySQLContainer<>("mysql:8.0")
            .withDatabaseName("platform")
            .withUsername("platform")
            .withPassword("platform");

    @Test
    void baselineThenV9ToV13_appliedIdempotently() throws Exception {
        // 模拟 Flyway 引入前的旧库（001~008 手工 SQL 已存在核心表；无 flyway 历史表）
        try (Connection c = DriverManager.getConnection(MYSQL.getJdbcUrl(), MYSQL.getUsername(), MYSQL.getPassword());
             Statement st = c.createStatement()) {
            st.execute("CREATE TABLE geo_region (id BIGINT NOT NULL PRIMARY KEY) ENGINE=InnoDB");
            st.execute("CREATE TABLE geo_region_l5 (id BIGINT NOT NULL PRIMARY KEY) ENGINE=InnoDB");
            st.execute("CREATE TABLE geo_country (id BIGINT NOT NULL PRIMARY KEY, iso2 CHAR(2) NOT NULL, "
                    + "max_level TINYINT NOT NULL DEFAULT 3, status TINYINT NOT NULL DEFAULT 1) ENGINE=InnoDB");
            st.execute("INSERT INTO geo_country (id, iso2, max_level, status) VALUES (45, 'CN', 3, 0)");
            st.execute("CREATE TABLE geo_postal_code (id BIGINT NOT NULL AUTO_INCREMENT PRIMARY KEY, "
                    + "country_code CHAR(2) NOT NULL, postal_code VARCHAR(16) NOT NULL, "
                    + "city_name VARCHAR(128) NOT NULL, city_name_norm VARCHAR(128) NOT NULL, "
                    + "province_name VARCHAR(128) DEFAULT NULL, "
                    + "province_name_norm VARCHAR(128) NOT NULL DEFAULT '', "
                    + "region_id BIGINT DEFAULT NULL, province_region_id BIGINT DEFAULT NULL, "
                    + "latitude DECIMAL(10,7) DEFAULT NULL, longitude DECIMAL(10,7) DEFAULT NULL, "
                    + "source VARCHAR(32) NOT NULL, source_id VARCHAR(64) DEFAULT NULL, "
                    + "status TINYINT NOT NULL DEFAULT 1, "
                    + "created_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP, "
                    + "updated_at DATETIME NOT NULL DEFAULT CURRENT_TIMESTAMP ON UPDATE CURRENT_TIMESTAMP) ENGINE=InnoDB");
        }

        Flyway flyway = Flyway.configure()
                .dataSource(MYSQL.getJdbcUrl(), MYSQL.getUsername(), MYSQL.getPassword())
                .locations("classpath:db/migration")
                .baselineOnMigrate(true)
                .baselineVersion("8")
                .baselineDescription("GEO-001..008 manual SQL baseline")
                .table("flyway_schema_history")
                .load();
        MigrateResult first = flyway.migrate();
        assertTrue(first.migrationsExecuted >= 5, "应至少执行 V9/V10/V11/V12/V13");
        assertEquals(0, flyway.migrate().migrationsExecuted, "二次 migrate 应幂等无新增");

        try (Connection c = DriverManager.getConnection(MYSQL.getJdbcUrl(), MYSQL.getUsername(), MYSQL.getPassword());
             Statement st = c.createStatement()) {
            try (ResultSet rs = st.executeQuery("SELECT next_id FROM geo_region_id_seq WHERE level=0")) {
                assertTrue(rs.next());
                assertEquals(600_000_001L, rs.getLong(1), "空库全局序列初值应不低于 600,000,001");
            }
            try (ResultSet rs = st.executeQuery("SELECT COUNT(*) FROM geo_postal_source WHERE official=1")) {
                assertTrue(rs.next());
                assertEquals(2, rs.getInt(1), "应登记 VN + JP 官方源");
            }
            try (ResultSet rs = st.executeQuery(
                    "SELECT COUNT(*) FROM geo_postal_source WHERE code='JP_JAPANPOST_2026' AND official=1")) {
                assertTrue(rs.next());
                assertEquals(1, rs.getInt(1), "应登记 JP 官方源");
            }
            try (ResultSet rs = st.executeQuery("SELECT status, max_level FROM geo_country WHERE iso2='CN'")) {
                assertTrue(rs.next());
                assertEquals(1, rs.getInt(1), "V12 应启用 CN");
                assertEquals(5, rs.getInt(2), "V12 应设 CN max_level=5");
            }
            try (ResultSet rs = st.executeQuery(
                    "SELECT COUNT(*) FROM information_schema.columns WHERE table_schema=DATABASE() "
                            + "AND table_name='geo_postal_code' AND column_name IN ('admin2_name','admin2_norm')")) {
                assertTrue(rs.next());
                assertEquals(2, rs.getInt(1), "V13 应新增邮编 admin2 两列");
            }
            try (ResultSet rs = st.executeQuery(
                    "SELECT COUNT(*) FROM information_schema.statistics WHERE table_schema=DATABASE() "
                            + "AND table_name='geo_postal_code' AND index_name='idx_country_admin2'")) {
                assertTrue(rs.next());
                assertTrue(rs.getInt(1) >= 1, "V13 应建立 idx_country_admin2 索引");
            }
            st.executeUpdate("INSERT INTO geo_import_batch (job, source, target, status, rows_read, rows_written) "
                    + "VALUES ('postal_import','VN_DIACHI_2026+GEONAMES','geo_postal_code','SUCCESS',10,8)");
            try (ResultSet rs = st.executeQuery("SELECT COUNT(*) FROM geo_import_batch WHERE job='postal_import'")) {
                assertTrue(rs.next());
                assertEquals(1, rs.getInt(1));
            }
        }
    }
}
