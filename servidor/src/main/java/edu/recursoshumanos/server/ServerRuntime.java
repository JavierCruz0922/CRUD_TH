package edu.recursoshumanos.server;

import edu.recursoshumanos.protocol.Response;
import java.io.IOException;
import java.net.InetAddress;
import java.net.InetSocketAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.SocketException;
import java.nio.file.Path;
import java.sql.DriverManager;
import java.sql.SQLException;
import java.time.Instant;
import java.util.ArrayList;
import java.util.Set;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ConcurrentHashMap;
import java.util.concurrent.RejectedExecutionException;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;
import java.util.concurrent.atomic.AtomicInteger;
import java.util.concurrent.atomic.AtomicLong;

final class ServerRuntime {
    enum State {
        STOPPED, STARTING, RUNNING, STOPPING, ERROR
    }

    enum DatabaseStatus {
        NOT_CHECKED, CHECKING, AVAILABLE, UNAVAILABLE
    }

    record Snapshot(State state, DatabaseStatus databaseStatus, Instant databaseCheckedAt,
                    String host, int port, int activeConnections, long requests, long failures) {
    }

    interface Listener {
        void onSnapshot(Snapshot snapshot);

        void onEvent(String message);
    }

    @FunctionalInterface
    interface ServiceFactory {
        HrService create(ServerConfig config) throws Exception;
    }

    private static final Listener NO_OP_LISTENER = new Listener() {
        @Override
        public void onSnapshot(Snapshot snapshot) {
        }

        @Override
        public void onEvent(String message) {
        }
    };

    private final Object lifecycleLock = new Object();
    private final ServiceFactory serviceFactory;
    private final Listener listener;
    private final Set<Socket> activeSockets = ConcurrentHashMap.newKeySet();
    private final AtomicInteger activeConnections = new AtomicInteger();
    private final AtomicLong requests = new AtomicLong();
    private final AtomicLong failures = new AtomicLong();
    private volatile State state = State.STOPPED;
    private volatile DatabaseStatus databaseStatus = DatabaseStatus.NOT_CHECKED;
    private volatile Instant databaseCheckedAt;
    private volatile ServerConfig config;
    private volatile ServerSocket serverSocket;
    private volatile ThreadPoolExecutor workers;
    private volatile Thread lifecycleThread;

    ServerRuntime(ServiceFactory serviceFactory, Listener listener) {
        this.serviceFactory = serviceFactory;
        this.listener = listener == null ? NO_OP_LISTENER : listener;
    }

    static ServerRuntime production(Listener listener) {
        return new ServerRuntime(config -> {
            DriverManager.setLoginTimeout(5);
            ConnectionFactory connections = new ConnectionFactory(config);
            Path queryPath = QueryConfigPath.resolve(System.getenv(), Path.of("").toAbsolutePath());
            ConfiguredQueryService queries = new ConfiguredQueryService(connections, queryPath);
            ServerMain.validateDatabase(connections);
            return new HrService(connections, queries);
        }, listener);
    }

    void start(ServerConfig serverConfig) {
        if (serverConfig == null) {
            throw new IllegalArgumentException("La configuración del servidor es obligatoria.");
        }
        synchronized (lifecycleLock) {
            if (state != State.STOPPED && state != State.ERROR) {
                throw new IllegalStateException("El servidor no está detenido.");
            }
            if (lifecycleThread != null && lifecycleThread.isAlive()) {
                throw new IllegalStateException("El ciclo de vida anterior aún está finalizando.");
            }
            config = serverConfig;
            state = State.STARTING;
            databaseStatus = DatabaseStatus.NOT_CHECKED;
            databaseCheckedAt = null;
            Thread thread = new Thread(() -> run(serverConfig), "rh-server-runtime");
            lifecycleThread = thread;
            publishSnapshot();
            thread.start();
        }
        publishEvent("Inicio solicitado en " + serverConfig.host() + ":" + serverConfig.port());
    }

