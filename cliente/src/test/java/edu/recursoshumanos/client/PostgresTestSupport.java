package edu.recursoshumanos.client;

import com.fasterxml.jackson.core.JsonFactory;
import com.fasterxml.jackson.annotation.JsonInclude;
import com.fasterxml.jackson.databind.ObjectMapper;
import edu.recursoshumanos.protocol.ProtocolCodec;
import edu.recursoshumanos.protocol.Request;
import edu.recursoshumanos.protocol.Response;
import edu.recursoshumanos.server.ServerMain;
import java.io.File;
import java.io.IOException;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.URI;
import java.nio.charset.StandardCharsets;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.LinkedHashSet;
import java.util.Locale;
import java.util.Map;
import java.util.Properties;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import org.postgresql.Driver;

final class PostgresTestSupport {
    static final ObjectMapper JSON = ProtocolCodec.mapper();
    private static final String DB_NAME = "recursos_humanos";

    private PostgresTestSupport() {
    }

    static boolean integrationEnabled() {
        return integrationEnabled(System.getenv(), Boolean.getBoolean("rh.postgres.integration"));
    }

    static DatabaseSettings readDatabaseSettings() throws IOException {
        Map<String, String> environment = System.getenv();
        return validateTestSettings(environment, configuredProductionUrl(environment),
                Boolean.getBoolean("rh.postgres.integration"));
    }

    static DatabaseSettings validateTestSettings(
            Map<String, String> environment, String productionUrl, boolean systemPropertyEnabled) {
        if (!integrationEnabled(environment, systemPropertyEnabled)) {
            throw new IllegalStateException("PostgreSQL integration tests are not explicitly enabled.");
        }
        if (!"true".equalsIgnoreCase(environment.get("RH_POSTGRES_TEST_ISOLATED"))) {
            throw new IllegalStateException(
                    "Declare RH_POSTGRES_TEST_ISOLATED=true only for a disposable isolated test instance.");
        }
        String url = requiredTestSetting(environment, "RH_POSTGRES_TEST_URL");
        String user = requiredTestSetting(environment, "RH_POSTGRES_TEST_USER");
        String password = requiredTestSetting(environment, "RH_POSTGRES_TEST_PASSWORD");
        DatabaseTarget testTarget = parseTarget(url);
        DatabaseTarget productionTarget = parseTarget(productionUrl);
        if (!isLoopback(testTarget.host())) {
            throw new IllegalStateException("PostgreSQL integration tests are restricted to a local test instance.");
        }
        if (!DB_NAME.equals(testTarget.database())) {
            throw new IllegalStateException(
                    "The isolated test database must use the existing schema name expected by the server.");
        }
        if (testTarget.equals(productionTarget)) {
            throw new IllegalStateException(
                    "The isolated test target matches the locally configured application database.");
        }
        return new DatabaseSettings(url, user, password);
    }

    private static boolean integrationEnabled(Map<String, String> environment, boolean systemPropertyEnabled) {
        return systemPropertyEnabled
                || "true".equalsIgnoreCase(environment.get("RH_POSTGRES_INTEGRATION"));
    }

    private static String requiredTestSetting(Map<String, String> environment, String name) {
        String value = environment.get(name);
        if (value == null || value.isBlank()) {
            throw new IllegalStateException(name + " is required for isolated PostgreSQL integration tests.");
        }
        return value;
    }

    private static String configuredProductionUrl(Map<String, String> environment) throws IOException {
        String environmentUrl = environment.get("RH_DB_URL");
        if (environmentUrl != null && !environmentUrl.isBlank()) {
            return environmentUrl;
        }
        Properties properties = new Properties();
        String file = environment.get("RH_CONFIG_FILE");
        if (file == null || file.isBlank()) {
            Path directory = Path.of("").toAbsolutePath();
            while (directory != null) {
                Path localConfig = directory.resolve(Path.of("config", "servidor.properties"));
                if (Files.isRegularFile(localConfig)) {
                    file = localConfig.toString();
                    break;
                }
                directory = directory.getParent();
            }
        }
        if (file != null && !file.isBlank()) {
            try (var input = Files.newInputStream(Path.of(file))) {
                properties.load(input);
            }
        }
        return properties.getProperty(
                "db.url", "jdbc:postgresql://localhost:5432/recursos_humanos").trim();
    }

