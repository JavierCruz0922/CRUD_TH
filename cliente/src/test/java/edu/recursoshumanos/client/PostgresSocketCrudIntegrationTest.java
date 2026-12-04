package edu.recursoshumanos.client;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertNotNull;
import static org.junit.jupiter.api.Assertions.assertTrue;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ObjectNode;
import com.fasterxml.jackson.core.JsonFactory;
import com.fasterxml.jackson.annotation.JsonInclude;
import edu.recursoshumanos.protocol.ProtocolCodec;
import edu.recursoshumanos.protocol.Request;
import edu.recursoshumanos.protocol.Response;
import edu.recursoshumanos.server.ServerMain;
import java.io.File;
import java.io.IOException;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDate;
import java.util.LinkedHashSet;
import java.util.Properties;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.ThreadLocalRandom;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;
import org.postgresql.Driver;

class PostgresSocketCrudIntegrationTest {
    private static final ObjectMapper JSON = ProtocolCodec.mapper();
    private static final String DB_NAME = "recursos_humanos";
    private static final String QA_EMAIL_DOMAIN = "example.invalid";

    @TempDir
    Path temporaryDirectory;

    @Test
    @Timeout(value = 120, unit = TimeUnit.SECONDS)
    void generatedSyntheticDataCompletesCrudThroughTheClientSocket() throws Exception {
        Assumptions.assumeTrue(integrationEnabled(),
                "Set RH_POSTGRES_INTEGRATION=true to write authorized synthetic rows.");

        DatabaseSettings database = readDatabaseSettings();
        Fixture fixture;
        try (Connection connection = DriverManager.getConnection(
                database.url(), database.user(), database.password())) {
            connection.setReadOnly(true);
            assertExpectedDatabase(connection);
            fixture = Fixture.allocate(connection);
        }

        System.out.printf("Synthetic PostgreSQL test IDs: %s%n", fixture.idsSummary());
        int port = availablePort();
        Path serverLog = temporaryDirectory.resolve("server.log");
        Process server = startServer(port, serverLog, database);
        try (SocketClient client = awaitServer(server, serverLog, port)) {
            createCatalogs(client, fixture);
            verifyEmployeeBoundaryCases(client, fixture, database);
            verifyEmployeeLifecycle(client, fixture);
            verifyConcurrentRetirement(client, fixture, port);
            Response exit = client.send("EXIT", JSON.createObjectNode());
            assertTrue(exit.success());
        } finally {
            try {
                stopServer(server);
            } finally {
                cleanupGeneratedRows(database, fixture);
            }
        }
    }

    private static boolean integrationEnabled() {
        return Boolean.getBoolean("rh.postgres.integration")
                || "true".equalsIgnoreCase(System.getenv("RH_POSTGRES_INTEGRATION"));
    }

    private static void createCatalogs(SocketClient client, Fixture f) throws IOException {
        assertSuccess(client.send("INSERT_PAIS", JSON.createObjectNode()
                .put("paisId", f.countryId()).put("nombre", f.countryName())));
        assertSuccess(client.send("INSERT_CIUDAD", JSON.createObjectNode()
                .put("ciudadId", f.cityAId()).put("paisId", f.countryId()).put("nombre", f.cityAName())));
        assertSuccess(client.send("INSERT_CIUDAD", JSON.createObjectNode()
                .put("ciudadId", f.cityBId()).put("paisId", f.countryId()).put("nombre", f.cityBName())));
        assertSuccess(client.send("INSERT_LOCALIZACION", JSON.createObjectNode()
                .put("localizacionId", f.locationAId()).put("ciudadId", f.cityAId())
                .put("direccion", f.locationAAddress())));
        assertSuccess(client.send("INSERT_LOCALIZACION", JSON.createObjectNode()
                .put("localizacionId", f.locationBId()).put("ciudadId", f.cityBId())
                .put("direccion", f.locationBAddress())));
        assertSuccess(client.send("INSERT_DEPARTAMENTO", JSON.createObjectNode()
                .put("departamentoId", f.departmentAId()).put("nombre", f.departmentAName())
                .put("localizacionId", f.locationAId())));
        assertSuccess(client.send("INSERT_DEPARTAMENTO", JSON.createObjectNode()
                .put("departamentoId", f.departmentBId()).put("nombre", f.departmentBName())
                .put("localizacionId", f.locationBId())));
        assertSuccess(client.send("INSERT_CARGO", JSON.createObjectNode()
                .put("cargoId", f.jobId()).put("nombre", f.jobName())
                .put("sueldoMinimo", f.jobMinimum()).put("sueldoMaximo", f.jobMaximum())));
    }

