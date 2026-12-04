package edu.recursoshumanos.server;

import com.fasterxml.jackson.databind.JsonNode;
import edu.recursoshumanos.protocol.Response;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.LinkedHashMap;
import java.util.Map;

final class CatalogWriteService {
    private final ConnectionProvider connections;

    CatalogWriteService(ConnectionProvider connections) {
        this.connections = connections;
    }

    Response update(String requestId, String operation, JsonNode payload) throws SQLException {
        Definition definition = definition(operation);
        int id = positiveId(payload.get(definition.idField()), definition.idField());
        JsonNode changes = payload.get("cambios");
        if (changes == null || !changes.isObject() || changes.isEmpty()) {
            throw validation("cambios debe contener al menos un campo editable.");
        }

        Map<String, Object> values = new LinkedHashMap<>();
        var fields = changes.fieldNames();
        while (fields.hasNext()) {
            String field = fields.next();
            if (!definition.columns().containsKey(field)) {
                throw validation("El campo solicitado no es editable.");
            }
            values.put(field, normalize(field, changes.get(field)));
        }
        validateSalaryRange(operation, values);

        String assignments = values.keySet().stream()
                .map(field -> definition.columns().get(field) + " = ?")
                .collect(java.util.stream.Collectors.joining(", "));
        String sql = "UPDATE " + definition.table() + " SET " + assignments
                + " WHERE " + definition.idColumn() + " = ? RETURNING " + definition.returning();
        try (Connection connection = connections.open();
             PreparedStatement statement = connection.prepareStatement(sql)) {
            int parameter = 1;
            for (Object value : values.values()) {
                bind(statement, parameter++, value);
            }
            statement.setInt(parameter, id);
            try (ResultSet result = statement.executeQuery()) {
                if (!result.next()) {
                    throw new DomainException("NOT_FOUND", "Registro no encontrado.");
                }
                return Response.success(requestId, "Registro actualizado",
                        CatalogReadService.row(result));
            }
        }
    }

    private static Definition definition(String operation) {
        return switch (operation) {
            case "UPDATE_PAIS" -> new Definition("paisId", "datos.paises", "pais_id",
                    Map.of("nombre", "pais_nombre"),
                    "pais_id AS \"paisId\", pais_nombre AS nombre");
            case "UPDATE_CIUDAD" -> new Definition("ciudadId", "datos.ciudades", "ciud_id",
                    Map.of("nombre", "ciud_nombre", "paisId", "ciud_pais_id"),
                    "ciud_id AS \"ciudadId\", ciud_pais_id AS \"paisId\", ciud_nombre AS nombre");
            case "UPDATE_LOCALIZACION" -> new Definition(
                    "localizacionId", "datos.localizaciones", "localiz_id",
                    Map.of("direccion", "localiz_direccion", "ciudadId", "localiz_ciudad_id"),
                    "localiz_id AS \"localizacionId\", localiz_ciudad_id AS \"ciudadId\", "
                            + "localiz_direccion AS direccion");
            case "UPDATE_DEPARTAMENTO" -> new Definition(
                    "departamentoId", "datos.departamentos", "dpto_id",
                    Map.of("nombre", "dpto_nombre", "localizacionId", "dpto_localiz_id"),
                    "dpto_id AS \"departamentoId\", dpto_localiz_id AS \"localizacionId\", "
                            + "dpto_nombre AS nombre");
            case "UPDATE_CARGO" -> new Definition("cargoId", "datos.cargos", "cargo_id",
                    Map.of("nombre", "cargo_nombre",
                            "sueldoMinimo", "cargo_sueldo_minimo",
                            "sueldoMaximo", "cargo_sueldo_maximo"),
                    "cargo_id AS \"cargoId\", cargo_nombre AS nombre, "
                            + "cargo_sueldo_minimo AS \"sueldoMinimo\", "
                            + "cargo_sueldo_maximo AS \"sueldoMaximo\"");
            default -> throw new DomainException("UNSUPPORTED_OPERATION", "Operación no admitida.");
        };
    }

    private static Object normalize(String field, JsonNode value) {
        if (value == null || value.isNull()) {
            throw validation(field + " no admite valor nulo.");
        }
        return switch (field) {
            case "nombre" -> text(value, field, 100);
            case "direccion" -> text(value, field, 200);
            case "paisId", "ciudadId", "localizacionId" -> positiveId(value, field);
            case "sueldoMinimo", "sueldoMaximo" -> money(value, field);
            default -> throw validation("El campo solicitado no es editable.");
        };
    }

    private static String text(JsonNode value, String field, int maximum) {
        if (!value.isTextual() || value.textValue().isBlank()
                || value.textValue().length() > maximum) {
            throw validation(field + " es obligatorio y admite hasta " + maximum + " caracteres.");
        }
        return value.textValue();
    }

    private static int positiveId(JsonNode value, String field) {
        if (value == null || !value.isIntegralNumber() || !value.canConvertToInt()
                || value.intValue() <= 0) {
            throw validation(field + " debe ser un entero positivo.");
        }
        return value.intValue();
    }

    private static BigDecimal money(JsonNode value, String field) {
        try {
            if (!value.isNumber() && !value.isTextual()) {
                throw new NumberFormatException();
            }
            BigDecimal amount = new BigDecimal(value.asText()).setScale(2, RoundingMode.UNNECESSARY);
            if (amount.precision() > 12 || amount.signum() < 0) {
                throw validation(field + " debe ser no negativo y caber en NUMERIC(12,2).");
            }
            return amount;
        } catch (NumberFormatException | ArithmeticException ex) {
            throw validation(field + " debe ser un decimal con máximo dos cifras decimales.");
        }
    }

    private static void validateSalaryRange(String operation, Map<String, Object> values) {
        if (!operation.equals("UPDATE_CARGO")
                || !values.containsKey("sueldoMinimo") || !values.containsKey("sueldoMaximo")) {
            return;
        }
        BigDecimal minimum = (BigDecimal) values.get("sueldoMinimo");
        BigDecimal maximum = (BigDecimal) values.get("sueldoMaximo");
        if (minimum.compareTo(maximum) > 0) {
            throw validation("sueldoMaximo no puede ser menor que sueldoMinimo.");
        }
    }

    private static void bind(PreparedStatement statement, int parameter, Object value) throws SQLException {
        if (value instanceof Integer number) {
            statement.setInt(parameter, number);
        } else if (value instanceof String text) {
            statement.setString(parameter, text);
        } else if (value instanceof BigDecimal amount) {
            statement.setBigDecimal(parameter, amount);
        } else {
            throw new IllegalStateException("Tipo de actualización de catálogo no permitido.");
        }
    }

    private static DomainException validation(String message) {
        return new DomainException("VALIDATION_ERROR", message);
    }

    private record Definition(String idField, String table, String idColumn,
                              Map<String, String> columns, String returning) {
    }
}