    private static DatabaseTarget parseTarget(String jdbcUrl) {
        if (jdbcUrl == null || !jdbcUrl.startsWith("jdbc:postgresql://")) {
            throw new IllegalStateException("Use an explicit PostgreSQL JDBC URL for the test target.");
        }
        try {
            URI uri = URI.create(jdbcUrl.substring("jdbc:postgresql:".length()));
            String host = uri.getHost();
            String database = uri.getPath();
            if (host == null || database == null || database.length() < 2 || uri.getUserInfo() != null) {
                throw new IllegalStateException("The PostgreSQL JDBC URL is not a valid test target.");
            }
            int port = uri.getPort() < 0 ? 5432 : uri.getPort();
            return new DatabaseTarget(normalizeHost(host), port, database.substring(1));
        } catch (IllegalArgumentException ex) {
            throw new IllegalStateException("The PostgreSQL JDBC URL is not a valid test target.", ex);
        }
    }

    private static boolean isLoopback(String host) {
        return host.equals("loopback");
    }

    private static String normalizeHost(String host) {
        String normalized = host.toLowerCase(Locale.ROOT);
        if (normalized.startsWith("[") && normalized.endsWith("]")) {
            normalized = normalized.substring(1, normalized.length() - 1);
        }
        return switch (normalized) {
            case "localhost", "127.0.0.1", "::1" -> "loopback";
            default -> normalized;
        };
    }

    static int availablePort() throws IOException {
        try (ServerSocket socket = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            return socket.getLocalPort();
        }
    }

    static Process startServer(
            int port, Path log, DatabaseSettings database, String faultMode, String databaseUrl,
            String databasePassword) throws Exception {
        String javaExecutable = System.getProperty("os.name").startsWith("Windows") ? "java.exe" : "java";
        ProcessBuilder builder = new ProcessBuilder(
                Path.of(System.getProperty("java.home"), "bin", javaExecutable).toString(),
                "-Djdbc.drivers=" + FaultInjectingPostgresDriver.class.getName(),
                "-cp", serverClasspath(), ServerMain.class.getName());
        builder.environment().put("RH_SERVER_HOST", "127.0.0.1");
        builder.environment().put("RH_SERVER_PORT", Integer.toString(port));
        configureTestServerEnvironment(builder, log, database);
        if (faultMode != null) {
            builder.environment().put("RH_TEST_DB_FAULT", faultMode);
        } else {
            builder.environment().remove("RH_TEST_DB_FAULT");
        }
        if (databaseUrl != null) {
            builder.environment().put("RH_DB_URL", databaseUrl);
        } else {
            builder.environment().put("RH_DB_URL", database.url());
        }
        builder.environment().put("RH_DB_USER", database.user());
        builder.environment().put("RH_DB_PASSWORD",
                databasePassword == null ? database.password() : databasePassword);
        builder.redirectErrorStream(true);
        builder.redirectOutput(log.toFile());
        return builder.start();
    }

    static void configureTestServerEnvironment(
            ProcessBuilder builder, Path log, DatabaseSettings database) throws IOException {
        Path testConfig = log.resolveSibling("test-servidor.properties");
        Files.writeString(testConfig, "");
        builder.environment().put("RH_CONFIG_FILE", testConfig.toString());
        builder.environment().put("RH_DB_URL", database.url());
        builder.environment().put("RH_DB_USER", database.user());
        builder.environment().put("RH_DB_PASSWORD", database.password());
    }

