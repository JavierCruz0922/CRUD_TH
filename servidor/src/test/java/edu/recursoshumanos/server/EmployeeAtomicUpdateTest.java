package edu.recursoshumanos.server;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;

import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import edu.recursoshumanos.protocol.Request;
import edu.recursoshumanos.protocol.Response;
import java.lang.reflect.InvocationHandler;
import java.lang.reflect.Proxy;
import java.math.BigDecimal;
import java.sql.Connection;
import java.sql.Date;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.util.LinkedHashMap;
import java.util.Map;
import org.junit.jupiter.api.Test;

class EmployeeAtomicUpdateTest {
    @Test
    void updatesMultipleFieldsInOneTransactionAndReturnsCurrentEmployee() {
        ScriptedJdbc jdbc = new ScriptedJdbc();
        var changes = JsonNodeFactory.instance.objectNode()
                .put("primerNombre", "Nuevo")
                .put("email", "nuevo@example.invalid")
                .put("comision", 25.50);

        Response response = handle(jdbc, changes);

        assertTrue(response.success());
        assertEquals("Nuevo", response.data().get("primerNombre").textValue());
        assertEquals("nuevo@example.invalid", response.data().get("email").textValue());
        assertEquals("25.50", response.data().get("comision").textValue());
        assertTrue(jdbc.updateSql.contains(
                "SET empl_primer_nombre = ?, empl_email = ?, empl_comision = ?"));
        assertEquals(44, jdbc.updateParameters.get(4));
        assertEquals(1, jdbc.commitCount);
        assertEquals(0, jdbc.rollbackCount);
    }

    @Test
    void rollsBackWhenRefreshFailsAfterTheUpdateStatement() {
        ScriptedJdbc jdbc = new ScriptedJdbc();
        jdbc.failOnRefresh = true;
        var changes = JsonNodeFactory.instance.objectNode()
                .put("primerNombre", "Temporal")
                .put("email", "temporal@example.invalid");

        Response response = handle(jdbc, changes);

        assertFalse(response.success());
        assertEquals("TRANSACTION_FAILED", response.code());
        assertEquals("Original", jdbc.employee.get("empl_primer_nombre"));
        assertEquals("empleado@example.invalid", jdbc.employee.get("empl_email"));
        assertEquals(0, jdbc.commitCount);
        assertEquals(1, jdbc.rollbackCount);
    }

    @Test
    void refusesToEditRetiredEmployee() {
        ScriptedJdbc jdbc = new ScriptedJdbc();
        jdbc.employee.put("empl_activo", "N");

        Response response = handle(jdbc,
                JsonNodeFactory.instance.objectNode().put("primerNombre", "Cambio"));

        assertFalse(response.success());
        assertEquals("ALREADY_RETIRED", response.code());
        assertEquals(0, jdbc.commitCount);
        assertEquals(1, jdbc.rollbackCount);
    }

    private static Response handle(ScriptedJdbc jdbc, com.fasterxml.jackson.databind.JsonNode changes) {
        var payload = JsonNodeFactory.instance.objectNode()
                .put("empleadoId", 44)
                .set("cambios", changes);
        return new HrService(jdbc::open).handle(
                new Request(1, "employee-update-test", "UPDATE_EMPLEADO_COMPLETO", payload));
    }

    private static final class ScriptedJdbc {
        private final Map<String, Object> employee = new LinkedHashMap<>();
        private final Map<Integer, Object> updateParameters = new LinkedHashMap<>();
        private Map<String, Object> beforeTransaction;
        private String updateSql;
        private boolean failOnRefresh;
        private int employeeReads;
        private int commitCount;
        private int rollbackCount;

        private ScriptedJdbc() {
            employee.put("empl_id", 44);
            employee.put("empl_primer_nombre", "Original");
            employee.put("empl_segundo_nombre", null);
            employee.put("empl_email", "empleado@example.invalid");
            employee.put("empl_fecha_nac", Date.valueOf("1990-01-02"));
            employee.put("empl_sueldo", new BigDecimal("1000.00"));
            employee.put("empl_comision", new BigDecimal("10.00"));
            employee.put("empl_activo", "S");
            employee.put("empl_gerente_id", null);
            employee.put("cargo_id", 3);
            employee.put("cargo_nombre", "Analista");
            employee.put("dpto_id", 4);
            employee.put("dpto_nombre", "Recursos Humanos");
            employee.put("localiz_id", 5);
            employee.put("localiz_direccion", "Calle de prueba");
            employee.put("ciud_id", 6);
            employee.put("ciud_nombre", "Ciudad de prueba");
            employee.put("pais_id", 7);
            employee.put("pais_nombre", "País de prueba");
        }

        private Connection open() {
            return proxy(Connection.class, (proxy, method, args) -> switch (method.getName()) {
                case "setAutoCommit" -> {
                    if (Boolean.FALSE.equals(args[0])) {
                        beforeTransaction = new LinkedHashMap<>(employee);
                    }
                    yield null;
                }
                case "prepareStatement" -> {
                    String sql = (String) args[0];
                    boolean update = sql.startsWith("UPDATE ");
                    if (update) {
                        updateSql = sql;
                    }
                    yield statement(sql, update);
                }
                case "commit" -> {
                    commitCount++;
                    yield null;
                }
                case "rollback" -> {
                    rollbackCount++;
                    employee.clear();
                    employee.putAll(beforeTransaction);
                    yield null;
                }
                case "close" -> null;
                default -> defaultValue(method.getReturnType());
            });
        }

        private PreparedStatement statement(String sql, boolean update) {
            Map<Integer, Object> parameters = new LinkedHashMap<>();
            return proxy(PreparedStatement.class, (proxy, method, args) -> switch (method.getName()) {
                case "setInt", "setString", "setDate", "setBigDecimal" ->
                    set(parameters, args[0], args[1], update);
                case "setNull" -> set(parameters, args[0], null, update);
                case "executeQuery" -> {
                    if (++employeeReads > 1 && failOnRefresh) {
                        throw new SQLException("injected post-update read failure", "XX000");
                    }
                    yield resultSet();
                }
                case "executeUpdate" -> applyUpdate(sql, parameters);
                case "close" -> null;
                default -> defaultValue(method.getReturnType());
            });
        }

        private Object set(Map<Integer, Object> parameters, Object index, Object value, boolean update) {
            parameters.put((Integer) index, value);
            if (update) {
                updateParameters.put((Integer) index, value);
            }
            return null;
        }

        private int applyUpdate(String sql, Map<Integer, Object> parameters) {
            String assignmentText = sql.substring(sql.indexOf(" SET ") + 5, sql.indexOf(" WHERE "));
            String[] assignments = assignmentText.split(", ");
            for (int i = 0; i < assignments.length; i++) {
                String column = assignments[i].substring(0, assignments[i].indexOf(" ="));
                employee.put(column, parameters.get(i + 1));
            }
            return 1;
        }

        private ResultSet resultSet() {
            boolean[] visited = {false};
            boolean[] wasNull = {false};
            return proxy(ResultSet.class, (proxy, method, args) -> switch (method.getName()) {
                case "next" -> {
                    boolean hasRow = !visited[0];
                    visited[0] = true;
                    yield hasRow;
                }
                case "getInt" -> {
                    Object value = employee.get(args[0]);
                    wasNull[0] = value == null;
                    yield value == null ? 0 : ((Number) value).intValue();
                }
                case "getString", "getDate", "getBigDecimal" -> employee.get(args[0]);
                case "wasNull" -> wasNull[0];
                case "close" -> null;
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
