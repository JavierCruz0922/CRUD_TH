package edu.recursoshumanos.client;

import com.fasterxml.jackson.databind.JsonNode;
import edu.recursoshumanos.protocol.ProtocolCodec;
import edu.recursoshumanos.protocol.Request;
import edu.recursoshumanos.protocol.Response;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.net.InetSocketAddress;
import java.net.Socket;
import java.util.UUID;

final class SocketClient implements AutoCloseable {
    private final Socket socket;
    private final DataInputStream input;
    private final DataOutputStream output;

    SocketClient(String host, int port) throws IOException {
        socket = new Socket();
        socket.connect(new InetSocketAddress(host, port), 5_000);
        socket.setSoTimeout(30_000);
        input = new DataInputStream(socket.getInputStream());
        output = new DataOutputStream(socket.getOutputStream());
    }

    Response send(String operation, JsonNode payload) throws IOException {
        Request request = new Request(Request.CURRENT_VERSION,
                UUID.randomUUID().toString(), operation, payload);
        ProtocolCodec.write(output, request);
        Response response = ProtocolCodec.read(input, Response.class);
        if (response.version() != Request.CURRENT_VERSION) {
            throw new IOException("La versión de respuesta no es compatible.");
        }
        boolean busyWithoutCorrelation = response.requestId() == null
                && "SERVER_BUSY".equals(response.code());
        if (!busyWithoutCorrelation && !request.requestId().equals(response.requestId())) {
            throw new IOException("La respuesta no corresponde a la solicitud enviada.");
        }
        return response;
    }

    @Override
    public void close() throws IOException {
        socket.close();
    }
}
