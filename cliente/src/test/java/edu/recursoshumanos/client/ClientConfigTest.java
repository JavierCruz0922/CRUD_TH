package edu.recursoshumanos.client;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ClientConfigTest {
    @TempDir
    Path userHome;

    @Test
    void savesAndLoadsEndpointPreferencesWithoutCredentials() throws Exception {
        ClientConfig.savePreferences(new ClientConfig("127.0.0.1", 5057), userHome);

        ClientConfig loaded = ClientConfig.load(Map.of(), userHome);
        String saved = Files.readString(userHome.resolve(".crud-th").resolve("client.properties"));

        assertEquals(new ClientConfig("127.0.0.1", 5057), loaded);
        assertTrue(saved.contains("client.host=127.0.0.1"));
        assertTrue(saved.contains("client.port=5057"));
        assertFalse(saved.contains("password"));
    }

    @Test
    void environmentOverridesPrivateFileAndSavedPreferences() throws Exception {
        Path configFile = userHome.resolve("private-client.properties");
        Files.writeString(configFile, "client.host=192.0.2.10\nclient.port=5051\n");
        ClientConfig.savePreferences(new ClientConfig("127.0.0.1", 5057), userHome);

        ClientConfig loaded = ClientConfig.load(Map.of(
                "RH_CLIENT_CONFIG_FILE", configFile.toString(),
                "RH_CLIENT_HOST", "127.0.0.1",
                "RH_CLIENT_PORT", "5059"), userHome);

        assertEquals(new ClientConfig("127.0.0.1", 5059), loaded);
        assertTrue(ClientConfig.hasEnvironmentOverride(Map.of("RH_CLIENT_PORT", "5059")));
        assertTrue(ClientConfig.hasEnvironmentOverride(
                Map.of("RH_CLIENT_CONFIG_FILE", configFile.toString())));
    }

    @Test
    void privateConfigTakesPrecedenceOverSavedPreferences() throws Exception {
        Path configFile = userHome.resolve("private-client.properties");
        Files.writeString(configFile, "client.host=localhost\nclient.port=5051\n");
        ClientConfig.savePreferences(new ClientConfig("127.0.0.1", 5057), userHome);

        ClientConfig loaded = ClientConfig.load(Map.of(
                "RH_CLIENT_CONFIG_FILE", configFile.toString()), userHome);

        assertEquals(new ClientConfig("localhost", 5051), loaded);
    }

    @Test
    void rejectsBlankHostAndInvalidPort() {
        assertThrows(IllegalArgumentException.class, () -> new ClientConfig(" ", 5050));
        assertThrows(IllegalArgumentException.class, () -> new ClientConfig("localhost", 65536));
    }
}
