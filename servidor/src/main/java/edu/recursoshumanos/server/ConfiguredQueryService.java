package edu.recursoshumanos.server;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import edu.recursoshumanos.protocol.ProtocolCodec;
import edu.recursoshumanos.protocol.Response;
import java.io.IOException;
import java.io.InputStream;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.Date;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.ResultSetMetaData;
import java.sql.SQLException;
import java.sql.Types;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Locale;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.atomic.AtomicReference;

final class ConfiguredQueryService {
    private static final ObjectMapper JSON = ProtocolCodec.mapper();
    private static final int DEFAULT_PAGE_SIZE = 25;
    private static final int MAX_PAGE = 1_000_000;
    private static final Set<String> QUERY_FIELDS = Set.of(
            "id", "nombre", "descripcion", "activo", "sql", "parametros",
            "ordenEstable", "maxFilas", "timeoutSegundos");
    private static final Set<String> PARAMETER_FIELDS = Set.of(
            "nombre", "tipo", "requerido", "posicion");

    private final ConnectionProvider connections;
    private final Path configurationPath;
    private final AtomicReference<Map<String, QueryDefinition>> activeQueries =
            new AtomicReference<>(Map.of());

    ConfiguredQueryService(ConnectionProvider connections, Path configurationPath) throws IOException {
        this.connections = connections;
        this.configurationPath = configurationPath.toAbsolutePath().normalize();
        reload();
    }

    synchronized void reload() throws IOException {
        JsonNode root;
        try (InputStream input = Files.newInputStream(configurationPath)) {
            root = JSON.readTree(input);
        } catch (JsonProcessingException ex) {
            throw new IllegalArgumentException("El JSON de consultas no es válido.", ex);
        }
        if (root == null || !root.isObject()
                || !root.path("version").canConvertToInt()
                || root.path("version").intValue() != 1
                || !root.path("consultas").isArray()
                || root.size() != 2) {
            throw new IllegalArgumentException(
                    "La configuración debe incluir version 1 y un arreglo consultas.");
        }
        Map<String, QueryDefinition> loaded = new LinkedHashMap<>();
        for (JsonNode node : root.path("consultas")) {
            if (loaded.size() >= 100) {
                throw new IllegalArgumentException("La configuración admite como máximo 100 consultas.");
            }
            QueryDefinition definition = parseDefinition(node);
            if (loaded.putIfAbsent(definition.id(), definition) != null) {
                throw new IllegalArgumentException("Hay IDs de consulta duplicados.");
            }
        }
        if (loaded.isEmpty()) {
            throw new IllegalArgumentException("La configuración debe incluir al menos una consulta.");
        }
        activeQueries.set(Collections.unmodifiableMap(new LinkedHashMap<>(loaded)));
    }

    Response list(String requestId) {
        ArrayNode queries = JSON.createArrayNode();
        for (QueryDefinition definition : activeQueries.get().values()) {
            if (!definition.active()) {
                continue;
            }
            ObjectNode query = JSON.createObjectNode()
                    .put("id", definition.id())
                    .put("nombre", definition.name())
                    .put("descripcion", definition.description())
                    .put("maxFilas", definition.maxRows());
            ArrayNode parameters = query.putArray("parametros");
            for (QueryParameter parameter : definition.parameters()) {
                parameters.add(JSON.createObjectNode()
                        .put("nombre", parameter.name())
                        .put("tipo", parameter.type().name())
                        .put("requerido", parameter.required()));
            }
            queries.add(query);
        }
        ObjectNode data = JSON.createObjectNode();
        data.set("consultas", queries);
        return Response.success(requestId, "Consultas disponibles", data);
    }

