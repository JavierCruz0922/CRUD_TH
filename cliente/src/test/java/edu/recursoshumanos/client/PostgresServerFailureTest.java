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
import java.util.LinkedHashSet;
import java.util.UUID;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Assumptions;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.Timeout;
import org.junit.jupiter.api.io.TempDir;

class PostgresServerFailureTest {
    @TempDir
    Path temporaryDirectory;

    @Test
    @Timeout(value = 30, unit = TimeUnit.SECONDS)
    void serverStopsWithoutDatabaseAndReturnsErrorOnPermissionFailure() throws Exception {
        Assumptions.assumeTrue(PostgresTestSupport.integrationEnabled(),
                "Integration is opt-in; configure an isolated test instance before enabling it.");
        PostgresTestSupport.DatabaseSettings database = PostgresTestSupport.readDatabaseSettings();
        verifyDatabaseUnavailable(database);
        verifyPermissionFailure(database);
    }

    private void verifyDatabaseUnavailable(PostgresTestSupport.DatabaseSettings database) throws Exception {
        int unavailablePort = PostgresTestSupport.availablePort();
        int serverPort = PostgresTestSupport.availablePort();
        Path serverLog = temporaryDirectory.resolve("database-unavailable.log");
        Process server = PostgresTestSupport.startServer(serverPort, serverLog, database, null,
                "jdbc:postgresql://127.0.0.1:" + unavailablePort + "/recursos_humanos", null);
        try {
            assertTrue(server.waitFor(15, TimeUnit.SECONDS),
                    "Server should terminate promptly when PostgreSQL cannot be reached.");
            assertEquals(1, server.exitValue());
            assertTrue(PostgresTestSupport.readLog(serverLog).contains("No se pudo iniciar el servidor"));
        } finally {
            if (server.isAlive()) {
                PostgresTestSupport.stopServer(server);
            }
        }
    }

    private void verifyPermissionFailure(PostgresTestSupport.DatabaseSettings database) throws Exception {
        String token = UUID.randomUUID().toString().replace("-", "");
        int countryId;
        try (Connection connection = DriverManager.getConnection(
                database.url(), database.user(), database.password())) {
            connection.setReadOnly(true);
            PostgresTestSupport.assertExpectedDatabase(connection);
            countryId = PostgresTestSupport.availableId(connection, "paises", new LinkedHashSet<>());
        }

        int port = PostgresTestSupport.availablePort();
        Path serverLog = temporaryDirectory.resolve("permission-failure.log");
        String countryName = "QA-DENIED-" + token;
        Process server = PostgresTestSupport.startServer(
                port, serverLog, database, "country-insert-denied", null, null);
        try (SocketClient client = PostgresTestSupport.awaitServer(server, serverLog, port)) {
            ObjectNode payload = PostgresTestSupport.JSON.createObjectNode()
                    .put("paisId", countryId)
                    .put("nombre", countryName);
            Response response = client.send("INSERT_PAIS", payload);
            if (response.success()) {
                deleteGeneratedCountry(database, countryId, countryName);
            }
            assertFalse(response.success(), "Permission injection returned " + response.code()
                    + "; server log: " + PostgresTestSupport.readLog(serverLog));
            assertEquals("TRANSACTION_FAILED", response.code(), response.message());
            assertTrue(PostgresTestSupport.readLog(serverLog)
                            .contains("Synthetic test fault injected: country-insert-denied"),
                    "The test-only JDBC fault was not activated.");
            assertTrue(client.send("EXIT", PostgresTestSupport.JSON.createObjectNode()).success());
        } finally {
            PostgresTestSupport.stopServer(server);
        }

        try (Connection connection = DriverManager.getConnection(
                database.url(), database.user(), database.password());
             PreparedStatement statement = connection.prepareStatement(
                     "SELECT 1 FROM datos.paises WHERE pais_id = ? AND pais_nombre = ?")) {
            statement.setInt(1, countryId);
            statement.setString(2, countryName);
            try (ResultSet result = statement.executeQuery()) {
                assertFalse(result.next(), "Injected permission failure must not persist a country row.");
            }
        }
    }

    private static void deleteGeneratedCountry(
            PostgresTestSupport.DatabaseSettings database, int countryId, String countryName) throws Exception {
        try (Connection connection = DriverManager.getConnection(
                database.url(), database.user(), database.password());
             PreparedStatement statement = connection.prepareStatement("""
                     DELETE FROM datos.paises WHERE pais_id = ? AND pais_nombre = ?
                     """)) {
            statement.setInt(1, countryId);
            statement.setString(2, countryName);
            statement.executeUpdate();
        }
    }
}
