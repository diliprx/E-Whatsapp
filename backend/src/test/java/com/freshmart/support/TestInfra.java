package com.freshmart.support;

import org.testcontainers.containers.GenericContainer;
import org.testcontainers.postgresql.PostgreSQLContainer;
import org.testcontainers.utility.DockerImageName;
import org.testcontainers.utility.MountableFile;

import java.nio.file.Path;
import java.security.SecureRandom;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.util.Base64;

/**
 * One PostgreSQL(pgvector) + one Redis per test JVM. The Postgres container runs the SAME role-bootstrap script as
 * docker-compose, so tests exercise the real least-privilege roles (freshmart_app / freshmart_migrator).
 * All credentials are random per run and exist only in memory.
 */
public final class TestInfra {
    public static final String ADMIN_USER = "pgadmin_test";
    public static final String ADMIN_PW = random(18);
    public static final String MIGRATOR_PW = random(18);
    public static final String APP_PW = random(18);
    public static final String REDIS_PW = random(18);
    public static final String ENC_KEY = Base64.getEncoder().encodeToString(bytes(32));
    public static final String HMAC_KEY = Base64.getEncoder().encodeToString(bytes(32));

    public static final PostgreSQLContainer POSTGRES;
    public static final GenericContainer<?> REDIS;

    static {
        Path script = Path.of("..", "infrastructure", "docker", "postgres", "initdb", "01-roles.sh").toAbsolutePath().normalize();
        POSTGRES = new PostgreSQLContainer(DockerImageName.parse("pgvector/pgvector:pg17").asCompatibleSubstituteFor("postgres"))
                .withDatabaseName("freshmart").withUsername(ADMIN_USER).withPassword(ADMIN_PW)
                .withEnv("DB_MIGRATOR_PASSWORD", MIGRATOR_PW).withEnv("DB_APP_PASSWORD", APP_PW)
                .withCopyFileToContainer(MountableFile.forHostPath(script, 0755), "/docker-entrypoint-initdb.d/01-roles.sh");
        POSTGRES.start();
        REDIS = new GenericContainer<>(DockerImageName.parse("redis:7.4-alpine"))
                .withCommand("redis-server", "--requirepass", REDIS_PW).withExposedPorts(6379);
        REDIS.start();
    }

    private TestInfra() {}

    public static void ensureStarted() { /* class init starts containers */ }

    /** Superuser connection (bypasses RLS) for arranging cross-store fixtures and tamper tests only. */
    public static Connection adminConnection() throws SQLException {
        return DriverManager.getConnection(POSTGRES.getJdbcUrl(), ADMIN_USER, ADMIN_PW);
    }

    private static byte[] bytes(int n) { byte[] b = new byte[n]; new SecureRandom().nextBytes(b); return b; }
    private static String random(int n) { return Base64.getUrlEncoder().withoutPadding().encodeToString(bytes(n)); }
}