    static SocketClient awaitServer(Process server, Path log, int port) throws Exception {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(30);
        IOException lastFailure = null;
        while (System.nanoTime() < deadline) {
            if (!server.isAlive()) {
                throw new AssertionError("Server startup failed: " + readLog(log));
            }
            try {
                SocketClient client = new SocketClient("127.0.0.1", port);
                Response ping = client.send("PING", JSON.createObjectNode());
                if (ping.success()) {
                    return client;
                }
                client.close();
            } catch (IOException ex) {
                lastFailure = ex;
            }
            Thread.sleep(200);
        }
        String detail = lastFailure == null ? "" : lastFailure.getClass().getSimpleName();
        throw new AssertionError("Server did not become ready; last connection result: " + detail
                + "; log: " + readLog(log));
    }

    static void stopServer(Process server) throws InterruptedException {
        server.destroy();
        if (!server.waitFor(5, TimeUnit.SECONDS)) {
            server.destroyForcibly().waitFor(5, TimeUnit.SECONDS);
        }
    }

    static String readLog(Path log) throws IOException {
        return new String(Files.readAllBytes(log), StandardCharsets.ISO_8859_1);
    }

    static void assertExpectedDatabase(Connection connection) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement("SELECT current_database()");
             ResultSet result = statement.executeQuery()) {
            if (!result.next() || !DB_NAME.equals(result.getString(1))) {
                throw new SQLException("La conexión no corresponde a la base recursos_humanos.");
            }
        }
        try (PreparedStatement statement = connection.prepareStatement("""
                SELECT count(*)
                FROM information_schema.tables
                WHERE table_schema = 'datos'
                  AND table_name IN ('paises','ciudades','localizaciones','departamentos',
                                     'cargos','empleados','historico')
                  AND table_type = 'BASE TABLE'
                """);
             ResultSet result = statement.executeQuery()) {
            if (!result.next() || result.getInt(1) != 7) {
                throw new SQLException("No están presentes las siete tablas esperadas.");
            }
        }
    }

    static int availableId(Connection connection, String table, Set<Integer> generated)
            throws SQLException {
        String column = switch (table) {
            case "paises" -> "pais_id";
            case "ciudades" -> "ciud_id";
            case "localizaciones" -> "localiz_id";
            case "departamentos" -> "dpto_id";
            case "cargos" -> "cargo_id";
            case "empleados" -> "empl_id";
            case "historico" -> "emphist_id";
            default -> throw new IllegalArgumentException("Tabla de prueba no permitida.");
        };
        for (int attempt = 0; attempt < 100; attempt++) {
            int candidate = java.util.concurrent.ThreadLocalRandom.current()
                    .nextInt(1_000_000_000, Integer.MAX_VALUE);
            if (!generated.add(candidate)) {
                continue;
            }
            String sql = "SELECT 1 FROM datos." + table + " WHERE " + column + " = ?";
            try (PreparedStatement statement = connection.prepareStatement(sql)) {
                statement.setInt(1, candidate);
                try (ResultSet result = statement.executeQuery()) {
                    if (!result.next()) {
                        return candidate;
                    }
                }
            }
        }
        throw new SQLException("No se encontró un ID libre para datos sintéticos.");
    }

    private static String serverClasspath() throws Exception {
        LinkedHashSet<String> locations = new LinkedHashSet<>();
        for (Class<?> type : new Class<?>[] {
                FaultInjectingPostgresDriver.class,
                ServerMain.class,
                Request.class,
                SocketClient.class,
                Driver.class,
                ObjectMapper.class,
                JsonFactory.class,
                JsonInclude.class
        }) {
            locations.add(Path.of(type.getProtectionDomain().getCodeSource().getLocation().toURI())
                    .toAbsolutePath().normalize().toString());
        }
        return String.join(File.pathSeparator, locations);
    }

    record DatabaseSettings(String url, String user, String password) {
        @Override
        public String toString() {
            return "DatabaseSettings[url=<redacted>, user=<redacted>, password=<redacted>]";
        }
    }

    private record DatabaseTarget(String host, int port, String database) {
    }
}
