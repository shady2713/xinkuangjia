package com.basicframework.server;

import io.micrometer.prometheusmetrics.PrometheusConfig;
import io.micrometer.prometheusmetrics.PrometheusMeterRegistry;
import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.MigrationInfo;
import org.flywaydb.core.api.output.MigrateResult;
import org.junit.jupiter.api.Test;
import org.springframework.boot.env.YamlPropertySourceLoader;
import org.springframework.core.env.StandardEnvironment;
import org.springframework.core.io.ClassPathResource;
import org.springframework.jdbc.datasource.DriverManagerDataSource;

import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Locale;
import java.util.UUID;

import static org.assertj.core.api.Assertions.assertThat;

/**
 * 验证 Flyway 版本化迁移基线契约、空库执行幂等性与 Prometheus 指标注册能力。
 *
 * @author shady
 */
class FlywayAndObservabilityTest {

    @Test
    void flywayV1BaselineHasNoDropStatementsAndMatchesCanonicalSql() throws Exception {
        String v1Sql = new ClassPathResource("db/migration/V1__baseline_schema.sql")
                .getContentAsString(StandardCharsets.UTF_8);
        assertThat(v1Sql).isNotBlank();
        assertThat(v1Sql.toUpperCase(Locale.ROOT)).doesNotContain("DROP TABLE");

        Path baselinePath = Files.isRegularFile(Path.of("..", "..", "数据库文件", "basic_framework.sql"))
                ? Path.of("..", "..", "数据库文件", "basic_framework.sql")
                : Path.of("..", "..", "..", "数据库文件", "basic_framework.sql");
        String canonicalWithoutDrops = Files.readString(baselinePath, StandardCharsets.UTF_8)
                .replaceAll("(?m)^DROP TABLE IF EXISTS `[A-Za-z0-9_]+`;\\R", "");
        assertThat(v1Sql).isEqualTo(canonicalWithoutDrops);
    }

    @Test
    void flywayEngineDiscoversMigrationRecordsHistoryAndIsIdempotentOnH2() {
        DriverManagerDataSource ds = new DriverManagerDataSource(
                "jdbc:h2:mem:flyway_test_" + UUID.randomUUID() + ";MODE=MySQL;DATABASE_TO_LOWER=TRUE;DB_CLOSE_DELAY=-1",
                "sa", "");

        // 1. 验证 Flyway 能够正确解析 classpath:db/migration 中的 V1 基线迁移并校验元数据
        Flyway productionScanner = Flyway.configure()
                .dataSource(ds)
                .locations("classpath:db/migration")
                .baselineOnMigrate(true)
                .baselineVersion("1")
                .load();
        MigrationInfo[] pending = productionScanner.info().pending();
        assertThat(pending).hasSize(1);
        assertThat(pending[0].getVersion().getVersion()).isEqualTo("1");
        assertThat(pending[0].getScript()).isEqualTo("V1__baseline_schema.sql");

        // 2. 验证空库执行标准 Flyway 迁移与重复执行幂等性（flyway_schema_history）
        Flyway h2Runner = Flyway.configure()
                .dataSource(ds)
                .locations("classpath:db/test-migration")
                .load();
        MigrateResult first = h2Runner.migrate();
        assertThat(first.success).isTrue();
        assertThat(first.migrationsExecuted).isEqualTo(1);

        MigrateResult second = h2Runner.migrate();
        assertThat(second.success).isTrue();
        assertThat(second.migrationsExecuted).isZero();
        h2Runner.validate();
    }

    @Test
    void applicationDefaultsKeepFlywayOptInAndPrometheusRestrictedWhileRegistryWorks() throws Exception {
        StandardEnvironment env = new StandardEnvironment();
        env.getPropertySources().remove(StandardEnvironment.SYSTEM_ENVIRONMENT_PROPERTY_SOURCE_NAME);
        env.getPropertySources().remove(StandardEnvironment.SYSTEM_PROPERTIES_PROPERTY_SOURCE_NAME);
        new YamlPropertySourceLoader()
                .load("application", new ClassPathResource("application.yaml"))
                .forEach(env.getPropertySources()::addLast);

        assertThat(env.getProperty("spring.flyway.enabled")).isEqualTo("false");
        assertThat(env.getProperty("spring.flyway.baseline-on-migrate")).isEqualTo("true");
        assertThat(env.getProperty("management.endpoints.web.exposure.include")).isEqualTo("health");
        assertThat(env.getProperty("management.metrics.tags.application")).isEqualTo("basic-framework-server");

        // 验证 PrometheusMeterRegistry 可正常抓取指标文本
        PrometheusMeterRegistry registry = new PrometheusMeterRegistry(PrometheusConfig.DEFAULT);
        registry.counter("basic_framework_test_requests_total", "module", "server").increment();
        assertThat(registry.scrape()).contains("basic_framework_test_requests_total");
        registry.close();
    }
}