    private static void verifyEmployeeBoundaryCases(
            SocketClient client, Fixture f, DatabaseSettings database) throws Exception {
        ObjectNode invalid = employeePayload(
                f.invalidReferenceEmployeeId(), "QA-BOUNDARY-" + f.token(),
                "qa-boundary-" + f.token() + "@" + QA_EMAIL_DOMAIN, f, f.departmentAId());
        assertError("VALIDATION_ERROR", client.send("INSERT_EMPLEADO",
                invalid.deepCopy().put("sueldo", "-1.00")));
        assertError("VALIDATION_ERROR", client.send("INSERT_EMPLEADO",
                invalid.deepCopy().put("fechaNacimiento", LocalDate.now().plusDays(1).toString())));
        assertError("VALIDATION_ERROR", client.send("INSERT_EMPLEADO",
                invalid.deepCopy().put("comision", "1.001")));
        assertError("VALIDATION_ERROR", client.send("INSERT_EMPLEADO",
                invalid.deepCopy().put("sueldo", "10000000000.00")));
        assertError("VALIDATION_ERROR", client.send("INSERT_EMPLEADO",
                invalid.deepCopy().put("primerNombre", "N".repeat(101))));
        try (Connection connection = DriverManager.getConnection(
                database.url(), database.user(), database.password());
             PreparedStatement statement = connection.prepareStatement(
                     "SELECT 1 FROM datos.empleados WHERE empl_id = ?")) {
            statement.setInt(1, f.invalidReferenceEmployeeId());
            try (ResultSet result = statement.executeQuery()) {
                assertTrue(!result.next(), "Rejected boundary cases must not persist an employee.");
            }
        }
    }

