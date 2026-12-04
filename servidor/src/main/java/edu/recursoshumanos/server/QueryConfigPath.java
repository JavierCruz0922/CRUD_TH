package edu.recursoshumanos.server;

import java.nio.file.Files;
import java.nio.file.Path;
import java.util.Map;

final class QueryConfigPath {
    private QueryConfigPath() {
    }

    static Path resolve(Map<String, String> environment, Path workingDirectory) {
        String configuredPath = environment.get("RH_QUERIES_FILE");
        if (configuredPath != null && !configuredPath.isBlank()) {
            return workingDirectory.resolve(configuredPath).toAbsolutePath().normalize();
        }
        Path current = workingDirectory.toAbsolutePath().normalize();
        while (current != null) {
            Path candidate = current.resolve("config").resolve("consultas.json");
            if (Files.isRegularFile(candidate)) {
                return candidate;
            }
            current = current.getParent();
        }
        throw new IllegalArgumentException(
                "No se encontró config/consultas.json; configure RH_QUERIES_FILE si usa otra ruta.");
    }
}
