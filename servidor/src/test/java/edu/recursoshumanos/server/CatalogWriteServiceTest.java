package edu.recursoshumanos.server;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import edu.recursoshumanos.protocol.Request;
import edu.recursoshumanos.protocol.Response;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.ResultSetMetaData;
import java.sql.SQLException;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class CatalogWriteServiceTest {
    @Test
    void updatesCityWithBoundValuesAndReturnsTheUpdatedRecord() {
        ScriptedJdbc jdbc = new ScriptedJdbc(row("ciudadId", 10, "paisId", 2, "nombre", "O'Neil"));
        var changes = JsonNodeFactory.instance.objectNode()
                .put("nombre", "O'Neil")
                .put("paisId", 2);

        Response response = handle(jdbc, "UPDATE_CIUDAD",
                JsonNodeFactory.instance.objectNode().put("ciudadId", 10).set("cambios", changes));

        assertTrue(response.success());
        assertEquals(10, response.data().get("ciudadId").intValue());
        assertEquals(2, response.data().get("paisId").intValue());
        assertEquals("O'Neil", response.data().get("nombre").textValue());
        assertTrue(jdbc.sql.contains("UPDATE datos.ciudades SET ciud_nombre = ?, ciud_pais_id = ?"));
        assertTrue(jdbc.sql.contains("WHERE ciud_id = ? RETURNING ciud_id AS \"ciudadId\""));
        assertEquals(List.of("O'Neil", 2, 10), new ArrayList<>(jdbc.parameters.values()));
    }

    @Test
    void rejectsUnknownFieldsAndInvalidSalaryRangeBeforeOpeningDatabase() {
        ScriptedJdbc jdbc = new ScriptedJdbc(Map.of());
        var extraField = JsonNodeFactory.instance.objectNode().put("sql", "DROP TABLE datos.cargos");
        var invalidSalary = JsonNodeFactory.instance.objectNode()
                .put("sueldoMinimo", 500)
                .put("sueldoMaximo", 400);

        Response unknown = handle(jdbc, "UPDATE_PAIS",
                JsonNodeFactory.instance.objectNode().put("paisId", 1).set("cambios", extraField));
        Response invalid = handle(jdbc, "UPDATE_CARGO",
                JsonNodeFactory.instance.objectNode().put("cargoId", 1).set("cambios", invalidSalary));

        assertEquals("VALIDATION_ERROR", unknown.code());
        assertEquals("VALIDATION_ERROR", invalid.code());
        assertEquals(0, jdbc.openCount);
    }

    @Test
    void mapsUniqueConstraintFailureWithoutExposingDatabaseDetails() {
        ScriptedJdbc jdbc = new ScriptedJdbc(Map.of());
        jdbc.queryFailure = new SQLException("private database detail", "23505");
        var changes = JsonNodeFactory.instance.objectNode().put("nombre", "Duplicate");

        Response response = handle(jdbc, "UPDATE_PAIS",
                JsonNodeFactory.instance.objectNode().put("paisId", 1).set("cambios", changes));

        assertFalse(response.success());
        assertEquals("DUPLICATE_KEY", response.code());
        assertFalse(response.message().contains("private database detail"));
    }

    @Test
    void returnsNotFoundWhenUpdateAffectsNoRecord() {
        ScriptedJdbc jdbc = new ScriptedJdbc(Map.of());
        var changes = JsonNodeFactory.instance.objectNode().put("nombre", "Unknown");

        Response response = handle(jdbc, "UPDATE_PAIS",
                JsonNodeFactory.instance.objectNode().put("paisId", 99).set("cambios", changes));

        assertEquals("NOT_FOUND", response.code());
    }

    private static Response handle(ScriptedJdbc jdbc, String operation, JsonNode payload) {
        return new HrService(jdbc::open).handle(new Request(1, "write-test", operation, payload));
    }

    private static Map<String, Object> row(Object... keyValues) {
        Map<String, Object> values = new LinkedHashMap<>();
        for (int i = 0; i < keyValues.length; i += 2) {
            values.put((String) keyValues[i], keyValues[i + 1]);
        }
        return values;
    }

    private static final class ScriptedJdbc {
        private final Map<String, Object> result;
        private final Map<Integer, Object> parameters = new LinkedHashMap<>();
        private SQLException queryFailure;
        private String sql;
        private int openCount;

        private ScriptedJdbc(Map<String, Object> result) {
            this.result = result;
        }

        private Connection open() {
            openCount++;
            return proxy(Connection.class, (proxy, method, args) -> switch (method.getName()) {
                case "prepareStatement" -> {
                    sql = (String) args[0];
                    yield statement();
                }
                case "close" -> null;
                default -> defaultValue(method.getReturnType());
            });
        }

        private PreparedStatement statement() {
            return proxy(PreparedStatement.class, (proxy, method, args) -> switch (method.getName()) {
                case "setInt", "setString", "setBigDecimal" -> {
                    parameters.put((Integer) args[0], args[1]);
                    yield null;
                }
                case "executeQuery" -> {
                    if (queryFailure != null) {
                        throw queryFailure;
                    }
                    yield resultSet();
                }
                case "close" -> null;
                default -> defaultValue(method.getReturnType());
            });
        }

        private ResultSet resultSet() {
            boolean[] visited = {false};
            return proxy(ResultSet.class, (proxy, method, args) -> switch (method.getName()) {
                case "next" -> {
                    boolean hasRow = !visited[0] && !result.isEmpty();
                    visited[0] = true;
                    yield hasRow;
                }
                case "getMetaData" -> metadata();
                case "getObject" -> new ArrayList<>(result.values()).get((Integer) args[0] - 1);
                case "close" -> null;
                default -> defaultValue(method.getReturnType());
            });
        }

        private ResultSetMetaData metadata() {
            List<String> columns = new ArrayList<>(result.keySet());
            return proxy(ResultSetMetaData.class, (proxy, method, args) -> switch (method.getName()) {
                case "getColumnCount" -> columns.size();
                case "getColumnLabel" -> columns.get((Integer) args[0] - 1);
                default -> defaultValue(method.getReturnType());
            });
        }
    }

    private static <T> T proxy(Class<T> type, InvocationHandler handler) {
        return type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[]{type}, handler));
    }

    private static Object defaultValue(Class<?> type) {
        if (!type.isPrimitive() || type == void.class) {
            return null;
        }
        if (type == boolean.class) {
            return false;
        }
        if (type == char.class) {
            return '\0';
        }
        return 0;
    }
}
