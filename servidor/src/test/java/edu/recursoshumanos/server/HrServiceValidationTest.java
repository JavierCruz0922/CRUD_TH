package edu.recursoshumanos.server;

import static org.junit.jupiter.api.Assertions.assertEquals;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import edu.recursoshumanos.protocol.Request;
import edu.recursoshumanos.protocol.Response;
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
}
