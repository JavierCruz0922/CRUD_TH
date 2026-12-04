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
import java.sql.Date;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.ResultSetMetaData;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import org.junit.jupiter.api.Test;

class CatalogReadServiceTest {
    @Test
    void paginatesAndBindsFiltersWithoutTreatingSearchWildcardsAsPatterns() {
        ScriptedJdbc jdbc = new ScriptedJdbc(List.of(
                row("ciudadId", 12, "nombre", "Ciudad A"),
                row("ciudadId", 13, "nombre", "Ciudad B"),
                row("ciudadId", 14, "nombre", "Ciudad C")));
        JsonNode payload = JsonNodeFactory.instance.objectNode()
                .put("page", 3)
                .put("pageSize", 2)
                .put("ciudadId", 7)
                .put("paisId", 4)
                .put("search", "X%_\\");

        Response response = handle(jdbc, "LIST_CIUDADES", payload);

        assertTrue(response.success());
        assertEquals(2, response.data().get("rows").size());
        assertEquals(3, response.data().get("page").intValue());
        assertEquals(2, response.data().get("pageSize").intValue());
        assertTrue(response.data().get("hasMore").booleanValue());
        assertTrue(jdbc.sql.contains("ORDER BY c.ciud_id LIMIT ? OFFSET ?"));
        assertTrue(jdbc.sql.contains("c.ciud_id AS \"ciudadId\""));
        assertTrue(jdbc.sql.contains("c.ciud_nombre ILIKE ? ESCAPE E'\\\\'"));
        assertEquals(List.of(7, 4, "%X\\%\\_\\\\%", "%X\\%\\_\\\\%", 3, 4L),
                new ArrayList<>(jdbc.parameters.values()));
    }

    @Test
    void defaultPageSizeSupportsDatasetsLargerThanTwentyRows() {
        List<Map<String, Object>> rows = new ArrayList<>();
        for (int id = 1; id <= 26; id++) {
            rows.add(row("paisId", id, "nombre", "Pais " + id));
        }
        ScriptedJdbc jdbc = new ScriptedJdbc(rows);

        Response response = handle(jdbc, "LIST_PAISES", JsonNodeFactory.instance.objectNode());

        assertTrue(response.success());
        assertEquals(25, response.data().get("pageSize").intValue());
        assertEquals(25, response.data().get("rows").size());
        assertTrue(response.data().get("hasMore").booleanValue());
    }

    @Test
    void rejectsInvalidPageAndDateRangesBeforeOpeningDatabase() {
        ScriptedJdbc jdbc = new ScriptedJdbc(List.of());

        Response invalidPage = handle(jdbc, "LIST_PAISES",
                JsonNodeFactory.instance.objectNode().put("pageSize", 101));
        Response invalidDateRange = handle(jdbc, "LIST_HISTORICO",
                JsonNodeFactory.instance.objectNode()
                        .put("desde", "2026-03-02")
                        .put("hasta", "2026-03-01"));

        assertEquals("VALIDATION_ERROR", invalidPage.code());
        assertEquals("VALIDATION_ERROR", invalidDateRange.code());
        assertEquals(0, jdbc.openCount);
    }

    @Test
    void historyDateBoundsAreInclusiveAndBoundAsSqlDates() {
        ScriptedJdbc jdbc = new ScriptedJdbc(List.of());
        JsonNode payload = JsonNodeFactory.instance.objectNode()
                .put("desde", "2026-01-10")
                .put("hasta", "2026-01-20");

        Response response = handle(jdbc, "LIST_HISTORICO", payload);

        assertTrue(response.success());
        assertTrue(jdbc.sql.contains("h.emphist_fecha_retiro >= ?"));
        assertTrue(jdbc.sql.contains("h.emphist_fecha_retiro <= ?"));
        assertEquals(Date.valueOf(LocalDate.of(2026, 1, 10)), jdbc.parameters.get(1));
        assertEquals(Date.valueOf(LocalDate.of(2026, 1, 20)), jdbc.parameters.get(2));
    }

    @Test
    void returnsPageTooLargeWhenSerializedPageExceedsTcpLimit() {
        ScriptedJdbc jdbc = new ScriptedJdbc(List.of(
                row("paisId", 1, "nombre", "x".repeat(66_000))));

        Response response = handle(jdbc, "LIST_PAISES",
                JsonNodeFactory.instance.objectNode().put("pageSize", 1));

        assertFalse(response.success());
        assertEquals("PAGE_TOO_LARGE", response.code());
    }

    @Test
    void detailLookupReturnsNotFoundWhenRecordDoesNotExist() {
        ScriptedJdbc jdbc = new ScriptedJdbc(List.of());

        Response response = handle(jdbc, "SELECT_PAIS",
                JsonNodeFactory.instance.objectNode().put("paisId", 99));

        assertFalse(response.success());
        assertEquals("NOT_FOUND", response.code());
        assertEquals(99, jdbc.parameters.get(1));
    }

    private static Response handle(ScriptedJdbc jdbc, String operation, JsonNode payload) {
        return new HrService(jdbc::open).handle(new Request(1, "read-test", operation, payload));
    }

    private static Map<String, Object> row(Object... keyValues) {
        Map<String, Object> values = new LinkedHashMap<>();
        for (int i = 0; i < keyValues.length; i += 2) {
            values.put((String) keyValues[i], keyValues[i + 1]);
        }
        return values;
    }

    private static final class ScriptedJdbc {
        private final List<Map<String, Object>> rows;
        private final Map<Integer, Object> parameters = new LinkedHashMap<>();
        private String sql;
        private int openCount;

        private ScriptedJdbc(List<Map<String, Object>> rows) {
            this.rows = rows;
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
                case "setInt", "setLong", "setString", "setDate" -> {
                    parameters.put((Integer) args[0], args[1]);
                    yield null;
                }
                case "executeQuery" -> resultSet();
                case "close" -> null;
                default -> defaultValue(method.getReturnType());
            });
        }

        private ResultSet resultSet() {
            int[] index = {-1};
            return proxy(ResultSet.class, (proxy, method, args) -> switch (method.getName()) {
                case "next" -> ++index[0] < rows.size();
                case "getMetaData" -> metadata();
                case "getObject" -> new ArrayList<>(rows.get(index[0]).values()).get((Integer) args[0] - 1);
                case "close" -> null;
                default -> defaultValue(method.getReturnType());
            });
        }

        private ResultSetMetaData metadata() {
            Map<String, Object> firstRow = rows.isEmpty() ? Map.of() : rows.get(0);
            List<String> columns = new ArrayList<>(firstRow.keySet());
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
