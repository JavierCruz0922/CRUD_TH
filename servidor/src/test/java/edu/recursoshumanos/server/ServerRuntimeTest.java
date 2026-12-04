package edu.recursoshumanos.server;

import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import edu.recursoshumanos.protocol.ProtocolCodec;
import edu.recursoshumanos.protocol.Request;
import edu.recursoshumanos.protocol.Response;
import java.io.DataInputStream;
import java.io.DataOutputStream;
import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.sql.SQLException;
import java.time.Duration;
import java.util.List;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.CopyOnWriteArrayList;
import java.util.concurrent.TimeUnit;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertThrows;
import static org.junit.jupiter.api.Assertions.assertTrue;

class ServerRuntimeTest {
    @Test
    void servesConcurrentClientsTracksMetricsAndStopsCleanly() throws Exception {
        TestListener listener = new TestListener();
        ServerRuntime runtime = new ServerRuntime(config -> pingService(), listener);
        ServerConfig firstConfig = config(availablePort());
        runtime.start(firstConfig);
        awaitState(runtime, ServerRuntime.State.RUNNING);

        try (Socket first = connect(firstConfig.port());
             Socket second = connect(firstConfig.port())) {
            assertTrue(send(first, "PING").success());
            assertTrue(send(second, "PING").success());
            await(() -> runtime.snapshot().requests() == 2, Duration.ofSeconds(5));
            assertEquals(2, runtime.snapshot().activeConnections());
        } finally {
            runtime.stop();
        }
        awaitState(runtime, ServerRuntime.State.STOPPED);
        assertEquals(0, runtime.snapshot().activeConnections());
        assertEquals(2, runtime.snapshot().requests());
        assertEquals(0, runtime.snapshot().failures());

        ServerConfig restartConfig = config(availablePort());
        runtime.start(restartConfig);
        awaitState(runtime, ServerRuntime.State.RUNNING);
        runtime.stop();
        awaitState(runtime, ServerRuntime.State.STOPPED);
        assertTrue(listener.events.stream().anyMatch(event -> event.contains("Servidor detenido.")));
    }

    @Test
    void malformedJsonIsRejectedAndDoesNotStopTheListener() throws Exception {
        TestListener listener = new TestListener();
        ServerRuntime runtime = new ServerRuntime(config -> pingService(), listener);
        ServerConfig serverConfig = config(availablePort());
        runtime.start(serverConfig);
        awaitState(runtime, ServerRuntime.State.RUNNING);

        try (Socket malformed = connect(serverConfig.port())) {
            DataOutputStream output = new DataOutputStream(malformed.getOutputStream());
            DataInputStream input = new DataInputStream(malformed.getInputStream());
            output.writeInt(1);
            output.writeByte('{');
            output.flush();
            Response response = ProtocolCodec.read(input, Response.class);
            assertEquals("BAD_REQUEST", response.code());
        }

        try (Socket valid = connect(serverConfig.port())) {
            assertTrue(send(valid, "PING").success());
        } finally {
            runtime.stop();
        }
        awaitState(runtime, ServerRuntime.State.STOPPED);
        assertTrue(listener.events.stream()
                .anyMatch(event -> event.contains("Trama o JSON no válidos")));
    }

    @Test
    void reportsBindFailureAndCanRestartAfterThePortIsReleased() throws Exception {
        TestListener listener = new TestListener();
        ServerRuntime runtime = new ServerRuntime(config -> pingService(), listener);
        try (ServerSocket occupied = new ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"))) {
            runtime.start(config(occupied.getLocalPort()));
            awaitState(runtime, ServerRuntime.State.ERROR);
            runtime.await();
            assertTrue(listener.events.stream().anyMatch(event -> event.contains("Error de inicio/servicio")));
        }

        ServerConfig retryConfig = config(availablePort());
        runtime.start(retryConfig);
        awaitState(runtime, ServerRuntime.State.RUNNING);
        runtime.stop();
        awaitState(runtime, ServerRuntime.State.STOPPED);
    }

    @Test
    void reportsDatabaseFailureWithoutExposingConnectionSecrets() throws Exception {
        TestListener listener = new TestListener();
        ServerConfig config = config(availablePort());
        ServerRuntime runtime = new ServerRuntime(
                ignored -> {
                    throw new SQLException("connection failed " + config.jdbcUrl()
                            + " user=" + config.dbUser() + " password=" + config.dbPassword());
                }, listener);

        runtime.start(config);
        awaitState(runtime, ServerRuntime.State.ERROR);
        runtime.await();

        assertEquals(ServerRuntime.DatabaseStatus.UNAVAILABLE, runtime.snapshot().databaseStatus());
        assertFalse(listener.events.toString().contains(config.dbPassword()));
        assertFalse(listener.events.toString().contains(config.dbUser()));
        assertFalse(listener.events.toString().contains(config.jdbcUrl()));
    }

