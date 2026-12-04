package edu.recursoshumanos.server;

import com.fasterxml.jackson.core.JsonProcessingException;
import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.ObjectMapper;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import edu.recursoshumanos.protocol.ProtocolCodec;
import edu.recursoshumanos.protocol.Response;
import java.math.BigDecimal;
import java.math.BigInteger;
import java.sql.Connection;
import java.sql.Date;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.ResultSetMetaData;
import java.sql.SQLException;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.ArrayList;
import java.util.List;

final class CatalogReadService {
    private static final ObjectMapper JSON = ProtocolCodec.mapper();
    private static final int DEFAULT_PAGE_SIZE = 25;
    private static final int MAX_PAGE_SIZE = 100;
    private static final int MAX_PAGE = 1_000_000;

    private final ConnectionProvider connections;

    CatalogReadService(ConnectionProvider connections) {
        this.connections = connections;
    }

    Response list(String requestId, String operation, JsonNode payload) throws SQLException {
        Page page = page(payload);
        Query query = switch (operation) {
            case "LIST_EMPLEADOS" -> employees(payload);
            case "LIST_PAISES" -> countries(payload);
            case "LIST_CIUDADES" -> cities(payload);
            case "LIST_LOCALIZACIONES" -> locations(payload);
            case "LIST_DEPARTAMENTOS" -> departments(payload);
            case "LIST_CARGOS" -> jobs(payload);
            case "LIST_HISTORICO" -> history(payload);
            default -> throw new DomainException("UNSUPPORTED_OPERATION", "Operación no admitida.");
        };
        return executePage(requestId, page, query);
    }

    Response select(String requestId, String operation, JsonNode payload) throws SQLException {
        return switch (operation) {
            case "SELECT_PAIS" -> selectById(requestId, payload, "paisId", """
                    SELECT pais_id AS "paisId", pais_nombre AS nombre
                    FROM datos.paises WHERE pais_id = ?
                    """);
            case "SELECT_CIUDAD" -> selectById(requestId, payload, "ciudadId", """
                    SELECT c.ciud_id AS "ciudadId", c.ciud_nombre AS nombre,
                           p.pais_id AS "paisId", p.pais_nombre AS pais
                    FROM datos.ciudades c JOIN datos.paises p ON p.pais_id = c.ciud_pais_id
                    WHERE c.ciud_id = ?
                    """);
            case "SELECT_LOCALIZACION" -> selectById(requestId, payload, "localizacionId", """
                    SELECT l.localiz_id AS "localizacionId", l.localiz_direccion AS direccion,
                           c.ciud_id AS "ciudadId", c.ciud_nombre AS ciudad,
                           p.pais_id AS "paisId", p.pais_nombre AS pais
                    FROM datos.localizaciones l
                    JOIN datos.ciudades c ON c.ciud_id = l.localiz_ciudad_id
                    JOIN datos.paises p ON p.pais_id = c.ciud_pais_id
                    WHERE l.localiz_id = ?
                    """);
            case "SELECT_DEPARTAMENTO" -> selectById(requestId, payload, "departamentoId", """
                    SELECT d.dpto_id AS "departamentoId", d.dpto_nombre AS nombre,
                           l.localiz_id AS "localizacionId", l.localiz_direccion AS direccion,
                           c.ciud_id AS "ciudadId", c.ciud_nombre AS ciudad,
                           p.pais_id AS "paisId", p.pais_nombre AS pais
                    FROM datos.departamentos d
                    JOIN datos.localizaciones l ON l.localiz_id = d.dpto_localiz_id
                    JOIN datos.ciudades c ON c.ciud_id = l.localiz_ciudad_id
                    JOIN datos.paises p ON p.pais_id = c.ciud_pais_id
                    WHERE d.dpto_id = ?
                    """);
            case "SELECT_CARGO" -> selectById(requestId, payload, "cargoId", """
                    SELECT cargo_id AS "cargoId", cargo_nombre AS nombre,
                           cargo_sueldo_minimo AS "sueldoMinimo", cargo_sueldo_maximo AS "sueldoMaximo"
                    FROM datos.cargos WHERE cargo_id = ?
                    """);
            case "SELECT_HISTORICO" -> selectById(requestId, payload, "historicoId", """
                    SELECT h.emphist_id AS "historicoId", h.emphist_empl_id AS "empleadoId",
                           e.empl_primer_nombre AS "primerNombre", e.empl_segundo_nombre AS "segundoNombre",
                           h.emphist_fecha_retiro AS "fechaRetiro",
                           c.cargo_id AS "cargoId", c.cargo_nombre AS cargo,
                           d.dpto_id AS "departamentoId", d.dpto_nombre AS departamento
                    FROM datos.historico h
                    JOIN datos.empleados e ON e.empl_id = h.emphist_empl_id
                    JOIN datos.cargos c ON c.cargo_id = h.emphist_cargo_id
                    JOIN datos.departamentos d ON d.dpto_id = h.emphist_dpto_id
                    WHERE h.emphist_id = ?
                    """);
            default -> throw new DomainException("UNSUPPORTED_OPERATION", "Operación no admitida.");
        };
    }

