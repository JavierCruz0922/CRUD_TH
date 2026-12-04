package edu.recursoshumanos.server;

import java.io.IOException;
import java.io.InputStream;
import java.net.InetAddress;
import java.net.UnknownHostException;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.Properties;

record ServerEndpointSettings(String host, int port, String hostSource, String portSource) {
    private static final String PREFERENCES_DIRECTORY = ".crud-th";
    private static final String PREFERENCES_FILE = "server-listener.properties";

    static ServerEndpointSettings load() throws IOException {
        return resolve(System.getenv(), Path.of("").toAbsolutePath(),
                Path.of(System.getProperty("user.home")));
    }

    static ServerEndpointSettings resolve(Map<String, String> environment,
                                          Path workingDirectory, Path userHome) throws IOException {
        Properties config = ServerConfig.loadProperties(environment, workingDirectory);
        Properties preferences = loadPreferences(userHome);
        Setting hostSetting = setting(environment.get("RH_SERVER_HOST"),
                preferences.getProperty("server.host"), config.getProperty("server.host"),
                "127.0.0.1", "RH_SERVER_HOST", "GUI preferences", "server.properties", "default");
        Setting portSetting = setting(environment.get("RH_SERVER_PORT"),
                preferences.getProperty("server.port"), config.getProperty("server.port"),
                "5050", "RH_SERVER_PORT", "GUI preferences", "server.properties", "default");
        int port;
        try {
            port = Integer.parseInt(portSetting.value());
        } catch (NumberFormatException ex) {
            throw new IllegalArgumentException("Puerto del servidor no válido.", ex);
        }
        if (port < 1 || port > 65535) {
            throw new IllegalArgumentException("El puerto debe estar entre 1 y 65535.");
        }
        String host = hostSetting.value().trim();
        if (host.isBlank()) {
            throw new IllegalArgumentException("La IP de escucha no puede estar vacía.");
        }
        return new ServerEndpointSettings(host, port, hostSetting.source(), portSetting.source());
    }

    static void savePreferences(String host, int port, Path userHome) throws IOException {
        validateValues(host, port);
        Properties preferences = new Properties();
        preferences.setProperty("server.host", host.trim());
        preferences.setProperty("server.port", Integer.toString(port));
        Path path = preferencesPath(userHome);
        Files.createDirectories(path.getParent());
        try (var output = Files.newOutputStream(path)) {
            preferences.store(output, "Local TCP listener preferences; no database credentials");
        }
    }

    static void validateLoopback(String host) throws UnknownHostException {
        InetAddress address = InetAddress.getByName(host.trim());
        if (!address.isLoopbackAddress()) {
            throw new IllegalArgumentException("El servidor solo puede escuchar en una dirección loopback.");
        }
    }

    static boolean hasHostEnvironmentOverride(Map<String, String> environment) {
        return hasValue(environment.get("RH_SERVER_HOST"));
    }

    static boolean hasPortEnvironmentOverride(Map<String, String> environment) {
        return hasValue(environment.get("RH_SERVER_PORT"));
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

    private static Setting setting(String environment, String preference, String config,
                                   String fallback, String environmentSource,
                                   String preferenceSource, String configSource, String fallbackSource) {
        if (hasValue(environment)) {
            return new Setting(environment.trim(), environmentSource);
        }
        if (hasValue(preference)) {
            return new Setting(preference.trim(), preferenceSource);
        }
        if (hasValue(config)) {
            return new Setting(config.trim(), configSource);
        }
        return new Setting(fallback, fallbackSource);
    }

    private static void validateValues(String host, int port) {
        if (host == null || host.isBlank()) {
            throw new IllegalArgumentException("La IP de escucha no puede estar vacía.");
        }
        if (port < 1 || port > 65535) {
            throw new IllegalArgumentException("El puerto debe estar entre 1 y 65535.");
        }
    }

    private static boolean hasValue(String value) {
        return value != null && !value.isBlank();
    }

    private record Setting(String value, String source) {
    }
}