    @Test
    void stopDuringDatabaseBootstrapCancelsBeforeOpeningTheListener() throws Exception {
        CountDownLatch bootstrapStarted = new CountDownLatch(1);
        CountDownLatch continueBootstrap = new CountDownLatch(1);
        TestListener listener = new TestListener();
        ServerRuntime runtime = new ServerRuntime(config -> {
            bootstrapStarted.countDown();
            if (!continueBootstrap.await(5, TimeUnit.SECONDS)) {
                throw new SQLException("Timed out waiting for test bootstrap release.");
            }
            return pingService();
        }, listener);
        int port = availablePort();
        runtime.start(config(port));

        assertTrue(bootstrapStarted.await(5, TimeUnit.SECONDS));
        runtime.stop();
        continueBootstrap.countDown();
        awaitState(runtime, ServerRuntime.State.STOPPED);
        runtime.await();

        try (Socket probe = new Socket()) {
            assertThrows(IOException.class,
                    () -> probe.connect(new InetSocketAddress("127.0.0.1", port), 200));
        }
        assertTrue(listener.events.stream().anyMatch(event -> event.contains("Inicio cancelado")));
    }

    @Test
    void doesNotCallDatabaseBootstrapForNonLoopbackAddress() throws Exception {
        TestListener listener = new TestListener();
        ServerRuntime runtime = new ServerRuntime(
                ignored -> {
                    throw new AssertionError("Database bootstrap must not run for a non-loopback bind.");
                }, listener);

        runtime.start(new ServerConfig("192.0.2.1", availablePort(),
                "jdbc:postgresql://localhost/db", "test-user", "test-password"));
        awaitState(runtime, ServerRuntime.State.ERROR);
        runtime.await();

        assertEquals(ServerRuntime.DatabaseStatus.NOT_CHECKED, runtime.snapshot().databaseStatus());
        assertTrue(listener.events.toString().contains("loopback"));
    }

    private static HrService pingService() {
        return new HrService(() -> {
            throw new SQLException("PING must not open the database.");
        });
    }

    private static ServerConfig config(int port) {
        return new ServerConfig("127.0.0.1", port,
                "jdbc:postgresql://127.0.0.1:5432/test_db", "test-user", "test-password");
    }

    private static Socket connect(int port) throws IOException {
        Socket socket = new Socket();
        socket.connect(new InetSocketAddress("127.0.0.1", port), 2_000);
        socket.setSoTimeout(2_000);
        return socket;
    }

    private static Response send(Socket socket, String operation) throws IOException {
        Request request = new Request(Request.CURRENT_VERSION, "runtime-test", operation,
                JsonNodeFactory.instance.objectNode());
        DataOutputStream output = new DataOutputStream(socket.getOutputStream());
        DataInputStream input = new DataInputStream(socket.getInputStream());
        ProtocolCodec.write(output, request);
        return ProtocolCodec.read(input, Response.class);
    }

    private static int availablePort() throws IOException {
        try (ServerSocket socket = new ServerSocket(0, 50, InetAddress.getByName("127.0.0.1"))) {
            return socket.getLocalPort();
        }
    }

    private static void awaitState(ServerRuntime runtime, ServerRuntime.State expected)
            throws InterruptedException {
        await(() -> runtime.state() == expected, Duration.ofSeconds(5));
    }

    private static void await(Check condition, Duration timeout) throws InterruptedException {
        long deadline = System.nanoTime() + timeout.toNanos();
        while (!condition.done() && System.nanoTime() < deadline) {
            TimeUnit.MILLISECONDS.sleep(10);
        }
        assertTrue(condition.done(), "Condition was not satisfied within " + timeout);
    }

    @FunctionalInterface
    private interface Check {
        boolean done();
    }

    private static final class TestListener implements ServerRuntime.Listener {
        private final List<String> events = new CopyOnWriteArrayList<>();

        @Override
        public void onSnapshot(ServerRuntime.Snapshot snapshot) {
        }

        @Override
        public void onEvent(String message) {
            events.add(message);
        }
    }
}