    private Response selectById(String requestId, JsonNode payload, String field, String sql)
            throws SQLException {
        int id = positiveId(payload, field);
        try (Connection connection = connections.open();
             PreparedStatement statement = connection.prepareStatement(sql)) {
            statement.setInt(1, id);
            try (ResultSet result = statement.executeQuery()) {
                if (!result.next()) {
                    throw new DomainException("NOT_FOUND", "Registro no encontrado.");
                }
                return Response.success(requestId, "Registro consultado", row(result));
            }
        }
    }

    private Query employees(JsonNode payload) {
        StringBuilder sql = new StringBuilder("""
                SELECT e.empl_id AS "empleadoId", e.empl_primer_nombre AS "primerNombre",
                       e.empl_segundo_nombre AS "segundoNombre", e.empl_email AS email,
                       e.empl_sueldo AS sueldo, e.empl_activo AS activo,
                       l.localiz_direccion AS direccion,
                       ca.cargo_id AS "cargoId", ca.cargo_nombre AS cargo,
                       d.dpto_id AS "departamentoId", d.dpto_nombre AS departamento,
                       ci.ciud_id AS "ciudadId", ci.ciud_nombre AS ciudad
                FROM datos.empleados e
                JOIN datos.cargos ca ON ca.cargo_id = e.empl_cargo_id
                JOIN datos.departamentos d ON d.dpto_id = e.empl_dpto_id
                JOIN datos.localizaciones l ON l.localiz_id = d.dpto_localiz_id
                JOIN datos.ciudades ci ON ci.ciud_id = l.localiz_ciudad_id
                WHERE 1=1
                """);
        List<Object> values = new ArrayList<>();
        addId(payload, "empleadoId", "e.empl_id", sql, values);
        addId(payload, "cargoId", "ca.cargo_id", sql, values);
        addId(payload, "departamentoId", "d.dpto_id", sql, values);
        addId(payload, "ciudadId", "ci.ciud_id", sql, values);
        addContains(payload, "search", sql, values,
                "e.empl_primer_nombre", "e.empl_segundo_nombre", "e.empl_email");
        addEnum(payload, "activo", "e.empl_activo", List.of("S", "N"), sql, values);
        return new Query(sql.append(" ORDER BY e.empl_id").toString(), values);
    }

    private Query countries(JsonNode payload) {
        StringBuilder sql = new StringBuilder("""
                SELECT p.pais_id AS "paisId", p.pais_nombre AS nombre
                FROM datos.paises p WHERE 1=1
                """);
        List<Object> values = new ArrayList<>();
        addId(payload, "paisId", "p.pais_id", sql, values);
        addContains(payload, "search", sql, values, "p.pais_nombre");
        return new Query(sql.append(" ORDER BY p.pais_id").toString(), values);
    }

