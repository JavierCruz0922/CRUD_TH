package edu.recursoshumanos.client;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import com.fasterxml.jackson.databind.node.ObjectNode;
import edu.recursoshumanos.protocol.Response;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDate;
import java.util.LinkedHashSet;
import java.util.Set;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

class PostgresRetirementAtomicityTest {
    private static final String EMAIL_DOMAIN = "example.invalid";

    @TempDir
    Path temporaryDirectory;

    @Test
    @Timeout(value = 120, unit = TimeUnit.SECONDS)
    void duplicateHistoryAndInjectedUpdateFailureRollbackAndCleanGeneratedRows() throws Exception {
        Assumptions.assumeTrue(PostgresTestSupport.integrationEnabled(),
                "Set RH_POSTGRES_INTEGRATION=true to write and clean synthetic PostgreSQL rows.");
        PostgresTestSupport.DatabaseSettings database = PostgresTestSupport.readDatabaseSettings();
        Fixture fixture = allocate(database);
        System.out.printf("Synthetic rollback test IDs: %s%n", fixture.idsSummary());

        try {
            verifyRollbackScenarios(database, fixture);
        } finally {
            cleanupGeneratedRows(database, fixture);
        }
    }

    private void verifyRollbackScenarios(
            PostgresTestSupport.DatabaseSettings database, Fixture fixture) throws Exception {
        int port = PostgresTestSupport.availablePort();
        Path serverLog = temporaryDirectory.resolve("retirement-server.log");
        Process server = PostgresTestSupport.startServer(port, serverLog, database, null, null, null);
        try (SocketClient client = PostgresTestSupport.awaitServer(server, serverLog, port)) {
            createCatalogs(client, fixture);
            assertSuccess(client.send("INSERT_EMPLEADO",
                    employeePayload(fixture.employeeAId(), fixture.emailA(), fixture)));
            assertSuccess(client.send("INSERT_EMPLEADO",
                    employeePayload(fixture.employeeBId(), fixture.emailB(), fixture)));

            assertSuccess(client.send("DELETE_EMPLEADO",
                    retirementPayload(fixture.employeeAId(), fixture.historyAId())));
            Response collision = client.send("DELETE_EMPLEADO",
                    retirementPayload(fixture.employeeBId(), fixture.historyAId()));
            assertError("DUPLICATE_KEY", collision);
            assertDatabaseState(database, fixture, fixture.employeeBId(), "S", 0);
            assertTrue(client.send("EXIT", PostgresTestSupport.JSON.createObjectNode()).success());
        } finally {
            PostgresTestSupport.stopServer(server);
        }

        int faultPort = PostgresTestSupport.availablePort();
        Path faultLog = temporaryDirectory.resolve("retirement-fault-server.log");
        Process faultServer = PostgresTestSupport.startServer(
                faultPort, faultLog, database, "retire-update", null, null);
        try (SocketClient client = PostgresTestSupport.awaitServer(faultServer, faultLog, faultPort)) {
            Response failedRetirement = client.send("DELETE_EMPLEADO",
                    retirementPayload(fixture.employeeBId(), fixture.historyBId()));
            assertError("TRANSACTION_FAILED", failedRetirement);
            assertTrue(client.send("EXIT", PostgresTestSupport.JSON.createObjectNode()).success());
        } finally {
            PostgresTestSupport.stopServer(faultServer);
        }
        assertDatabaseState(database, fixture, fixture.employeeBId(), "S", 0);
    }

    private static Fixture allocate(PostgresTestSupport.DatabaseSettings database) throws SQLException {
        Set<Integer> generated = new LinkedHashSet<>();
        try (Connection connection = DriverManager.getConnection(
                database.url(), database.user(), database.password())) {
            connection.setReadOnly(true);
            PostgresTestSupport.assertExpectedDatabase(connection);
            String token = UUID.randomUUID().toString().replace("-", "");
            return new Fixture(token,
                    PostgresTestSupport.availableId(connection, "paises", generated),
                    PostgresTestSupport.availableId(connection, "ciudades", generated),
                    PostgresTestSupport.availableId(connection, "localizaciones", generated),
                    PostgresTestSupport.availableId(connection, "departamentos", generated),
                    PostgresTestSupport.availableId(connection, "cargos", generated),
                    PostgresTestSupport.availableId(connection, "empleados", generated),
                    PostgresTestSupport.availableId(connection, "empleados", generated),
                    PostgresTestSupport.availableId(connection, "historico", generated),
                    PostgresTestSupport.availableId(connection, "historico", generated),
                    "QA-ROLLBACK-" + token,
                    "QA-CITY-" + token,
                    "QA-ADDRESS-" + token,
                    "QA-DEPT-" + token,
                    "QA-JOB-" + token,
                    "qa-a-" + token + "@" + EMAIL_DOMAIN,
                    "qa-b-" + token + "@" + EMAIL_DOMAIN);
        }
    }

