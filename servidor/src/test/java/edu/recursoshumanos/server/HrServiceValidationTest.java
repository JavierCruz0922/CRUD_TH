package edu.recursoshumanos.server;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertTrue;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import edu.recursoshumanos.protocol.Request;
import edu.recursoshumanos.protocol.Response;
import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import org.junit.jupiter.api.Test;

class HrServiceValidationTest {
    private final HrService service = new HrService(null);

    @Test
    void rejectsNonPositiveIdentifiersWithoutOpeningDatabase() {
        Response response = service.handle(new Request(1, "test-1", "INSERT_PAIS",
                JsonNodeFactory.instance.objectNode().put("paisId", 0).put("nombre", "Demo")));

        assertEquals(false, response.success());
        assertEquals("VALIDATION_ERROR", response.code());
    }

    @Test
    void rejectsUnsupportedOperationWithoutOpeningDatabase() {
        Response response = service.handle(new Request(1, "test-2", "SQL",
                JsonNodeFactory.instance.objectNode()));

        assertEquals("UNSUPPORTED_OPERATION", response.code());
    }

    @Test
    void rejectsIncompatibleProtocolVersion() {
        Response response = service.handle(new Request(2, "test-3", "PING", null));

        assertEquals("BAD_REQUEST", response.code());
    }

    @Test
    void rejectsExtraFieldsForEmployeeRetirement() {
        Response response = service.handle(new Request(1, "test-4", "DELETE_EMPLEADO",
                JsonNodeFactory.instance.objectNode()
                        .put("empleadoId", 1)
                        .put("historicoId", 2)
                        .put("fechaRetiro", "2026-01-01")));

        assertEquals(false, response.success());
        assertEquals("BAD_REQUEST", response.code());
    }

    @Test
    void rejectsNonEditableFieldsInCompleteEmployeeUpdates() {
        Response response = service.handle(new Request(1, "test-5", "UPDATE_EMPLEADO_COMPLETO",
                JsonNodeFactory.instance.objectNode()
                        .put("empleadoId", 1)
                        .set("cambios", JsonNodeFactory.instance.objectNode().put("empl_activo", "N"))));

        assertEquals(false, response.success());
        assertEquals("VALIDATION_ERROR", response.code());
    }

    @Test
    void rejectsExtraTopLevelFieldsForCatalogUpdates() {
        var payload = JsonNodeFactory.instance.objectNode()
                .put("paisId", 1)
                .put("sql", "DROP TABLE datos.paises");
        payload.set("cambios", JsonNodeFactory.instance.objectNode().put("nombre", "Demo"));
        Response response = service.handle(new Request(1, "test-6", "UPDATE_PAIS",
                payload));

        assertEquals(false, response.success());
        assertEquals("BAD_REQUEST", response.code());
    }

    @Test
    void rejectsEmployeeAsTheirOwnManagerBeforeOpeningDatabase() {
        var payload = JsonNodeFactory.instance.objectNode()
                .put("empleadoId", 7)
                .put("primerNombre", "Prueba")
                .put("email", "prueba@example.invalid")
                .put("fechaNacimiento", "1990-01-01")
                .put("sueldo", 1000)
                .put("cargoId", 1)
                .put("gerenteId", 7)
                .put("departamentoId", 1);
        HrService isolatedService = new HrService(() -> {
            throw new AssertionError("Validation must happen before opening the database.");
        });

        Response response = isolatedService.handle(
                new Request(1, "self-manager", "INSERT_EMPLEADO", payload));

        assertFalse(response.success());
        assertEquals("VALIDATION_ERROR", response.code());
    }

    @Test
    void rejectsEmployeeAsTheirOwnManagerDuringCompleteUpdate() {
        var changes = JsonNodeFactory.instance.objectNode().put("gerenteId", 44);
        var payload = JsonNodeFactory.instance.objectNode()
                .put("empleadoId", 44)
                .set("cambios", changes);
        HrService isolatedService = new HrService(() -> {
            throw new AssertionError("Validation must happen before opening the database.");
        });

        Response response = isolatedService.handle(
                new Request(1, "self-manager-update", "UPDATE_EMPLEADO_COMPLETO", payload));

        assertFalse(response.success());
        assertEquals("VALIDATION_ERROR", response.code());
    }

    @Test
    void mapsDuplicateEmployeeEmailConstraintWithoutLeakingDatabaseDetails() {
        String[] insertSql = {null};
        Connection connection = (Connection) Proxy.newProxyInstance(
                Connection.class.getClassLoader(), new Class<?>[]{Connection.class},
                (proxy, method, args) -> {
                    if (method.getName().equals("prepareStatement")) {
                        insertSql[0] = (String) args[0];
                        return Proxy.newProxyInstance(
                                PreparedStatement.class.getClassLoader(),
                                new Class<?>[]{PreparedStatement.class},
                                (statementProxy, statementMethod, statementArgs) -> {
                                    if (statementMethod.getName().equals("executeUpdate")) {
                                        throw new SQLException("private duplicate email detail", "23505");
                                    }
                                    return null;
                                });
                    }
                    return null;
                });
        HrService isolatedService = new HrService(() -> connection);
        var payload = JsonNodeFactory.instance.objectNode()
                .put("empleadoId", 52)
                .put("primerNombre", "Duplicado")
                .put("email", "duplicado@example.invalid")
                .put("fechaNacimiento", "1990-01-01")
                .put("sueldo", 1000)
                .put("cargoId", 1)
                .put("departamentoId", 1);

        Response response = isolatedService.handle(
                new Request(1, "duplicate-email", "INSERT_EMPLEADO", payload));

        assertFalse(response.success());
        assertEquals("DUPLICATE_KEY", response.code());
        assertTrue(insertSql[0].contains("empl_email"));
        assertFalse(response.message().contains("private duplicate email detail"));
    }
}