    private Query cities(JsonNode payload) {
        StringBuilder sql = new StringBuilder("""
                SELECT c.ciud_id AS "ciudadId", c.ciud_nombre AS nombre,
                       p.pais_id AS "paisId", p.pais_nombre AS pais
                FROM datos.ciudades c
                JOIN datos.paises p ON p.pais_id = c.ciud_pais_id
                WHERE 1=1
                """);
        List<Object> values = new ArrayList<>();
        addId(payload, "ciudadId", "c.ciud_id", sql, values);
        addId(payload, "paisId", "p.pais_id", sql, values);
        addContains(payload, "search", sql, values, "c.ciud_nombre", "p.pais_nombre");
        return new Query(sql.append(" ORDER BY c.ciud_id").toString(), values);
    }

    private Query locations(JsonNode payload) {
        StringBuilder sql = new StringBuilder("""
                SELECT l.localiz_id AS "localizacionId", l.localiz_direccion AS direccion,
                       c.ciud_id AS "ciudadId", c.ciud_nombre AS ciudad,
                       p.pais_id AS "paisId", p.pais_nombre AS pais
                FROM datos.localizaciones l
                JOIN datos.ciudades c ON c.ciud_id = l.localiz_ciudad_id
                JOIN datos.paises p ON p.pais_id = c.ciud_pais_id
                WHERE 1=1
                """);
        List<Object> values = new ArrayList<>();
        addId(payload, "localizacionId", "l.localiz_id", sql, values);
        addId(payload, "ciudadId", "c.ciud_id", sql, values);
        addId(payload, "paisId", "p.pais_id", sql, values);
        addContains(payload, "search", sql, values,
                "l.localiz_direccion", "c.ciud_nombre", "p.pais_nombre");
        return new Query(sql.append(" ORDER BY l.localiz_id").toString(), values);
    }

    private Query departments(JsonNode payload) {
        StringBuilder sql = new StringBuilder("""
                SELECT d.dpto_id AS "departamentoId", d.dpto_nombre AS nombre,
                       l.localiz_id AS "localizacionId", l.localiz_direccion AS direccion,
                       c.ciud_id AS "ciudadId", c.ciud_nombre AS ciudad,
                       p.pais_id AS "paisId", p.pais_nombre AS pais
                FROM datos.departamentos d
                JOIN datos.localizaciones l ON l.localiz_id = d.dpto_localiz_id
                JOIN datos.ciudades c ON c.ciud_id = l.localiz_ciudad_id
                JOIN datos.paises p ON p.pais_id = c.ciud_pais_id
                WHERE 1=1
                """);
        List<Object> values = new ArrayList<>();
        addId(payload, "departamentoId", "d.dpto_id", sql, values);
        addId(payload, "localizacionId", "l.localiz_id", sql, values);
        addId(payload, "ciudadId", "c.ciud_id", sql, values);
        addContains(payload, "search", sql, values,
                "d.dpto_nombre", "l.localiz_direccion", "c.ciud_nombre");
        return new Query(sql.append(" ORDER BY d.dpto_id").toString(), values);
    }

    private Query jobs(JsonNode payload) {
        StringBuilder sql = new StringBuilder("""
                SELECT cargo_id AS "cargoId", cargo_nombre AS nombre,
                       cargo_sueldo_minimo AS "sueldoMinimo", cargo_sueldo_maximo AS "sueldoMaximo"
                FROM datos.cargos WHERE 1=1
                """);
        List<Object> values = new ArrayList<>();
        addId(payload, "cargoId", "cargo_id", sql, values);
        addContains(payload, "search", sql, values, "cargo_nombre");
        return new Query(sql.append(" ORDER BY cargo_id").toString(), values);
    }