    private static void createCatalogs(SocketClient client, Fixture f) throws Exception {
        assertSuccess(client.send("INSERT_PAIS", PostgresTestSupport.JSON.createObjectNode()
                .put("paisId", f.countryId()).put("nombre", f.countryName())));
        assertSuccess(client.send("INSERT_CIUDAD", PostgresTestSupport.JSON.createObjectNode()
                .put("ciudadId", f.cityId()).put("paisId", f.countryId()).put("nombre", f.cityName())));
        assertSuccess(client.send("INSERT_LOCALIZACION", PostgresTestSupport.JSON.createObjectNode()
                .put("localizacionId", f.locationId()).put("ciudadId", f.cityId())
                .put("direccion", f.address())));
        assertSuccess(client.send("INSERT_DEPARTAMENTO", PostgresTestSupport.JSON.createObjectNode()
                .put("departamentoId", f.departmentId()).put("nombre", f.departmentName())
                .put("localizacionId", f.locationId())));
        assertSuccess(client.send("INSERT_CARGO", PostgresTestSupport.JSON.createObjectNode()
                .put("cargoId", f.jobId()).put("nombre", f.jobName())
                .put("sueldoMinimo", "1000.00").put("sueldoMaximo", "200000.00")));
    }

    private static ObjectNode employeePayload(int employeeId, String email, Fixture f) {
        return PostgresTestSupport.JSON.createObjectNode()
                .put("empleadoId", employeeId)
                .put("primerNombre", "QA-EMP-" + f.token())
                .put("segundoNombre", "Rollback")
                .put("email", email)
                .put("fechaNacimiento", LocalDate.now().minusYears(30).toString())
                .put("sueldo", "50000.00")
                .put("comision", "100.00")
                .put("cargoId", f.jobId())
                .putNull("gerenteId")
                .put("departamentoId", f.departmentId());
    }

    private static ObjectNode retirementPayload(int employeeId, int historyId) {
        return PostgresTestSupport.JSON.createObjectNode()
                .put("empleadoId", employeeId).put("historicoId", historyId);
    }

    private static void assertDatabaseState(
            PostgresTestSupport.DatabaseSettings database, Fixture f,
            int employeeId, String active, int expectedHistoryCount) throws SQLException {
        try (Connection connection = DriverManager.getConnection(
                database.url(), database.user(), database.password());
             PreparedStatement employee = connection.prepareStatement("""
                     SELECT empl_activo FROM datos.empleados
                     WHERE empl_id = ? AND empl_email = ?
                     """);
             PreparedStatement history = connection.prepareStatement("""
                     SELECT count(*) FROM datos.historico WHERE emphist_empl_id = ?
                     """)) {
            employee.setInt(1, employeeId);
            employee.setString(2, employeeId == f.employeeAId() ? f.emailA() : f.emailB());
            try (ResultSet result = employee.executeQuery()) {
                assertTrue(result.next());
                assertEquals(active, result.getString(1));
            }
            history.setInt(1, employeeId);
            try (ResultSet result = history.executeQuery()) {
                assertTrue(result.next());
                assertEquals(expectedHistoryCount, result.getInt(1));
            }
        }
    }