    void stop() {
        ServerSocket server;
        ArrayList<Socket> clients;
        synchronized (lifecycleLock) {
            if (state == State.STOPPED || state == State.ERROR || state == State.STOPPING) {
                return;
            }
            state = State.STOPPING;
            server = serverSocket;
            clients = new ArrayList<>(activeSockets);
            publishSnapshot();
        }
        publishEvent("Apagado solicitado; los clientes con operaciones en curso pueden no recibir confirmación.");
        close(server);
        for (Socket client : clients) {
            close(client);
        }
    }

    void await() throws InterruptedException {
        Thread thread = lifecycleThread;
        if (thread != null && thread != Thread.currentThread()) {
            thread.join();
        }
    }

    State state() {
        return state;
    }

    Snapshot snapshot() {
        ServerConfig current = config;
        return new Snapshot(state, databaseStatus, databaseCheckedAt,
                current == null ? "127.0.0.1" : current.host(),
                current == null ? 5050 : current.port(),
                activeConnections.get(), requests.get(), failures.get());
    }

    void requestCompleted(String requestId, String operation, Response response, long durationMs) {
        requests.incrementAndGet();
        if (response == null || !response.success()) {
            failures.incrementAndGet();
        }
        String safeId = safe(requestId);
        String safeOperation = safe(operation);
        String code = response == null ? "NO_RESPONSE" : safe(response.code());
        publishEvent("requestId=" + safeId + " operation=" + safeOperation
                + " code=" + code + " durationMs=" + durationMs);
        publishSnapshot();
    }

    void protocolError(String message) {
        failures.incrementAndGet();
        publishEvent(message);
        publishSnapshot();
    }

    void connectionClosed(Socket socket) {
        if (activeSockets.remove(socket)) {
            activeConnections.decrementAndGet();
            publishSnapshot();
        }
    }

    void reportTechnicalEvent(String message) {
        publishEvent(message);
    }

