package edu.recursoshumanos.server;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Properties;

record ServerConfig(String host, int port, String jdbcUrl, String dbUser, String dbPassword) {
    static ServerConfig load() throws IOException {
        Properties properties = new Properties();
        String configPath = System.getenv("RH_CONFIG_FILE");
        if (configPath != null && !configPath.isBlank()) {
            try (InputStream input = Files.newInputStream(Path.of(configPath))) {
                properties.load(input);
            }
        }
        String host = setting("RH_SERVER_HOST", properties, "server.host", "127.0.0.1");
        int port = parsePort(setting("RH_SERVER_PORT", properties, "server.port", "5050"));
        String url = setting("RH_DB_URL", properties, "db.url",
                "jdbc:postgresql://localhost:5432/recursos_humanos");
        String user = setting("RH_DB_USER", properties, "db.user", "");
        String password = setting("RH_DB_PASSWORD", properties, "db.password", "");
        if (user.isBlank() || password.isBlank()) {
            throw new IllegalArgumentException(
                    "Configure RH_DB_USER y RH_DB_PASSWORD (o un archivo privado RH_CONFIG_FILE).");
        }
        if (!url.startsWith("jdbc:postgresql:")) {
            throw new IllegalArgumentException("RH_DB_URL debe usar el driver PostgreSQL.");
        }
        return new ServerConfig(host, port, url, user, password);
    }

    private static String setting(String envName, Properties properties, String key, String fallback) {
        String value = System.getenv(envName);
        if (value != null && !value.isBlank()) {
            return value;
        }
        return properties.getProperty(key, fallback).trim();
    }

    private static int parsePort(String text) {
        try {
            int port = Integer.parseInt(text);
            if (port < 1 || port > 65535) {
                throw new IllegalArgumentException("El puerto debe estar entre 1 y 65535.");
            }
            return port;
        } catch (NumberFormatException ex) {
            throw new IllegalArgumentException("Puerto del servidor no válido.", ex);
        }
    }
}
