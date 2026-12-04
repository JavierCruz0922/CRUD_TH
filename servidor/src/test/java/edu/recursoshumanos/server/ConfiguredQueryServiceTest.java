package edu.recursoshumanos.server;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import edu.recursoshumanos.protocol.ProtocolCodec;
import edu.recursoshumanos.protocol.Response;
import java.lang.reflect.Proxy;
import java.math.BigDecimal;
import java.nio.file.Files;
import java.nio.file.Path;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.ResultSetMetaData;
import java.sql.SQLException;
import java.sql.Types;
import java.util.ArrayList;
import java.util.Arrays;
import java.util.List;
import java.util.Map;
import java.util.concurrent.atomic.AtomicBoolean;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicReference;
import org.junit.jupiter.api.Test;
import org.junit.jupiter.api.io.TempDir;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ConfiguredQueryServiceTest {
    @TempDir
    Path temporaryDirectory;

    @Test
    void loadsInitialQueriesAndExposesOnlyMetadata() throws Exception {
        ConfiguredQueryService service = serviceWith(configuration(query("Q001", true,
                "SELECT e.empl_id FROM datos.empleados e ORDER BY e.empl_id",
                List.of(), List.of("e.empl_id"))));

        Response response = service.list("list");
        JsonNode data = response.data();

        assertTrue(response.success());
        assertEquals(1, data.path("consultas").size());
        assertEquals("Q001", data.path("consultas").get(0).path("id").asText());
        assertFalse(data.path("consultas").get(0).has("sql"));
    }

    @Test
    void loadsTheThreeExternalQueriesFromTheProjectConfiguration() throws Exception {
        Path path = QueryConfigPath.resolve(Map.of(), Path.of("").toAbsolutePath());
        ConfiguredQueryService service = new ConfiguredQueryService(connectionNeverUsed(), path);

        JsonNode queries = service.list("list").data().path("consultas");

        assertEquals(3, queries.size());
        assertEquals("Q001", queries.get(0).path("id").asText());
        assertEquals("Q002", queries.get(1).path("id").asText());
        assertEquals("Q003", queries.get(2).path("id").asText());
    }

    @Test
    void acceptsBoundedParameterizedSelectAndReturnsDynamicColumnsAndRows() throws Exception {
        String sql = "SELECT e.empl_id AS empleado FROM datos.empleados e "
                + "WHERE e.empl_activo = ? ORDER BY e.empl_id";
        ObjectNode parameter = ProtocolCodec.mapper().createObjectNode()
                .put("nombre", "activo")
                .put("tipo", "STRING")
                .put("requerido", true)
                .put("posicion", 1);
        JdbcFixture jdbc = new JdbcFixture(List.of("101", "102"));
        ConfiguredQueryService service = new ConfiguredQueryService(jdbc::open, writeConfiguration(configuration(query(
                "Q004", true, sql, List.of(parameter), List.of("e.empl_id")))));

        ObjectNode payload = ProtocolCodec.mapper().createObjectNode()
                .put("queryId", "Q004")
                .put("page", 1)
                .put("pageSize", 1);
        payload.putObject("parameters").put("activo", "S");
        Response response = service.execute("execute", payload);

        assertTrue(response.success());
        assertEquals("empleado", response.data().path("columns").get(0).path("label").asText());
        assertEquals("101", response.data().path("rows").get(0).get(0).asText());
        assertTrue(response.data().path("hasMore").asBoolean());
        assertTrue(jdbc.readOnly.get());
        assertEquals("S", jdbc.boundValues.get(1));
        assertEquals(2, jdbc.boundValues.get(2));
        assertEquals(0L, jdbc.boundValues.get(3));
        assertEquals(3, jdbc.queryTimeout.get());
        assertTrue(jdbc.sql.get().contains("LIMIT ? OFFSET ?"));
        assertEquals(1, jdbc.commits.get());
    }

    @Test
    void rejectsUnsafeSqlAndPreservesLastValidCatalogOnReloadFailure() throws Exception {
        Path path = writeConfiguration(configuration(query(
                "Q001", true, "SELECT e.empl_id FROM datos.empleados e ORDER BY e.empl_id",
                List.of(), List.of("e.empl_id"))));
        ConfiguredQueryService service = new ConfiguredQueryService(connectionNeverUsed(), path);
        Files.writeString(path, configuration(query(
                "Q002", true,
                "SELECT e.empl_id FROM datos.empleados e; DELETE FROM datos.empleados",
                List.of(), List.of("e.empl_id"))));

        assertThrows(IllegalArgumentException.class, service::reload);
        assertEquals(1, service.list("list").data().path("consultas").size());
        assertThrows(IllegalArgumentException.class, () -> ReadOnlySqlValidator.validate(
                "SELECT e.empl_id FROM datos.empleados e ORDER BY e.empl_id",
                List.of("e.empl_id"), 1));
        assertThrows(IllegalArgumentException.class, () -> ReadOnlySqlValidator.validate(
                "SELECT pg_sleep(?) FROM datos.empleados e ORDER BY e.empl_id",
                List.of("e.empl_id"), 1));
        assertThrows(IllegalArgumentException.class, () -> ReadOnlySqlValidator.validate(
                "SELECT e.empl_id FROM public.empleados e ORDER BY e.empl_id",
                List.of("e.empl_id"), 0));
        Files.writeString(path, "{");
        assertThrows(IllegalArgumentException.class, service::reload);
        assertEquals(1, service.list("list").data().path("consultas").size());
    }

    @Test
    void rejectsExecutionOfInactiveQueryWithoutOpeningDatabase() throws Exception {
        ConfiguredQueryService service = serviceWith(configuration(query(
                "Q004", false, "SELECT e.empl_id FROM datos.empleados e ORDER BY e.empl_id",
                List.of(), List.of("e.empl_id"))));
        ObjectNode payload = ProtocolCodec.mapper().createObjectNode().put("queryId", "Q004");

        DomainException error = assertThrows(DomainException.class,
                () -> service.execute("inactive", payload));

        assertEquals("QUERY_NOT_FOUND", error.code());
    }

    @Test
    void reportsOversizedTabularResponseInsteadOfTruncatingRows() throws Exception {
        String sql = "SELECT e.empl_id FROM datos.empleados e ORDER BY e.empl_id";
        ConfiguredQueryService service = new ConfiguredQueryService(
                new JdbcFixture(List.of("x".repeat(66_000)))::open,
                writeConfiguration(configuration(query(
                        "Q004", true, sql, List.of(), List.of("e.empl_id")))));

        Response response = service.execute("large", ProtocolCodec.mapper().createObjectNode()
                .put("queryId", "Q004").put("pageSize", 1));

        assertFalse(response.success());
        assertEquals("PAGE_TOO_LARGE", response.code());
    }

    @Test
    void acceptsResponseBelowTcpLimitAndKeepsHeadersForEmptyResults() throws Exception {
        String sql = "SELECT e.empl_id FROM datos.empleados e ORDER BY e.empl_id";
        ConfiguredQueryService service = new ConfiguredQueryService(
                new JdbcFixture(List.of("x".repeat(65_000)))::open,
                writeConfiguration(configuration(query(
                        "Q004", true, sql, List.of(), List.of("e.empl_id")))));

        Response response = service.execute("small", ProtocolCodec.mapper().createObjectNode()
                .put("queryId", "Q004").put("pageSize", 1));

        assertTrue(response.success());
        assertEquals(1, response.data().path("columns").size());
        assertEquals(1, response.data().path("rows").size());

        JdbcFixture emptyRows = JdbcFixture.table(List.of(), List.of("empleado"), List.of(Types.VARCHAR));
        ConfiguredQueryService emptyService = new ConfiguredQueryService(emptyRows::open,
                writeConfiguration(configuration(query(
                        "Q004", true, sql, List.of(), List.of("e.empl_id")))));
        Response emptyResponse = emptyService.execute("empty",
                ProtocolCodec.mapper().createObjectNode().put("queryId", "Q004"));

        assertTrue(emptyResponse.success());
        assertEquals(1, emptyResponse.data().path("columns").size());
        assertEquals(0, emptyResponse.data().path("rows").size());
    }

    @Test
    void preservesDuplicateColumnLabelsAndNullValuesByColumnPosition() throws Exception {
        String sql = "SELECT e.empl_id, e.empl_sueldo FROM datos.empleados e ORDER BY e.empl_id";
        JdbcFixture jdbc = JdbcFixture.table(
                List.of(Arrays.<Object>asList(null, new BigDecimal("12.50"))),
                List.of("valor", "valor"), List.of(Types.VARCHAR, Types.DECIMAL));
        ConfiguredQueryService service = new ConfiguredQueryService(jdbc::open,
                writeConfiguration(configuration(query(
                        "Q004", true, sql, List.of(), List.of("e.empl_id")))));

        Response response = service.execute("duplicate-labels",
                ProtocolCodec.mapper().createObjectNode().put("queryId", "Q004"));

        assertTrue(response.success());
        assertEquals("c0", response.data().path("columns").get(0).path("key").asText());
        assertEquals("c1", response.data().path("columns").get(1).path("key").asText());
        assertEquals("valor", response.data().path("columns").get(0).path("label").asText());
        assertEquals("valor", response.data().path("columns").get(1).path("label").asText());
        assertTrue(response.data().path("rows").get(0).get(0).isNull());
        assertEquals("12.50", response.data().path("rows").get(0).get(1).asText());
    }

    @Test
    void rejectsIncorrectParameterTypesBeforeOpeningDatabase() throws Exception {
        ObjectNode parameter = ProtocolCodec.mapper().createObjectNode()
                .put("nombre", "empleadoId")
                .put("tipo", "INTEGER")
                .put("requerido", true)
                .put("posicion", 1);
        String sql = "SELECT e.empl_id FROM datos.empleados e "
                + "WHERE e.empl_id = ? ORDER BY e.empl_id";
        ConfiguredQueryService service = serviceWith(configuration(query(
                "Q004", true, sql, List.of(parameter), List.of("e.empl_id"))));
        ObjectNode payload = ProtocolCodec.mapper().createObjectNode().put("queryId", "Q004");
        payload.putObject("parameters").put("empleadoId", "no-es-entero");

        DomainException error = assertThrows(DomainException.class,
                () -> service.execute("bad-parameter", payload));

        assertEquals("VALIDATION_ERROR", error.code());
    }

    @Test
    void mapsJdbcQueryTimeoutToDomainError() throws Exception {
        String sql = "SELECT e.empl_id FROM datos.empleados e ORDER BY e.empl_id";
        JdbcFixture jdbc = JdbcFixture.failing(new SQLException("cancelled", "57014"));
        ConfiguredQueryService service = new ConfiguredQueryService(jdbc::open,
                writeConfiguration(configuration(query(
                        "Q004", true, sql, List.of(), List.of("e.empl_id")))));

        DomainException error = assertThrows(DomainException.class,
                () -> service.execute("timeout", ProtocolCodec.mapper().createObjectNode()
                        .put("queryId", "Q004")));

        assertEquals("QUERY_TIMEOUT", error.code());
    }

    @Test
    void reloadsNewQueriesAndRejectsThemAfterTheyAreDeactivated() throws Exception {
        String sql = "SELECT e.empl_id FROM datos.empleados e ORDER BY e.empl_id";
        Path path = writeConfiguration(configuration(query(
                "Q001", true, sql, List.of(), List.of("e.empl_id"))));
        JdbcFixture jdbc = new JdbcFixture(List.of("101"));
        ConfiguredQueryService service = new ConfiguredQueryService(jdbc::open, path);

        Files.writeString(path, configuration(query(
                "Q004", true, sql, List.of(), List.of("e.empl_id"))));
        service.reload();
        assertEquals("Q004", service.list("reload").data().path("consultas").get(0).path("id").asText());
        assertTrue(service.execute("execute-new",
                ProtocolCodec.mapper().createObjectNode().put("queryId", "Q004")).success());

        Files.writeString(path, configuration(query(
                "Q004", false, sql, List.of(), List.of("e.empl_id"))));
        service.reload();
        DomainException error = assertThrows(DomainException.class,
                () -> service.execute("execute-inactive",
                        ProtocolCodec.mapper().createObjectNode().put("queryId", "Q004")));
        assertEquals("QUERY_NOT_FOUND", error.code());
    }

    private ConfiguredQueryService serviceWith(String json) throws Exception {
        return new ConfiguredQueryService(connectionNeverUsed(), writeConfiguration(json));
    }

    private Path writeConfiguration(String json) throws Exception {
        Path path = temporaryDirectory.resolve("consultas.json");
        Files.writeString(path, json);
        return path;
    }

    private static String configuration(ObjectNode... definitions) throws Exception {
        ObjectNode root = ProtocolCodec.mapper().createObjectNode().put("version", 1);
        var queries = root.putArray("consultas");
        for (ObjectNode definition : definitions) {
            queries.add(definition);
        }
        return ProtocolCodec.mapper().writeValueAsString(root);
    }

    private static ObjectNode query(String id, boolean active, String sql,
                                    List<ObjectNode> parameters, List<String> order) {
        ObjectNode query = ProtocolCodec.mapper().createObjectNode()
                .put("id", id)
                .put("nombre", "Consulta " + id)
                .put("descripcion", "Consulta de prueba")
                .put("activo", active)
                .put("sql", sql)
                .put("maxFilas", 10)
                .put("timeoutSegundos", 3);
        var params = query.putArray("parametros");
        parameters.forEach(params::add);
        var stableOrder = query.putArray("ordenEstable");
        order.forEach(stableOrder::add);
        return query;
    }

    private static ConnectionProvider connectionNeverUsed() {
        return () -> {
            throw new SQLException("La conexión no debía abrirse en esta prueba.");
        };
    }

    private static final class JdbcFixture {
        private final List<List<Object>> rows;
        private final List<String> columnLabels;
        private final List<Integer> columnTypes;
        private final SQLException queryFailure;
        private final AtomicBoolean readOnly = new AtomicBoolean();
        private final AtomicInteger commits = new AtomicInteger();
        private final AtomicInteger rowIndex = new AtomicInteger(-1);
        private final AtomicInteger queryTimeout = new AtomicInteger();
        private final AtomicReference<String> sql = new AtomicReference<>();
        private final java.util.Map<Integer, Object> boundValues = new java.util.HashMap<>();

        private JdbcFixture(List<String> rows) {
            this(rows.stream().map(value -> List.<Object>of(value)).toList(),
                    List.of("empleado"), List.of(Types.VARCHAR), null);
        }

        private JdbcFixture(List<List<Object>> rows, List<String> columnLabels,
                            List<Integer> columnTypes, SQLException queryFailure) {
            this.rows = new ArrayList<>(rows);
            this.columnLabels = columnLabels;
            this.columnTypes = columnTypes;
            this.queryFailure = queryFailure;
        }

        private static JdbcFixture table(List<List<Object>> rows, List<String> columnLabels,
                                         List<Integer> columnTypes) {
            return new JdbcFixture(rows, columnLabels, columnTypes, null);
        }

        private static JdbcFixture failing(SQLException failure) {
            return new JdbcFixture(List.of(), List.of("empleado"),
                    List.of(Types.VARCHAR), failure);
        }

        Connection open() {
            ResultSetMetaData metadata = proxy(ResultSetMetaData.class, (method, arguments) -> switch (method) {
                case "getColumnCount" -> columnLabels.size();
                case "getColumnLabel" -> columnLabels.get((Integer) arguments[0] - 1);
                case "getColumnType" -> columnTypes.get((Integer) arguments[0] - 1);
                default -> defaultValue(method);
            });
            ResultSet resultSet = proxy(ResultSet.class, (method, arguments) -> switch (method) {
                case "getMetaData" -> metadata;
                case "next" -> rowIndex.incrementAndGet() < rows.size();
                case "getObject" -> rows.get(rowIndex.get()).get((Integer) arguments[0] - 1);
                case "getString" -> {
                    Object value = rows.get(rowIndex.get()).get((Integer) arguments[0] - 1);
                    yield value == null ? null : value.toString();
                }
                default -> defaultValue(method);
            });
            PreparedStatement statement = proxy(PreparedStatement.class, (method, arguments) -> {
                if ("executeQuery".equals(method)) {
                    if (queryFailure != null) {
                        throw queryFailure;
                    }
                    return resultSet;
                }
                if ("setQueryTimeout".equals(method)) {
                    queryTimeout.set((Integer) arguments[0]);
                } else if (method.startsWith("set") && arguments.length > 1) {
                    boundValues.put((Integer) arguments[0],
                            arguments[1]);
                }
                return defaultValue(method);
            });
            return proxy(Connection.class, (method, arguments) -> {
                if ("setReadOnly".equals(method)) {
                    readOnly.set((Boolean) arguments[0]);
                } else if ("isReadOnly".equals(method)) {
                    return readOnly.get();
                } else if ("prepareStatement".equals(method)) {
                    sql.set((String) arguments[0]);
                    return statement;
                } else if ("commit".equals(method)) {
                    commits.incrementAndGet();
                }
                return defaultValue(method);
            });
        }
    }

    @FunctionalInterface
    private interface MethodCall {
        Object invoke(String method, Object[] arguments) throws Throwable;
    }

    private static <T> T proxy(Class<T> type, MethodCall call) {
        return type.cast(Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[]{type},
                (proxy, method, arguments) -> call.invoke(method.getName(),
                        arguments == null ? new Object[0] : arguments)));
    }

    private static Object defaultValue(String method) {
        return switch (method) {
            case "isClosed", "isWrapperFor" -> false;
            case "getUpdateCount", "getFetchSize", "getMaxRows" -> 0;
            default -> null;
        };
    }

}
