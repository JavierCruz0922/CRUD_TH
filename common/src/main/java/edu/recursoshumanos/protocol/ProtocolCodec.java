package edu.recursoshumanos.protocol;

import com.fasterxml.jackson.databind.ObjectMapper;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.nio.charset.StandardCharsets;

public final class ProtocolCodec {
    public static final int MAX_MESSAGE_BYTES = 64 * 1024;
    private static final ObjectMapper MAPPER = new ObjectMapper();

    private ProtocolCodec() {
    }

    public static void write(DataOutputStream output, Object message) throws IOException {
        byte[] bytes = MAPPER.writeValueAsBytes(message);
        if (bytes.length == 0 || bytes.length > MAX_MESSAGE_BYTES) {
            throw new IOException("El mensaje supera el límite permitido.");
        }
        output.writeInt(bytes.length);
        output.write(bytes);
        output.flush();
    }

    public static <T> T read(DataInputStream input, Class<T> type) throws IOException {
        final int length;
        try {
            length = input.readInt();
        } catch (EOFException ex) {
            throw ex;
        }
        if (length <= 0 || length > MAX_MESSAGE_BYTES) {
            throw new IOException("Longitud de mensaje no válida.");
        }
        byte[] bytes = new byte[length];
        input.readFully(bytes);
        try {
            return MAPPER.readValue(new String(bytes, StandardCharsets.UTF_8), type);
        } catch (IOException ex) {
            throw new IOException("JSON no válido.", ex);
        }
    }

    public static ObjectMapper mapper() {
        return MAPPER;
    }
}