    private Query history(JsonNode payload) {
        StringBuilder sql = new StringBuilder("""
                SELECT h.emphist_id AS "historicoId", h.emphist_empl_id AS "empleadoId",
                       e.empl_primer_nombre AS "primerNombre", e.empl_segundo_nombre AS "segundoNombre",
                       h.emphist_fecha_retiro AS "fechaRetiro",
                       c.cargo_id AS "cargoId", c.cargo_nombre AS cargo,
                       d.dpto_id AS "departamentoId", d.dpto_nombre AS departamento
                FROM datos.historico h
                JOIN datos.empleados e ON e.empl_id = h.emphist_empl_id
                JOIN datos.cargos c ON c.cargo_id = h.emphist_cargo_id
                JOIN datos.departamentos d ON d.dpto_id = h.emphist_dpto_id
                WHERE 1=1
                """);
        List<Object> values = new ArrayList<>();
        addId(payload, "historicoId", "h.emphist_id", sql, values);
        addId(payload, "empleadoId", "h.emphist_empl_id", sql, values);
        addId(payload, "cargoId", "c.cargo_id", sql, values);
        addId(payload, "departamentoId", "d.dpto_id", sql, values);
        LocalDate from = optionalDate(payload, "desde");
        LocalDate through = optionalDate(payload, "hasta");
        if (from != null && through != null && from.isAfter(through)) {
            throw validation("desde no puede ser posterior a hasta.");
        }
        addDate(from, "h.emphist_fecha_retiro >= ?", sql, values);
        addDate(through, "h.emphist_fecha_retiro <= ?", sql, values);
        addContains(payload, "search", sql, values,
                "e.empl_primer_nombre", "e.empl_segundo_nombre", "c.cargo_nombre", "d.dpto_nombre");
        return new Query(sql.append(" ORDER BY h.emphist_id").toString(), values);
    }

    private Response executePage(String requestId, Page page, Query query) throws SQLException {
        String sql = query.sql() + " LIMIT ? OFFSET ?";
        try (Connection connection = connections.open();
             PreparedStatement statement = connection.prepareStatement(sql)) {
            int parameter = bind(statement, query.values());
            statement.setInt(parameter++, page.size() + 1);
            statement.setLong(parameter, (long) (page.number() - 1) * page.size());
            try (ResultSet result = statement.executeQuery()) {
                ArrayNode rowArray = JSON.createArrayNode();
                boolean hasMore = false;
                int count = 0;
                while (result.next()) {
                    if (count == page.size()) {
                        hasMore = true;
                        break;
                    }
                    rowArray.add(row(result));
                    count++;
                }
                ObjectNode data = JSON.createObjectNode()
                        .put("page", page.number())
                        .put("pageSize", page.size())
                        .put("hasMore", hasMore);
                data.set("rows", rowArray);
                return ensureFrameFits(Response.success(requestId, "Página consultada", data));
            }
        }
    }

    private static int bind(PreparedStatement statement, List<Object> values) throws SQLException {
        int index = 1;
        for (Object value : values) {
            if (value instanceof Integer number) {
                statement.setInt(index++, number);
            } else if (value instanceof LocalDate date) {
                statement.setDate(index++, Date.valueOf(date));
            } else if (value instanceof String text) {
                statement.setString(index++, text);
            } else {
                throw new IllegalStateException("Tipo de filtro no permitido.");
            }
        }
        return index;
    }

    static ObjectNode row(ResultSet result) throws SQLException {
        ResultSetMetaData metadata = result.getMetaData();
        ObjectNode item = JSON.createObjectNode();
        for (int i = 1; i <= metadata.getColumnCount(); i++) {
            String key = metadata.getColumnLabel(i);
            Object value = result.getObject(i);
            if (value == null) {
                item.putNull(key);
            } else if (value instanceof BigDecimal decimal) {
                item.put(key, decimal.toPlainString());
            } else if (value instanceof BigInteger integer) {
                item.put(key, integer);
            } else if (value instanceof Integer number) {
                item.put(key, number);
            } else if (value instanceof Long number) {
                item.put(key, number);
            } else if (value instanceof Short number) {
                item.put(key, number.intValue());
            } else if (value instanceof Byte number) {
                item.put(key, number.intValue());
            } else if (value instanceof Boolean bool) {
                item.put(key, bool);
            } else if (value instanceof Date date) {
                item.put(key, date.toLocalDate().toString());
            } else {
                item.put(key, value.toString());
            }
        }
        return item;
    }

