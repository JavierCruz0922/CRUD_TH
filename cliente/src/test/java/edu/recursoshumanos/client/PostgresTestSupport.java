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
import java.nio.charset.StandardCharsets;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.LinkedHashSet;
import java.util.Properties;
import java.util.Set;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Assumptions;
import org.postgresql.Driver;

final class PostgresTestSupport {
    static final ObjectMapper JSON = ProtocolCodec.mapper();
    private static final String DB_NAME = "recursos_humanos";

    private PostgresTestSupport() {
    }

    static boolean integrationEnabled() {
        return "true".equalsIgnoreCase(System.getenv("RH_POSTGRES_INTEGRATION"));
    }

    static DatabaseSettings readDatabaseSettings() throws IOException {
        Properties properties = new Properties();
        String file = System.getenv("RH_CONFIG_FILE");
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
        String url = setting("RH_DB_URL", properties, "db.url",
                "jdbc:postgresql://localhost:5432/recursos_humanos");
        String user = setting("RH_DB_USER", properties, "db.user", "");
        String password = setting("RH_DB_PASSWORD", properties, "db.password", "");
        Assumptions.assumeTrue(!user.isBlank() && !password.isBlank(),
                "Configure PostgreSQL credentials locally to enable this test.");
        return new DatabaseSettings(url, user, password, file == null ? "" : file);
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
        if (!database.configFile().isBlank()) {
            builder.environment().put("RH_CONFIG_FILE", database.configFile());
        }
        if (faultMode != null) {
            builder.environment().put("RH_TEST_DB_FAULT", faultMode);
        }
        if (databaseUrl != null) {
            builder.environment().put("RH_DB_URL", databaseUrl);
        }
        if (databasePassword != null) {
            builder.environment().put("RH_DB_PASSWORD", databasePassword);
        }
        builder.redirectErrorStream(true);
        builder.redirectOutput(log.toFile());
        return builder.start();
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

    private static String setting(String envName, Properties properties, String key, String fallback) {
        String value = System.getenv(envName);
        return value == null || value.isBlank()
                ? properties.getProperty(key, fallback).trim()
                : value;
    }

    record DatabaseSettings(String url, String user, String password, String configFile) {
    }
}
