package edu.recursoshumanos.client;

import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertTrue;
import edu.recursoshumanos.protocol.ProtocolCodec;
import edu.recursoshumanos.protocol.Request;
import edu.recursoshumanos.protocol.Response;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;

class SocketClientTest {
    @Test
    void exchangesCorrelatedRequestAndResponseOverLoopback() throws Exception {
        InetAddress loopback = InetAddress.getLoopbackAddress();
        try (ServerSocket server = new ServerSocket(0, 1, loopback)) {
            ExecutorService executor = Executors.newSingleThreadExecutor();
            try {
                Future<?> peer = executor.submit(() -> {
                    try (Socket socket = server.accept();
                         DataInputStream input = new DataInputStream(socket.getInputStream());
                         DataOutputStream output = new DataOutputStream(socket.getOutputStream())) {
                        Request request = ProtocolCodec.read(input, Request.class);
                        assertEquals("PING", request.operation());
                        ProtocolCodec.write(output,
                                Response.success(request.requestId(), "Disponible",
                                        ProtocolCodec.mapper().createObjectNode().put("status", "UP")));
                    } catch (Exception ex) {
                        throw new RuntimeException(ex);
                    }
                });
                try (SocketClient client = new SocketClient(loopback.getHostAddress(), server.getLocalPort())) {
                    Response response = client.send("PING", null);
                    assertTrue(response.success());
                    assertEquals("OK", response.code());
                }
                peer.get(5, TimeUnit.SECONDS);
            } finally {
                executor.shutdownNow();
            }
        }
    }
}