    private static Response ensureFrameFits(Response response) {
        try {
            if (JSON.writeValueAsBytes(response).length <= ProtocolCodec.MAX_MESSAGE_BYTES) {
                return response;
            }
        } catch (JsonProcessingException ex) {
            throw new IllegalStateException("No se pudo medir el tamaño de la respuesta.", ex);
        }
        return Response.error(response.requestId(), "PAGE_TOO_LARGE",
                "La página supera el límite TCP; reduzca pageSize y vuelva a consultar.");
    }

    private static Page page(JsonNode payload) {
        int number = pageValue(payload, "page", 1, MAX_PAGE);
        int size = pageValue(payload, "pageSize", DEFAULT_PAGE_SIZE, MAX_PAGE_SIZE);
        return new Page(number, size);
    }

    private static int pageValue(JsonNode payload, String name, int fallback, int maximum) {
        JsonNode value = payload.get(name);
        if (value == null) {
            return fallback;
        }
        if (!value.isIntegralNumber() || !value.canConvertToInt()
                || value.intValue() < 1 || value.intValue() > maximum) {
            throw validation(name + " debe estar entre 1 y " + maximum + ".");
        }
        return value.intValue();
    }

    private static int positiveId(JsonNode payload, String field) {
        JsonNode value = payload.get(field);
        if (value == null || !value.isIntegralNumber() || !value.canConvertToInt() || value.intValue() <= 0) {
            throw validation(field + " debe ser un entero positivo.");
        }
        return value.intValue();
    }

    private static void addId(
            JsonNode payload, String field, String column, StringBuilder sql, List<Object> values) {
        JsonNode value = payload.get(field);
        if (value == null || value.isNull()) {
            return;
        }
        if (!value.isIntegralNumber() || !value.canConvertToInt() || value.intValue() <= 0) {
            throw validation(field + " debe ser un entero positivo.");
        }
        sql.append(" AND ").append(column).append(" = ?");
        values.add(value.intValue());
    }

    private static void addContains(
            JsonNode payload, String field, StringBuilder sql, List<Object> values, String... columns) {
        JsonNode node = payload.get(field);
        if (node == null || node.isNull()) {
            return;
        }
        if (!node.isTextual() || node.textValue().length() > 100) {
            throw validation(field + " debe ser texto de hasta 100 caracteres.");
        }
        String text = node.textValue().trim();
        if (text.isEmpty()) {
            return;
        }
        String pattern = "%" + text.replace("\\", "\\\\").replace("%", "\\%").replace("_", "\\_") + "%";
        sql.append(" AND (");
        for (int i = 0; i < columns.length; i++) {
            if (i > 0) {
                sql.append(" OR ");
            }
            sql.append(columns[i]).append(" ILIKE ? ESCAPE E'\\\\'");
            values.add(pattern);
        }
        sql.append(')');
    }

    private static void addEnum(
            JsonNode payload, String field, String column, List<String> permitted,
            StringBuilder sql, List<Object> values) {
        JsonNode value = payload.get(field);
        if (value == null || value.isNull()) {
            return;
        }
        if (!value.isTextual() || !permitted.contains(value.textValue())) {
            throw validation(field + " contiene un valor no admitido.");
        }
        sql.append(" AND ").append(column).append(" = ?");
        values.add(value.textValue());
    }

    private static LocalDate optionalDate(JsonNode payload, String field) {
        JsonNode value = payload.get(field);
        if (value == null || value.isNull()) {
            return null;
        }
        if (!value.isTextual()) {
            throw validation(field + " debe usar el formato yyyy-MM-dd.");
        }
        try {
            return LocalDate.parse(value.textValue());
        } catch (DateTimeParseException ex) {
            throw validation(field + " debe usar el formato yyyy-MM-dd.");
        }
    }

    private static void addDate(
            LocalDate date, String predicate, StringBuilder sql, List<Object> values) {
        if (date != null) {
            sql.append(" AND ").append(predicate);
            values.add(date);
        }
    }

    private static DomainException validation(String message) {
        return new DomainException("VALIDATION_ERROR", message);
    }

    private record Page(int number, int size) {
    }

    private record Query(String sql, List<Object> values) {
    }
}
