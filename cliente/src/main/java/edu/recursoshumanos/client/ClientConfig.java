package edu.recursoshumanos.client;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.Properties;

record ClientConfig(String host, int port) {
    private static final String PREFERENCES_DIRECTORY = ".crud-th";
    private static final String PREFERENCES_FILE = "client.properties";

    ClientConfig {
        if (host == null || host.isBlank()) {
            throw new IllegalArgumentException("RH_CLIENT_HOST no puede estar vacío.");
        }
        if (port < 1 || port > 65535) {
            throw new IllegalArgumentException("RH_CLIENT_PORT debe estar entre 1 y 65535.");
        }
    }

    static ClientConfig load() throws IOException {
        return load(System.getenv(), Path.of(System.getProperty("user.home")));
    }

    static ClientConfig load(Map<String, String> environment, Path userHome) throws IOException {
        Properties properties = new Properties();
        String configPath = environment.get("RH_CLIENT_CONFIG_FILE");
        if (configPath != null && !configPath.isBlank()) {
            try (InputStream input = Files.newInputStream(Path.of(configPath))) {
                properties.load(input);
            }
        }
        Properties preferences = loadPreferences(userHome);
        String host = setting("RH_CLIENT_HOST", environment, properties, preferences,
                "client.host", "127.0.0.1");
        String portText = setting("RH_CLIENT_PORT", environment, properties, preferences,
                "client.port", "5050");
        try {
            int port = Integer.parseInt(portText);
            return new ClientConfig(host, port);
        } catch (NumberFormatException ex) {
            throw new IllegalArgumentException("RH_CLIENT_PORT debe ser un entero entre 1 y 65535.", ex);
        }
    }

    static void savePreferences(ClientConfig config, Path userHome) throws IOException {
        Properties preferences = new Properties();
        preferences.setProperty("client.host", config.host());
        preferences.setProperty("client.port", Integer.toString(config.port()));
        Path path = preferencesPath(userHome);
        Files.createDirectories(path.getParent());
        try (var output = Files.newOutputStream(path)) {
            preferences.store(output, "Local client endpoint preferences");
        }
    }

    static boolean hasEnvironmentOverride(Map<String, String> environment) {
        return hasValue(environment.get("RH_CLIENT_HOST"))
                || hasValue(environment.get("RH_CLIENT_PORT"))
                || hasValue(environment.get("RH_CLIENT_CONFIG_FILE"));
    }

    private static Properties loadPreferences(Path userHome) throws IOException {
        Properties preferences = new Properties();
        Path path = preferencesPath(userHome);
        if (Files.isRegularFile(path)) {
            try (InputStream input = Files.newInputStream(path)) {
                preferences.load(input);
            }
        }
        return preferences;
    }

    private static Path preferencesPath(Path userHome) {
        return userHome.resolve(PREFERENCES_DIRECTORY).resolve(PREFERENCES_FILE);
    }

    private static String setting(String envName, Map<String, String> environment,
                                  Properties properties, Properties preferences,
                                  String key, String fallback) {
        String value = environment.get(envName);
        if (value != null && !value.isBlank()) {
            return value.trim();
        }
        return properties.getProperty(key,
                preferences.getProperty(key, fallback)).trim();
    }

    private static boolean hasValue(String value) {
        return value != null && !value.isBlank();
    }
}