    Response execute(String requestId, JsonNode payload) throws SQLException {
        String queryId = requiredText(payload, "queryId", 32);
        QueryDefinition definition = activeQueries.get().get(queryId);
        if (definition == null || !definition.active()) {
            throw new DomainException("QUERY_NOT_FOUND", "La consulta no existe o está inactiva.");
        }
        ObjectNode parameters = parameters(payload);
        int page = optionalInt(payload, "page", 1, MAX_PAGE);
        int pageSize = optionalInt(payload, "pageSize",
                Math.min(DEFAULT_PAGE_SIZE, definition.maxRows()), definition.maxRows());
        if (pageSize > definition.maxRows()) {
            throw validation("pageSize excede el máximo configurado para la consulta.");
        }
        validateParameters(definition, parameters);
        long offset = (long) (page - 1) * pageSize;
        if (offset > Integer.MAX_VALUE) {
            throw validation("La página solicitada excede el rango permitido.");
        }

        String sql = definition.sql() + " LIMIT ? OFFSET ?";
        try (Connection connection = connections.open()) {
            connection.setReadOnly(true);
            if (!connection.isReadOnly()) {
                throw new SQLException("El controlador no confirmó el modo de solo lectura.");
            }
            connection.setAutoCommit(false);
            try (PreparedStatement statement = connection.prepareStatement(sql)) {
                statement.setQueryTimeout(definition.timeoutSeconds());
                int nextIndex = bindParameters(statement, definition, parameters);
                statement.setInt(nextIndex++, pageSize + 1);
                statement.setLong(nextIndex, offset);
                try (ResultSet result = statement.executeQuery()) {
                    ObjectNode data = readPage(result, definition, page, pageSize);
                    connection.commit();
                    Response response = Response.success(requestId, "Consulta ejecutada", data);
                    if (JSON.writeValueAsBytes(response).length > ProtocolCodec.MAX_MESSAGE_BYTES) {
                        return Response.error(requestId, "PAGE_TOO_LARGE",
                                "El resultado excede el límite de respuesta; reduzca pageSize.");
                    }
                    return response;
                }
            } catch (SQLException | RuntimeException ex) {
                rollback(connection, ex);
                if (ex instanceof SQLException sqlException && "57014".equals(sqlException.getSQLState())) {
                        throw new DomainException("QUERY_TIMEOUT",
                                "La consulta excedió el tiempo máximo configurado.");
                }
                if (ex instanceof SQLException sqlException) {
                    throw new DomainException("QUERY_FAILED",
                                "No fue posible ejecutar la consulta configurada.");
                }
                throw ex;
            }
        } catch (SQLException ex) {
            if ("57014".equals(ex.getSQLState())) {
                throw new DomainException("QUERY_TIMEOUT",
                        "La consulta excedió el tiempo máximo configurado.");
            }
            throw new DomainException("QUERY_FAILED",
                    "No fue posible ejecutar la consulta configurada.");
        } catch (JsonProcessingException ex) {
            throw new IllegalStateException("No se pudo medir el tamaño de la respuesta.", ex);
        }
    }

    private static ObjectNode readPage(ResultSet result, QueryDefinition definition,
                                       int page, int pageSize) throws SQLException {
        ResultSetMetaData metadata = result.getMetaData();
        int columnCount = metadata.getColumnCount();
        ArrayNode columns = JSON.createArrayNode();
        for (int i = 1; i <= columnCount; i++) {
            columns.add(JSON.createObjectNode()
                    .put("key", "c" + (i - 1))
                    .put("label", metadata.getColumnLabel(i))
                    .put("type", resultType(metadata.getColumnType(i))));
        }
        ArrayNode rows = JSON.createArrayNode();
        int count = 0;
        boolean hasMore = false;
        while (result.next()) {
            if (count == pageSize) {
                hasMore = true;
                break;
            }
            ArrayNode row = rows.addArray();
            for (int i = 1; i <= columnCount; i++) {
                appendValue(row, result, i);
            }
            count++;
        }
        ObjectNode data = JSON.createObjectNode()
                .put("queryId", definition.id())
                .put("page", page)
                .put("pageSize", pageSize)
                .put("hasMore", hasMore);
        data.set("columns", columns);
        data.set("rows", rows);
        return data;
    }

    private static String resultType(int jdbcType) {
        return switch (jdbcType) {
            case Types.TINYINT, Types.SMALLINT, Types.INTEGER, Types.BIGINT -> "INTEGER";
            case Types.NUMERIC, Types.DECIMAL, Types.FLOAT, Types.REAL, Types.DOUBLE -> "DECIMAL";
            case Types.DATE -> "DATE";
            case Types.TIMESTAMP, Types.TIMESTAMP_WITH_TIMEZONE -> "DATETIME";
            case Types.BOOLEAN, Types.BIT -> "BOOLEAN";
            default -> "STRING";
        };
    }

    private static void appendValue(ArrayNode row, ResultSet result, int index) throws SQLException {
        Object value = result.getObject(index);
        if (value == null) {
            row.addNull();
        } else if (value instanceof BigDecimal decimal) {
            row.add(decimal.toPlainString());
        } else if (value instanceof BigInteger integer) {
            row.add(integer);
        } else if (value instanceof Byte || value instanceof Short
                || value instanceof Integer || value instanceof Long) {
            row.add(((Number) value).longValue());
        } else if (value instanceof Float || value instanceof Double) {
            row.add(BigDecimal.valueOf(((Number) value).doubleValue()).toPlainString());
        } else if (value instanceof Date date) {
            row.add(date.toLocalDate().toString());
        } else if (value instanceof java.sql.Timestamp timestamp) {
            row.add(timestamp.toLocalDateTime().toString());
        } else if (value instanceof Boolean bool) {
            row.add(bool);
        } else {
            row.add(result.getString(index));
        }
    }