    private static void verifyEmployeeLifecycle(SocketClient client, Fixture f) throws IOException {
        Response created = client.send("INSERT_EMPLEADO", employeePayload(
                f.employeeId(), f.employeeName(), f.employeeEmail(), f, f.departmentAId()));
        assertSuccess(created);
        assertEquals(f.employeeId(), created.data().path("empleadoId").asInt());
        assertEquals("S", created.data().path("activo").asText());

        Response duplicate = client.send("INSERT_EMPLEADO", employeePayload(
                f.employeeId(), f.employeeName(), f.employeeEmail(), f, f.departmentAId()));
        assertError("DUPLICATE_KEY", duplicate);

        Response invalidReference = client.send("INSERT_EMPLEADO", employeePayload(
                f.invalidReferenceEmployeeId(), "QA-" + f.token(),
                "qa-invalid-" + f.token() + "@" + QA_EMAIL_DOMAIN, f, f.unusedDepartmentId()));
        assertError("FOREIGN_KEY_ERROR", invalidReference);

        Response missing = client.send("SELECT_EMPLEADO",
                JSON.createObjectNode().put("empleadoId", f.missingEmployeeId()));
        assertError("NOT_FOUND", missing);

        Response selected = client.send("SELECT_EMPLEADO",
                JSON.createObjectNode().put("empleadoId", f.employeeId()));
        assertSuccess(selected);
        assertEquals(f.employeeName(), selected.data().path("primerNombre").asText());
        assertEquals(f.locationAAddress(), selected.data().path("direccion").asText());
        assertEquals(f.cityAName(), selected.data().path("ciudad").asText());

        String updatedName = "QA-ACT-" + f.token();
        Response updated = client.send("UPDATE_EMPLEADO", JSON.createObjectNode()
                .put("empleadoId", f.employeeId()).put("campo", "primerNombre").put("valor", updatedName));
        assertSuccess(updated);
        Response moved = client.send("CAMBIAR_UBICACION_EMPLEADO", JSON.createObjectNode()
                .put("empleadoId", f.employeeId()).put("departamentoId", f.departmentBId()));
        assertSuccess(moved);
        assertEquals(f.locationAAddress(), moved.data().path("antes").path("direccion").asText());
        assertEquals(f.locationBAddress(), moved.data().path("despues").path("direccion").asText());

        Response afterUpdate = client.send("SELECT_EMPLEADO",
                JSON.createObjectNode().put("empleadoId", f.employeeId()));
        assertSuccess(afterUpdate);
        assertEquals(updatedName, afterUpdate.data().path("primerNombre").asText());
        assertEquals(f.cityBName(), afterUpdate.data().path("ciudad").asText());
        assertEquals(f.locationBAddress(), afterUpdate.data().path("direccion").asText());

        Response retired = client.send("DELETE_EMPLEADO", retirementPayload(f.employeeId(), f.historyId()));
        assertSuccess(retired);
        assertEquals("N", retired.data().path("activo").asText());
        assertEquals(f.historyId(), retired.data().path("historicoId").asInt());

        Response retiredEmployee = client.send("SELECT_EMPLEADO",
                JSON.createObjectNode().put("empleadoId", f.employeeId()));
        assertSuccess(retiredEmployee);
        assertEquals("N", retiredEmployee.data().path("activo").asText());
        assertError("ALREADY_RETIRED", client.send("UPDATE_EMPLEADO", JSON.createObjectNode()
                .put("empleadoId", f.employeeId()).put("campo", "primerNombre")
                .put("valor", "QA-NO-UPDATE-" + f.token())));
        assertError("ALREADY_RETIRED", client.send("DELETE_EMPLEADO",
                retirementPayload(f.employeeId(), f.secondHistoryId())));

        Response history = client.send("SELECT_HISTORICO_EMPLEADO",
                JSON.createObjectNode().put("empleadoId", f.employeeId()));
        assertSuccess(history);
        assertEquals(1, history.data().path("historicos").size());
        assertEquals(f.historyId(), history.data().path("historicos").get(0).path("historicoId").asInt());
    }

    private static void verifyConcurrentRetirement(SocketClient client, Fixture f, int port) throws Exception {
        assertSuccess(client.send("INSERT_EMPLEADO", employeePayload(
                f.concurrentEmployeeId(), "QA-CON-" + f.token(),
                "qa-concurrent-" + f.token() + "@" + QA_EMAIL_DOMAIN, f, f.departmentAId())));

        ExecutorService workers = Executors.newFixedThreadPool(2);
        CountDownLatch start = new CountDownLatch(1);
        try {
            Future<Response> first = workers.submit(() ->
                    retireAfterSignal(start, port, f.concurrentEmployeeId(), f.concurrentHistoryAId()));
            Future<Response> second = workers.submit(() ->
                    retireAfterSignal(start, port, f.concurrentEmployeeId(), f.concurrentHistoryBId()));
            start.countDown();
            Response a = first.get(30, TimeUnit.SECONDS);
            Response b = second.get(30, TimeUnit.SECONDS);
            assertEquals(1, (a.success() ? 1 : 0) + (b.success() ? 1 : 0));
            Response rejected = a.success() ? b : a;
            assertEquals("ALREADY_RETIRED", rejected.code());

            Response history = client.send("SELECT_HISTORICO_EMPLEADO",
                    JSON.createObjectNode().put("empleadoId", f.concurrentEmployeeId()));
            assertSuccess(history);
            assertEquals(1, history.data().path("historicos").size());
        } finally {
            workers.shutdownNow();
        }
    }

    private static Response retireAfterSignal(
            CountDownLatch start, int port, int employeeId, int historyId) throws Exception {
        start.await(10, TimeUnit.SECONDS);
        try (SocketClient client = new SocketClient("127.0.0.1", port)) {
            return client.send("DELETE_EMPLEADO", retirementPayload(employeeId, historyId));
        }
    }