    private static void cleanupGeneratedRows(
            PostgresTestSupport.DatabaseSettings database, Fixture f) throws SQLException {
        try (Connection connection = DriverManager.getConnection(
                database.url(), database.user(), database.password())) {
            connection.setAutoCommit(false);
            try {
                delete(connection, """
                        DELETE FROM datos.historico
                        WHERE (emphist_id = ? AND emphist_empl_id = ?)
                           OR (emphist_id = ? AND emphist_empl_id = ?)
                        """, f.historyAId(), f.employeeAId(), f.historyBId(), f.employeeBId());
                delete(connection, """
                        DELETE FROM datos.empleados
                        WHERE (empl_id = ? AND empl_email = ?)
                           OR (empl_id = ? AND empl_email = ?)
                        """, f.employeeAId(), f.emailA(), f.employeeBId(), f.emailB());
                delete(connection,
                        "DELETE FROM datos.departamentos WHERE dpto_id = ? AND dpto_nombre = ?",
                        f.departmentId(), f.departmentName());
                delete(connection,
                        "DELETE FROM datos.localizaciones WHERE localiz_id = ? AND localiz_direccion = ?",
                        f.locationId(), f.address());
                delete(connection,
                        "DELETE FROM datos.ciudades WHERE ciud_id = ? AND ciud_nombre = ?",
                        f.cityId(), f.cityName());
                delete(connection,
                        "DELETE FROM datos.paises WHERE pais_id = ? AND pais_nombre = ?",
                        f.countryId(), f.countryName());
                delete(connection,
                        "DELETE FROM datos.cargos WHERE cargo_id = ? AND cargo_nombre = ?",
                        f.jobId(), f.jobName());
                connection.commit();
            } catch (SQLException ex) {
                connection.rollback();
                throw ex;
            }
        }
        assertNoGeneratedRows(database, f);
    }

    private static void delete(Connection connection, String sql, Object... values) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(sql)) {
            for (int i = 0; i < values.length; i++) {
                statement.setObject(i + 1, values[i]);
            }
            statement.executeUpdate();
        }
    }

    private static void assertNoGeneratedRows(
            PostgresTestSupport.DatabaseSettings database, Fixture f) throws SQLException {
        try (Connection connection = DriverManager.getConnection(
                database.url(), database.user(), database.password())) {
            assertCount(connection, "SELECT count(*) FROM datos.historico WHERE emphist_empl_id IN (?, ?)",
                    f.employeeAId(), f.employeeBId());
            assertCount(connection, "SELECT count(*) FROM datos.empleados WHERE empl_id IN (?, ?)",
                    f.employeeAId(), f.employeeBId());
            assertCount(connection, "SELECT count(*) FROM datos.departamentos WHERE dpto_id = ?",
                    f.departmentId());
            assertCount(connection, "SELECT count(*) FROM datos.localizaciones WHERE localiz_id = ?",
                    f.locationId());
            assertCount(connection, "SELECT count(*) FROM datos.ciudades WHERE ciud_id = ?", f.cityId());
            assertCount(connection, "SELECT count(*) FROM datos.paises WHERE pais_id = ?", f.countryId());
            assertCount(connection, "SELECT count(*) FROM datos.cargos WHERE cargo_id = ?", f.jobId());
        }
    }

    private static void assertCount(Connection connection, String sql, int... ids) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(sql)) {
            for (int i = 0; i < ids.length; i++) {
                statement.setInt(i + 1, ids[i]);
            }
            try (ResultSet result = statement.executeQuery()) {
                assertTrue(result.next());
                assertEquals(0, result.getInt(1));
            }
        }
    }

    private static void assertSuccess(Response response) {
        assertTrue(response.success(), "Expected success, got " + response.code());
    }

    private static void assertError(String code, Response response) {
        assertFalse(response.success(), "Expected " + code + ", got success.");
        assertEquals(code, response.code());
    }

    private record Fixture(
            String token,
            int countryId,
            int cityId,
            int locationId,
            int departmentId,
            int jobId,
            int employeeAId,
            int employeeBId,
            int historyAId,
            int historyBId,
            String countryName,
            String cityName,
            String address,
            String departmentName,
            String jobName,
            String emailA,
            String emailB) {

        String idsSummary() {
            return "country=" + countryId + ", city=" + cityId + ", location=" + locationId
                    + ", department=" + departmentId + ", job=" + jobId
                    + ", employees=" + employeeAId + "/" + employeeBId
                    + ", histories=" + historyAId + "/" + historyBId;
        }
    }
}
