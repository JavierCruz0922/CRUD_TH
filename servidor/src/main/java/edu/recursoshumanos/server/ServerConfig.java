package edu.recursoshumanos.server;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;
import java.util.Properties;

record ServerConfig(String host, int port, String jdbcUrl, String dbUser, String dbPassword) {
    static ServerConfig load() throws IOException {
        return load(System.getenv(), Path.of("").toAbsolutePath());
    }

    static ServerConfig load(Map<String, String> environment, Path workingDirectory) throws IOException {
        return load(environment, workingDirectory, Path.of(System.getProperty("user.home")));
    }

    static ServerConfig load(Map<String, String> environment, Path workingDirectory,
                             Path userHome) throws IOException {
        Properties properties = loadProperties(environment, workingDirectory);
        ServerEndpointSettings endpoint = ServerEndpointSettings.resolve(
                environment, workingDirectory, userHome);
        String url = setting("RH_DB_URL", environment, properties, "db.url",
                "jdbc:postgresql://localhost:5432/recursos_humanos");
        String user = setting("RH_DB_USER", environment, properties, "db.user", "");
        String password = setting("RH_DB_PASSWORD", environment, properties, "db.password", "");
        if (user.isBlank() || password.isBlank()) {
            throw new IllegalArgumentException(
                    "Configure RH_DB_USER y RH_DB_PASSWORD, o db.user y db.password en config/servidor.properties.");
        }
        if (!url.startsWith("jdbc:postgresql:")) {
            throw new IllegalArgumentException("RH_DB_URL debe usar el driver PostgreSQL.");
        }
        return new ServerConfig(endpoint.host(), endpoint.port(), url, user, password);
    }

    static Properties loadProperties(Map<String, String> environment, Path workingDirectory)
            throws IOException {
        Properties properties = new Properties();
        Path configFile = resolveConfigFile(environment.get("RH_CONFIG_FILE"), workingDirectory);
        if (configFile != null) {
            try (InputStream input = Files.newInputStream(configFile)) {
                properties.load(input);
            }
        }
        return properties;
    }

    private static Path resolveConfigFile(String configuredPath, Path workingDirectory) {
        if (configuredPath != null && !configuredPath.isBlank()) {
            return Path.of(configuredPath);
        }
        Path current = workingDirectory.toAbsolutePath().normalize();
        while (current != null) {
            Path candidate = current.resolve("config").resolve("servidor.properties");
            if (Files.isRegularFile(candidate)) {
                return candidate;
            }
            current = current.getParent();
        }
        return null;
    }

    private static String setting(String envName, Map<String, String> environment,
                                  Properties properties, String key, String fallback) {
        String value = environment.get(envName);
        if (value != null && !value.isBlank()) {
            return value;
        }
        return properties.getProperty(key, fallback).trim();
    }

    ServerConfig withEndpoint(String endpointHost, int endpointPort) {
        return new ServerConfig(endpointHost, endpointPort, jdbcUrl, dbUser, dbPassword);
    }
}
