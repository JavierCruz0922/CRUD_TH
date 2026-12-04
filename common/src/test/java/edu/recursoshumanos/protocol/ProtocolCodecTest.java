package edu.recursoshumanos.protocol;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertThrows;
import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import org.junit.jupiter.api.Test;

class ProtocolCodecTest {
    @Test
    void roundTripsUtf8Request() throws IOException {
        Request request = new Request(1, "id-1", "INSERT_PAIS",
                ProtocolCodec.mapper().createObjectNode().put("nombre", "Bogotá"));
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        ProtocolCodec.write(new DataOutputStream(bytes), request);

        Request result = ProtocolCodec.read(
                new DataInputStream(new ByteArrayInputStream(bytes.toByteArray())), Request.class);
        assertEquals(request, result);
    }

    @Test
    void rejectsFrameOverConfiguredLimitBeforeReadingBody() {
        ByteArrayOutputStream bytes = new ByteArrayOutputStream();
        try {
            new DataOutputStream(bytes).writeInt(ProtocolCodec.MAX_MESSAGE_BYTES + 1);
        } catch (IOException ex) {
            throw new AssertionError(ex);
        }
        assertThrows(IOException.class, () -> ProtocolCodec.read(
                new DataInputStream(new ByteArrayInputStream(bytes.toByteArray())), Request.class));
    }
}
