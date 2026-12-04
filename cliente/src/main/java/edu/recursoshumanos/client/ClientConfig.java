package edu.recursoshumanos.client;

import java.io.IOException;
import java.io.InputStream;
import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Properties;

record ClientConfig(String host, int port) {
    static ClientConfig load() throws IOException {
        Properties properties = new Properties();
        String configPath = System.getenv("RH_CLIENT_CONFIG_FILE");
        if (configPath != null && !configPath.isBlank()) {
            try (InputStream input = Files.newInputStream(Path.of(configPath))) {
                properties.load(input);
            }
        }
        String host = setting("RH_CLIENT_HOST", properties, "client.host", "127.0.0.1");
        String portText = setting("RH_CLIENT_PORT", properties, "client.port", "5050");
        try {
            int port = Integer.parseInt(portText);
            if (port < 1 || port > 65535) {
                throw new NumberFormatException();
            }
            return new ClientConfig(host, port);
        } catch (NumberFormatException ex) {
            throw new IllegalArgumentException("RH_CLIENT_PORT debe estar entre 1 y 65535.");
        }
    }

    private static String setting(String envName, Properties properties, String key, String fallback) {
        String value = System.getenv(envName);
        if (value != null && !value.isBlank()) {
            return value;
        }
        return properties.getProperty(key, fallback).trim();
    }
}