    private static int bindParameters(PreparedStatement statement, QueryDefinition definition,
                                      ObjectNode values) throws SQLException {
        int index = 1;
        for (QueryParameter parameter : definition.parameters()) {
            JsonNode value = values.get(parameter.name());
            if (value == null || value.isNull()) {
                statement.setNull(index++, parameter.type().sqlType());
                continue;
            }
            switch (parameter.type()) {
                case INTEGER -> statement.setInt(index++, value.intValue());
                case DECIMAL -> statement.setBigDecimal(index++, new BigDecimal(value.asText()));
                case STRING -> statement.setString(index++, value.textValue());
                case DATE -> statement.setDate(index++, Date.valueOf(LocalDate.parse(value.textValue())));
                case BOOLEAN -> statement.setBoolean(index++, value.booleanValue());
            }
        }
        return index;
    }

    private static void validateParameters(QueryDefinition definition, ObjectNode values) {
        Set<String> allowed = new HashSet<>();
        for (QueryParameter parameter : definition.parameters()) {
            allowed.add(parameter.name());
            JsonNode value = values.get(parameter.name());
            if (value == null) {
                if (parameter.required()) {
                    throw validation("Falta el parámetro requerido " + parameter.name() + ".");
                }
                continue;
            }
            if (value.isNull()) {
                if (parameter.required()) {
                    throw validation("El parámetro " + parameter.name() + " no puede ser nulo.");
                }
                continue;
            }
            boolean valid = switch (parameter.type()) {
                case INTEGER -> value.isIntegralNumber() && value.canConvertToInt();
                case DECIMAL -> value.isNumber() || value.isTextual() && isDecimal(value.textValue());
                case STRING -> value.isTextual() && value.textValue().length() <= 500;
                case DATE -> value.isTextual() && isDate(value.textValue());
                case BOOLEAN -> value.isBoolean();
            };
            if (!valid) {
                throw validation("El tipo del parámetro " + parameter.name() + " no es válido.");
            }
        }
        values.fieldNames().forEachRemaining(name -> {
            if (!allowed.contains(name)) {
                throw validation("Parámetro no reconocido: " + name + ".");
            }
        });
    }

    private static QueryDefinition parseDefinition(JsonNode node) {
        if (node == null || !node.isObject() || !hasOnlyFields(node, QUERY_FIELDS)) {
            throw new IllegalArgumentException("Cada consulta debe ser un objeto con campos permitidos.");
        }
        String id = configText(node, "id", 32);
        if (!id.matches("[A-Za-z][A-Za-z0-9_-]{0,31}")) {
            throw new IllegalArgumentException("El ID de consulta no tiene un formato permitido.");
        }
        String name = configText(node, "nombre", 120);
        String description = configText(node, "descripcion", 500);
        if (!node.path("activo").isBoolean()) {
            throw new IllegalArgumentException("Cada consulta debe definir activo como booleano.");
        }
        String sql = configText(node, "sql", 16_384);
        if (!node.path("parametros").isArray() || !node.path("ordenEstable").isArray()) {
            throw new IllegalArgumentException("Cada consulta debe definir parametros y ordenEstable como arreglos.");
        }
        List<QueryParameter> parameters = parseParameters(node.path("parametros"));
        List<String> order = new ArrayList<>();
        for (JsonNode column : node.path("ordenEstable")) {
            if (!column.isTextual()) {
                throw new IllegalArgumentException("ordenEstable solo admite nombres de columna.");
            }
            order.add(column.textValue());
        }
        int maxRows = requiredInt(node, "maxFilas", 1, 100);
        int timeout = requiredInt(node, "timeoutSegundos", 1, 30);
        ReadOnlySqlValidator.validate(sql, order, parameters.size());
        return new QueryDefinition(id, name, description, node.path("activo").booleanValue(),
                sql.trim(), List.copyOf(parameters), List.copyOf(order), maxRows, timeout);
    }