    private static ObjectNode employeePayload(
            int employeeId, String name, String email, Fixture f, int departmentId) {
        return JSON.createObjectNode()
                .put("empleadoId", employeeId)
                .put("primerNombre", name)
                .put("segundoNombre", "QA")
                .put("email", email)
                .put("fechaNacimiento", f.birthDate().toString())
                .put("sueldo", f.salary().toPlainString())
                .put("comision", f.commission().toPlainString())
                .put("cargoId", f.jobId())
                .putNull("gerenteId")
                .put("departamentoId", departmentId);
    }

    private static ObjectNode retirementPayload(int employeeId, int historyId) {
        return JSON.createObjectNode().put("empleadoId", employeeId).put("historicoId", historyId);
    }

    private static DatabaseSettings readDatabaseSettings() throws IOException {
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

    private static String setting(String envName, Properties properties, String key, String fallback) {
        String value = System.getenv(envName);
        return value == null || value.isBlank()
                ? properties.getProperty(key, fallback).trim()
                : value;
    }

    private static void assertExpectedDatabase(Connection connection) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement("SELECT current_database()");
             ResultSet result = statement.executeQuery()) {
            assertTrue(result.next());
            assertEquals(DB_NAME, result.getString(1));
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
            assertTrue(result.next());
            assertEquals(7, result.getInt(1));
        }
    }

    private static void cleanupGeneratedRows(DatabaseSettings database, Fixture f) throws SQLException {
        try (Connection connection = DriverManager.getConnection(
                database.url(), database.user(), database.password())) {
            connection.setAutoCommit(false);
            try {
                delete(connection, """
                        DELETE FROM datos.historico
                        WHERE (emphist_id = ? AND emphist_empl_id = ?)
                           OR (emphist_id = ? AND emphist_empl_id = ?)
                           OR (emphist_id = ? AND emphist_empl_id = ?)
                        """, f.historyId(), f.employeeId(),
                        f.concurrentHistoryAId(), f.concurrentEmployeeId(),
                        f.concurrentHistoryBId(), f.concurrentEmployeeId());
                delete(connection, """
                        DELETE FROM datos.empleados
                        WHERE (empl_id = ? AND empl_email = ?)
                           OR (empl_id = ? AND empl_email = ?)
                        """, f.employeeId(), f.employeeEmail(),
                        f.concurrentEmployeeId(), "qa-concurrent-" + f.token() + "@" + QA_EMAIL_DOMAIN);
                delete(connection, "DELETE FROM datos.departamentos WHERE (dpto_id = ? AND dpto_nombre = ?)"
                                + " OR (dpto_id = ? AND dpto_nombre = ?)",
                        f.departmentAId(), f.departmentAName(), f.departmentBId(), f.departmentBName());
                delete(connection, """
                        DELETE FROM datos.localizaciones
                        WHERE (localiz_id = ? AND localiz_direccion = ?)
                           OR (localiz_id = ? AND localiz_direccion = ?)
                        """, f.locationAId(), f.locationAAddress(), f.locationBId(), f.locationBAddress());
                delete(connection, """
                        DELETE FROM datos.ciudades
                        WHERE (ciud_id = ? AND ciud_nombre = ?)
                           OR (ciud_id = ? AND ciud_nombre = ?)
                        """, f.cityAId(), f.cityAName(), f.cityBId(), f.cityBName());
                delete(connection, "DELETE FROM datos.paises WHERE pais_id = ? AND pais_nombre = ?",
                        f.countryId(), f.countryName());
                delete(connection, "DELETE FROM datos.cargos WHERE cargo_id = ? AND cargo_nombre = ?",
                        f.jobId(), f.jobName());
                connection.commit();
            } catch (SQLException ex) {
                connection.rollback();
                throw ex;
            }
        }
        assertNoRows(database, "paises", "pais_id", f.countryId());
        assertNoRows(database, "ciudades", "ciud_id", f.cityAId(), f.cityBId());
        assertNoRows(database, "localizaciones", "localiz_id", f.locationAId(), f.locationBId());
        assertNoRows(database, "departamentos", "dpto_id", f.departmentAId(), f.departmentBId());
        assertNoRows(database, "cargos", "cargo_id", f.jobId());
        assertNoRows(database, "empleados", "empl_id", f.employeeId(), f.concurrentEmployeeId());
        assertNoRows(database, "historico", "emphist_id",
                f.historyId(), f.concurrentHistoryAId(), f.concurrentHistoryBId());
        System.out.println("Generated PostgreSQL fixture deletion verified.");
    }

    private static void delete(Connection connection, String sql, Object... values) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(sql)) {
            for (int i = 0; i < values.length; i++) {
                statement.setObject(i + 1, values[i]);
            }
            statement.executeUpdate();
        }
    }

    private static void assertNoRows(
            DatabaseSettings database, String table, String column, int... ids) throws SQLException {
        String placeholders = String.join(",", java.util.Collections.nCopies(ids.length, "?"));
        try (Connection connection = DriverManager.getConnection(
                database.url(), database.user(), database.password());
             PreparedStatement statement = connection.prepareStatement(
                     "SELECT count(*) FROM datos." + table + " WHERE " + column + " IN (" + placeholders + ")")) {
            for (int i = 0; i < ids.length; i++) {
                statement.setInt(i + 1, ids[i]);
            }
            try (ResultSet result = statement.executeQuery()) {
                assertTrue(result.next());
                assertEquals(0, result.getInt(1), "Generated test rows should be deleted from " + table);
            }
        }
    }

    private static int availableId(Connection connection, String table, Set<Integer> generated)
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
            int candidate = ThreadLocalRandom.current().nextInt(1_000_000_000, Integer.MAX_VALUE);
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

    private static int availablePort() throws IOException {
        try (ServerSocket socket = new ServerSocket(0, 1, InetAddress.getLoopbackAddress())) {
            return socket.getLocalPort();
        }
    }

    private static Process startServer(int port, Path log, DatabaseSettings database) throws Exception {
        String javaExecutable = System.getProperty("os.name").startsWith("Windows") ? "java.exe" : "java";
        ProcessBuilder builder = new ProcessBuilder(
                Path.of(System.getProperty("java.home"), "bin", javaExecutable).toString(),
                "-cp", serverClasspath(), ServerMain.class.getName());
        builder.environment().put("RH_SERVER_HOST", "127.0.0.1");
        builder.environment().put("RH_SERVER_PORT", Integer.toString(port));
        if (!database.configFile().isBlank()) {
            builder.environment().put("RH_CONFIG_FILE", database.configFile());
        }
        builder.redirectErrorStream(true);
        builder.redirectOutput(log.toFile());
        return builder.start();
    }

    private static String serverClasspath() throws Exception {
        LinkedHashSet<String> locations = new LinkedHashSet<>();
        addCodeLocation(locations, ServerMain.class);
        addCodeLocation(locations, Request.class);
        addCodeLocation(locations, SocketClient.class);
        addCodeLocation(locations, Driver.class);
        addCodeLocation(locations, ObjectMapper.class);
        addCodeLocation(locations, JsonFactory.class);
        addCodeLocation(locations, JsonInclude.class);
        return String.join(File.pathSeparator, locations);
    }

    private static void addCodeLocation(Set<String> locations, Class<?> type) throws Exception {
        locations.add(Path.of(type.getProtectionDomain().getCodeSource().getLocation().toURI())
                .toAbsolutePath().normalize().toString());
    }

    private static SocketClient awaitServer(Process server, Path log, int port) throws Exception {
        long deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(30);
        IOException lastFailure = null;
        while (System.nanoTime() < deadline) {
            if (!server.isAlive()) {
                throw new AssertionError("Server startup failed: " + Files.readString(log));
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
                + "; log: " + Files.readString(log));
    }

    private static void stopServer(Process server) throws InterruptedException {
        server.destroy();
        if (!server.waitFor(5, TimeUnit.SECONDS)) {
            server.destroyForcibly().waitFor(5, TimeUnit.SECONDS);
        }
    }

    private static void assertSuccess(Response response) {
        assertNotNull(response);
        assertTrue(response.success(), "Expected success, got " + response.code());
    }

    private static void assertError(String code, Response response) {
        assertNotNull(response);
        assertTrue(!response.success(), "Expected " + code + ", got success.");
        assertEquals(code, response.code());
    }

    private record DatabaseSettings(String url, String user, String password, String configFile) {
    }

    private record Fixture(
            String token,
            int countryId,
            int cityAId,
            int cityBId,
            int locationAId,
            int locationBId,
            int departmentAId,
            int departmentBId,
            int jobId,
            int employeeId,
            int invalidReferenceEmployeeId,
            int missingEmployeeId,
            int concurrentEmployeeId,
            int historyId,
            int secondHistoryId,
            int concurrentHistoryAId,
            int concurrentHistoryBId,
            int unusedDepartmentId,
            String countryName,
            String cityAName,
            String cityBName,
            String locationAAddress,
            String locationBAddress,
            String departmentAName,
            String departmentBName,
            String jobName,
            String employeeName,
            String employeeEmail,
            LocalDate birthDate,
            java.math.BigDecimal salary,
            java.math.BigDecimal commission,
            java.math.BigDecimal jobMinimum,
            java.math.BigDecimal jobMaximum) {

        static Fixture allocate(Connection connection) throws SQLException {
            String token = UUID.randomUUID().toString().replace("-", "");
            Set<Integer> generated = new LinkedHashSet<>();
            int country = availableId(connection, "paises", generated);
            int cityA = availableId(connection, "ciudades", generated);
            int cityB = availableId(connection, "ciudades", generated);
            int locationA = availableId(connection, "localizaciones", generated);
            int locationB = availableId(connection, "localizaciones", generated);
            int departmentA = availableId(connection, "departamentos", generated);
            int departmentB = availableId(connection, "departamentos", generated);
            int job = availableId(connection, "cargos", generated);
            int employee = availableId(connection, "empleados", generated);
            int invalidEmployee = availableId(connection, "empleados", generated);
            int missingEmployee = availableId(connection, "empleados", generated);
            int concurrentEmployee = availableId(connection, "empleados", generated);
            int history = availableId(connection, "historico", generated);
            int secondHistory = availableId(connection, "historico", generated);
            int concurrentHistoryA = availableId(connection, "historico", generated);
            int concurrentHistoryB = availableId(connection, "historico", generated);
            int unusedDepartment = availableId(connection, "departamentos", generated);
            int years = ThreadLocalRandom.current().nextInt(25, 45);
            int days = ThreadLocalRandom.current().nextInt(0, 365);
            java.math.BigDecimal salary = java.math.BigDecimal.valueOf(
                    ThreadLocalRandom.current().nextInt(45_000, 65_001)).setScale(2);
            java.math.BigDecimal commission = java.math.BigDecimal.valueOf(
                    ThreadLocalRandom.current().nextInt(0, 2_001)).setScale(2);
            return new Fixture(token, country, cityA, cityB, locationA, locationB,
                    departmentA, departmentB, job, employee, invalidEmployee, missingEmployee,
                    concurrentEmployee, history, secondHistory, concurrentHistoryA, concurrentHistoryB,
                    unusedDepartment, "QA-" + token + "' OR 'x'='x",
                    "QA-CITY-A-" + token, "QA-CITY-B-" + token,
                    "QA-ADDRESS-A-" + token, "QA-ADDRESS-B-" + token,
                    "QA-DEPT-A-" + token, "QA-DEPT-B-" + token, "QA-JOB-" + token,
                    "QA-EMP-" + token, "qa-" + token + "@" + QA_EMAIL_DOMAIN,
                    LocalDate.now().minusYears(years).minusDays(days), salary, commission,
                    new java.math.BigDecimal("1000.00"), new java.math.BigDecimal("200000.00"));
        }

        String idsSummary() {
            return "country=" + countryId + ", cityA=" + cityAId + ", cityB=" + cityBId
                    + ", locationA=" + locationAId + ", locationB=" + locationBId
                    + ", departmentA=" + departmentAId + ", departmentB=" + departmentBId
                    + ", job=" + jobId + ", employee=" + employeeId
                    + ", concurrentEmployee=" + concurrentEmployeeId
                    + ", history=" + historyId + ", concurrentHistories="
                    + concurrentHistoryAId + "/" + concurrentHistoryBId;
        }
    }
}