    private void run(ServerConfig serverConfig) {
        boolean failed = false;
        ThreadPoolExecutor localWorkers = null;
        try {
            InetAddress bindAddress = InetAddress.getByName(serverConfig.host());
            if (!bindAddress.isLoopbackAddress()) {
                throw new IllegalArgumentException(
                        "El servidor solo puede escuchar en una dirección loopback.");
            }
            databaseStatus = DatabaseStatus.CHECKING;
            publishSnapshot();
            HrService service = serviceFactory.create(serverConfig);
            databaseStatus = DatabaseStatus.AVAILABLE;
            databaseCheckedAt = Instant.now();
            publishEvent("Base de datos y estructura verificadas mediante consultas de solo lectura.");
            publishSnapshot();

            ServerSocket socket = new ServerSocket();
            synchronized (lifecycleLock) {
                if (state != State.STARTING) {
                    close(socket);
                    publishEvent("Inicio cancelado antes de abrir la escucha.");
                    return;
                }
                serverSocket = socket;
            }
            socket.bind(new InetSocketAddress(bindAddress, serverConfig.port()), 50);
            localWorkers = new ThreadPoolExecutor(
                    4, 16, 60, TimeUnit.SECONDS, new ArrayBlockingQueue<>(64),
                    runnable -> {
                        Thread worker = new Thread(runnable, "rh-client-handler");
                        worker.setDaemon(false);
                        return worker;
                    }, new ThreadPoolExecutor.AbortPolicy());
            synchronized (lifecycleLock) {
                if (state != State.STARTING) {
                    localWorkers.shutdown();
                    close(socket);
                    publishEvent("Inicio cancelado antes de activar la escucha.");
                    return;
                }
                workers = localWorkers;
                state = State.RUNNING;
                publishSnapshot();
            }
            publishEvent("Servidor TCP escuchando en " + bindAddress.getHostAddress()
                    + ":" + serverConfig.port());

            while (state == State.RUNNING) {
                Socket client;
                try {
                    client = socket.accept();
                } catch (SocketException ex) {
                    if (state == State.STOPPING || socket.isClosed()) {
                        break;
                    }
                    throw ex;
                }
                synchronized (lifecycleLock) {
                    if (state != State.RUNNING) {
                        close(client);
                        break;
                    }
                    activeSockets.add(client);
                    activeConnections.incrementAndGet();
                }
                publishSnapshot();
                try {
                    localWorkers.execute(new ClientHandler(client, service, this));
                } catch (RejectedExecutionException ex) {
                    connectionClosed(client);
                    ClientHandler.reject(client);
                    failures.incrementAndGet();
                    publishEvent("Conexión rechazada: servidor ocupado (SERVER_BUSY).");
                    publishSnapshot();
                }
            }
        } catch (Exception ex) {
            if (databaseStatus == DatabaseStatus.CHECKING) {
                databaseStatus = DatabaseStatus.UNAVAILABLE;
                databaseCheckedAt = Instant.now();
            }
            if (state != State.STOPPING) {
                failed = true;
                state = State.ERROR;
                publishEvent("Error de inicio/servicio: " + safeError(ex, serverConfig));
                publishSnapshot();
            } else {
                publishEvent("Inicio cancelado durante la validación del servidor.");
            }
        } finally {
            close(serverSocket);
            serverSocket = null;
            for (Socket client : new ArrayList<>(activeSockets)) {
                close(client);
            }
            if (localWorkers != null) {
                localWorkers.shutdown();
                boolean waitingReported = false;
                boolean terminated = false;
                boolean interrupted = false;
                while (!terminated) {
                    try {
                        terminated = localWorkers.awaitTermination(30, TimeUnit.SECONDS);
                        if (!terminated && !waitingReported) {
                            waitingReported = true;
                            publishEvent("El cierre espera solicitudes activas; no se interrumpen transacciones.");
                        }
                    } catch (InterruptedException ex) {
                        interrupted = true;
                        publishEvent("El cierre fue interrumpido; el pool conserva su apagado ordenado.");
                    }
                }
                if (interrupted) {
                    Thread.currentThread().interrupt();
                }
            }
            synchronized (lifecycleLock) {
                workers = null;
                if (!failed) {
                    state = State.STOPPED;
                } else {
                    state = State.ERROR;
                }
                lifecycleThread = null;
                publishSnapshot();
            }
            publishEvent(failed ? "Servidor detenido con error; puede corregir la configuración y reintentar."
                    : "Servidor detenido.");
        }
    }

    private void publishSnapshot() {
        listener.onSnapshot(snapshot());
    }

    private void publishEvent(String message) {
        listener.onEvent(message);
    }

    private void close(ServerSocket socket) {
        if (socket != null) {
            try {
                socket.close();
            } catch (IOException ex) {
                publishEvent("No se pudo cerrar el socket de escucha (" + ex.getClass().getSimpleName() + ").");
            }
        }
    }

    private void close(Socket socket) {
        if (socket != null) {
            try {
                socket.close();
            } catch (IOException ex) {
                publishEvent("No se pudo cerrar un socket de cliente (" + ex.getClass().getSimpleName() + ").");
            }
        }
    }

    private static String safeError(Exception exception, ServerConfig config) {
        String message = exception.getMessage();
        if (message == null || message.isBlank()) {
            return exception.getClass().getSimpleName();
        }
        String safeMessage = message;
        if (!config.dbPassword().isBlank()) {
            safeMessage = safeMessage.replace(config.dbPassword(), "[redacted]");
        }
        if (!config.dbUser().isBlank()) {
            safeMessage = safeMessage.replace(config.dbUser(), "[redacted]");
        }
        if (!config.jdbcUrl().isBlank()) {
            safeMessage = safeMessage.replace(config.jdbcUrl(), "[redacted]");
        }
        return safeMessage;
    }

    private static String safe(String value) {
        return value == null ? "-" : value.replaceAll("[^A-Za-z0-9._-]", "_");
    }
}