    private static List<QueryParameter> parseParameters(JsonNode nodes) {
        List<QueryParameter> parameters = new ArrayList<>();
        Set<String> names = new HashSet<>();
        Set<Integer> positions = new HashSet<>();
        for (JsonNode node : nodes) {
            if (!node.isObject() || !hasOnlyFields(node, PARAMETER_FIELDS)) {
                throw new IllegalArgumentException("Parámetro con estructura no permitida.");
            }
            String name = configText(node, "nombre", 64);
            if (!name.matches("[A-Za-z][A-Za-z0-9_]{0,63}") || !names.add(name)) {
                throw new IllegalArgumentException("Nombre de parámetro inválido o duplicado.");
            }
            QueryParameterType type;
            try {
                type = QueryParameterType.valueOf(configText(node, "tipo", 16).toUpperCase(Locale.ROOT));
            } catch (IllegalArgumentException ex) {
                throw new IllegalArgumentException("Tipo de parámetro no admitido.", ex);
            }
            if (!node.path("requerido").isBoolean()) {
                throw new IllegalArgumentException("Cada parámetro debe definir requerido como booleano.");
            }
            int position = requiredInt(node, "posicion", 1, 100);
            if (!positions.add(position)) {
                throw new IllegalArgumentException("Las posiciones de parámetros no pueden repetirse.");
            }
            parameters.add(new QueryParameter(name, type,
                    node.path("requerido").booleanValue(), position));
        }
        parameters.sort((left, right) -> Integer.compare(left.position(), right.position()));
        for (int i = 0; i < parameters.size(); i++) {
            if (parameters.get(i).position() != i + 1) {
                throw new IllegalArgumentException("Las posiciones de parámetros deben ser consecutivas.");
            }
        }
        return parameters;
    }

    private static boolean hasOnlyFields(JsonNode node, Set<String> allowed) {
        var fields = node.fieldNames();
        while (fields.hasNext()) {
            if (!allowed.contains(fields.next())) {
                return false;
            }
        }
        return true;
    }

    private static String configText(JsonNode node, String field, int maxLength) {
        JsonNode value = node.get(field);
        if (value == null || !value.isTextual() || value.textValue().isBlank()
                || value.textValue().length() > maxLength) {
            throw new IllegalArgumentException("El campo " + field + " es obligatorio o excede su longitud.");
        }
        return value.textValue().trim();
    }

    private static int requiredInt(JsonNode node, String field, int min, int max) {
        JsonNode value = node.get(field);
        if (value == null || !value.isIntegralNumber() || !value.canConvertToInt()
                || value.intValue() < min || value.intValue() > max) {
            throw new IllegalArgumentException("El campo " + field + " está fuera de rango.");
        }
        return value.intValue();
    }

    private static String requiredText(JsonNode payload, String field, int maxLength) {
        JsonNode value = payload.get(field);
        if (value == null || !value.isTextual() || value.textValue().isBlank()
                || value.textValue().length() > maxLength) {
            throw validation("Campo requerido o no válido: " + field + ".");
        }
        return value.textValue().trim();
    }

    private static ObjectNode parameters(JsonNode payload) {
        JsonNode node = payload.get("parameters");
        if (node == null) {
            return JSON.createObjectNode();
        }
        if (!node.isObject()) {
            throw validation("parameters debe ser un objeto JSON.");
        }
        return (ObjectNode) node;
    }

    private static int optionalInt(JsonNode payload, String field, int fallback, int max) {
        JsonNode value = payload.get(field);
        if (value == null) {
            return fallback;
        }
        if (!value.isIntegralNumber() || !value.canConvertToInt()
                || value.intValue() < 1 || value.intValue() > max) {
            throw validation(field + " está fuera de rango.");
        }
        return value.intValue();
    }

    private static boolean isDecimal(String value) {
        try {
            new BigDecimal(value);
            return true;
        } catch (NumberFormatException ex) {
            return false;
        }
    }

    private static boolean isDate(String value) {
        try {
            LocalDate.parse(value);
            return true;
        } catch (RuntimeException ex) {
            return false;
        }
    }

    private static void rollback(Connection connection, Exception cause) {
        try {
            connection.rollback();
        } catch (SQLException rollbackError) {
            cause.addSuppressed(rollbackError);
        }
    }

    private static DomainException validation(String message) {
        return new DomainException("VALIDATION_ERROR", message);
    }

    private record QueryDefinition(String id, String name, String description, boolean active,
                                   String sql, List<QueryParameter> parameters,
                                   List<String> stableOrder, int maxRows, int timeoutSeconds) {
    }

    private record QueryParameter(String name, QueryParameterType type, boolean required, int position) {
    }

    private enum QueryParameterType {
        INTEGER(Types.INTEGER),
        DECIMAL(Types.NUMERIC),
        STRING(Types.VARCHAR),
        DATE(Types.DATE),
        BOOLEAN(Types.BOOLEAN);

        private final int sqlType;

        QueryParameterType(int sqlType) {
            this.sqlType = sqlType;
        }

        int sqlType() {
            return sqlType;
        }
    }
}
