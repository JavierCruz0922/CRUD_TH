package edu.recursoshumanos.client;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import java.util.Map;
import org.junit.jupiter.api.Test;

class PostgresTestSupportTest {
    private static final String PRODUCTION_URL =
            "jdbc:postgresql://localhost:5432/recursos_humanos";

    @Test
    void requiresAnExplicitIsolatedDatabaseAcknowledgement() {
        Map<String, String> environment = testEnvironment(
                "jdbc:postgresql://127.0.0.1:5433/recursos_humanos", "false");

        assertThrows(IllegalStateException.class,
                () -> PostgresTestSupport.validateTestSettings(environment, PRODUCTION_URL, false));
    }

    @Test
    void requiresDedicatedTestCredentialsInsteadOfApplicationCredentials() {
        Map<String, String> environment = Map.of(
                "RH_POSTGRES_INTEGRATION", "true",
                "RH_POSTGRES_TEST_ISOLATED", "true");

        assertThrows(IllegalStateException.class,
                () -> PostgresTestSupport.validateTestSettings(environment, PRODUCTION_URL, false));
    }

    @Test
    void refusesTheConfiguredApplicationDatabaseEvenWhenOptedIn() {
        Map<String, String> environment = testEnvironment(
                "jdbc:postgresql://127.0.0.1:5432/recursos_humanos", "true");

        assertThrows(IllegalStateException.class,
                () -> PostgresTestSupport.validateTestSettings(environment, PRODUCTION_URL, false));
    }

    @Test
    void acceptsAnExplicitDistinctLoopbackTestInstance() {
        Map<String, String> environment = testEnvironment(
                "jdbc:postgresql://127.0.0.1:5433/recursos_humanos", "true");

        PostgresTestSupport.DatabaseSettings settings =
                PostgresTestSupport.validateTestSettings(environment, PRODUCTION_URL, false);

        assertEquals("jdbc:postgresql://127.0.0.1:5433/recursos_humanos", settings.url());
    }

    @Test
    void refusesRemotePostgresTargets() {
        Map<String, String> environment = testEnvironment(
                "jdbc:postgresql://db.example.invalid:5433/recursos_humanos", "true");

        assertThrows(IllegalStateException.class,
                () -> PostgresTestSupport.validateTestSettings(environment, PRODUCTION_URL, false));
    }

    private static Map<String, String> testEnvironment(String url, String isolated) {
        return Map.of(
                "RH_POSTGRES_INTEGRATION", "true",
                "RH_POSTGRES_TEST_ISOLATED", isolated,
                "RH_POSTGRES_TEST_URL", url,
                "RH_POSTGRES_TEST_USER", "synthetic_test_user",
                "RH_POSTGRES_TEST_PASSWORD", "synthetic_test_password");
    }
}
