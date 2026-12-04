package edu.recursoshumanos.server;

import static org.junit.jupiter.api.Assertions.assertEquals;
import java.io.IOException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.assertThrows;

class ServerConfigTest {
    @Test
    void discoversPrivateConfigAboveModuleWorkingDirectory(@TempDir Path projectRoot) throws IOException {
        Path configDirectory = Files.createDirectories(projectRoot.resolve("config"));
        Path moduleDirectory = Files.createDirectories(projectRoot.resolve("servidor"));
        Files.writeString(configDirectory.resolve("servidor.properties"), """
                server.host=127.0.0.1
                server.port=5051
                db.url=jdbc:postgresql://localhost:5432/test_db
                db.user=test_user
                db.password=test_password
                """);

        ServerConfig config = ServerConfig.load(Map.of(), moduleDirectory, projectRoot.resolve("home"));

        assertEquals("127.0.0.1", config.host());
        assertEquals(5051, config.port());
        assertEquals("jdbc:postgresql://localhost:5432/test_db", config.jdbcUrl());
        assertEquals("test_user", config.dbUser());
        assertEquals("test_password", config.dbPassword());
    }

    @Test
    void environmentCredentialsOverridePrivateConfig(@TempDir Path projectRoot) throws IOException {
        Path configDirectory = Files.createDirectories(projectRoot.resolve("config"));
        Path configFile = configDirectory.resolve("servidor.properties");
        Files.writeString(configFile, """
                db.user=file_user
                db.password=file_password
                """);
        Map<String, String> environment = Map.of(
                "RH_CONFIG_FILE", configFile.toString(),
                "RH_DB_USER", "environment_user",
                "RH_DB_PASSWORD", "environment_password");

        ServerConfig config = ServerConfig.load(environment, projectRoot, projectRoot.resolve("home"));

        assertEquals("environment_user", config.dbUser());
        assertEquals("environment_password", config.dbPassword());
    }

    @Test
    void guiEndpointPreferencesOverridePrivateEndpointButNotDatabaseCredentials(
            @TempDir Path projectRoot) throws IOException {
        Path configDirectory = Files.createDirectories(projectRoot.resolve("config"));
        Path configFile = configDirectory.resolve("servidor.properties");
        Files.writeString(configFile, """
                server.host=127.0.0.1
                server.port=5051
                db.url=jdbc:postgresql://localhost:5432/test_db
                db.user=test_user
                db.password=test_password
                """);
        Path userHome = projectRoot.resolve("home");
        ServerEndpointSettings.savePreferences("localhost", 5057, userHome);

        ServerConfig config = ServerConfig.load(Map.of(), projectRoot, userHome);

        assertEquals("localhost", config.host());
        assertEquals(5057, config.port());
        assertEquals("test_user", config.dbUser());
        assertEquals("test_password", config.dbPassword());
    }

    @Test
    void environmentEndpointOverridesGuiPreferences(@TempDir Path projectRoot) throws IOException {
        Path userHome = projectRoot.resolve("home");
        ServerEndpointSettings.savePreferences("localhost", 5057, userHome);

        ServerEndpointSettings endpoint = ServerEndpointSettings.resolve(Map.of(
                "RH_SERVER_HOST", "127.0.0.1",
                "RH_SERVER_PORT", "5059"), projectRoot, userHome);

        assertEquals("127.0.0.1", endpoint.host());
        assertEquals(5059, endpoint.port());
        assertEquals("RH_SERVER_HOST", endpoint.hostSource());
        assertEquals("RH_SERVER_PORT", endpoint.portSource());
    }

    @Test
    void refusesToPersistNonLoopbackEndpoint(@TempDir Path userHome) {
        assertThrows(IllegalArgumentException.class,
                () -> ServerEndpointSettings.validateLoopback("192.0.2.1"));
    }
}
