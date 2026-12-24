package dev.fridman.siteaccess;

import static org.assertj.core.api.Assertions.assertThat;

import dev.fridman.siteaccess.support.PostgresIntegrationTest;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.Statement;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.CyclicBarrier;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.flywaydb.core.Flyway;
import org.flywaydb.core.api.output.MigrateResult;
import org.junit.jupiter.api.Test;

class FlywayConcurrentStartupTest {

    @Test
    void twoPodsMigratingTogetherApplyEachVersionOnce() throws Exception {
        String database = "flyway_concurrent_startup";
        String adminUrl = PostgresIntegrationTest.POSTGRES.getJdbcUrl();
        String username = PostgresIntegrationTest.POSTGRES.getUsername();
        String password = PostgresIntegrationTest.POSTGRES.getPassword();
        String url = adminUrl.substring(0, adminUrl.lastIndexOf('/') + 1) + database;
        try (Connection connection = DriverManager.getConnection(adminUrl, username, password);
                Statement statement = connection.createStatement()) {
            statement.execute(
                    "SELECT pg_terminate_backend(pid) FROM pg_stat_activity WHERE datname = '" + database + "'");
            statement.execute("DROP DATABASE IF EXISTS " + database);
            statement.execute("CREATE DATABASE " + database);
        }

        ExecutorService pool = Executors.newFixedThreadPool(2);
        CyclicBarrier barrier = new CyclicBarrier(2);
        try {
            List<Future<MigrateResult>> tasks = new ArrayList<>();
            for (int i = 0; i < 2; i++) {
                tasks.add(pool.submit(() -> {
                    barrier.await(30, TimeUnit.SECONDS);
                    return Flyway.configure()
                            .dataSource(url, username, password)
                            .locations("classpath:db/migration")
                            .lockRetryCount(100)
                            .load()
                            .migrate();
                }));
            }
            List<MigrateResult> results = new ArrayList<>();
            for (Future<MigrateResult> task : tasks) {
                results.add(task.get(120, TimeUnit.SECONDS));
            }
            int applied = results.stream().mapToInt(result -> result.migrationsExecuted).sum();
            System.out.println("FLYWAY_RESULT pods=2 migrationsExecutedSum=" + applied
                    + " first=" + results.get(0).migrationsExecuted
                    + " second=" + results.get(1).migrationsExecuted
                    + " success=" + results.stream().allMatch(result -> result.success));
            assertThat(results).allMatch(result -> result.success);
            assertThat(applied).isGreaterThanOrEqualTo(1);
            try (Connection connection = DriverManager.getConnection(url, username, password);
                    Statement statement = connection.createStatement();
                    var rows = statement.executeQuery(
                            "SELECT COUNT(*) FROM flyway_schema_history WHERE success AND version IS NOT NULL")) {
                rows.next();
                int versions = rows.getInt(1);
                System.out.println("FLYWAY_RESULT schemaHistoryVersions=" + versions);
                assertThat(versions).isEqualTo(Math.max(results.get(0).migrationsExecuted, results.get(1).migrationsExecuted));
            }
        } finally {
            pool.shutdownNow();
        }
    }
}
