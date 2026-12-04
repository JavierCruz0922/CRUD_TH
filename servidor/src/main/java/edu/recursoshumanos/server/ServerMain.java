package edu.recursoshumanos.server;

import java.io.IOException;
import java.net.InetAddress;
import java.net.ServerSocket;
import java.net.Socket;
import java.net.SocketException;
import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.HashSet;
import java.util.Set;
import java.util.concurrent.ArrayBlockingQueue;
import java.util.concurrent.ThreadPoolExecutor;
import java.util.concurrent.TimeUnit;

public final class ServerMain {
    private static final Set<String> REQUIRED_COLUMNS = Set.of(
            "paises.pais_id", "paises.pais_nombre",
            "ciudades.ciud_id", "ciudades.ciud_pais_id", "ciudades.ciud_nombre",
            "localizaciones.localiz_id", "localizaciones.localiz_ciudad_id", "localizaciones.localiz_direccion",
            "departamentos.dpto_id", "departamentos.dpto_nombre", "departamentos.dpto_localiz_id",
            "cargos.cargo_id", "cargos.cargo_nombre", "cargos.cargo_sueldo_minimo", "cargos.cargo_sueldo_maximo",
            "empleados.empl_id", "empleados.empl_primer_nombre", "empleados.empl_segundo_nombre",
            "empleados.empl_email", "empleados.empl_fecha_nac", "empleados.empl_sueldo",
            "empleados.empl_comision", "empleados.empl_cargo_id", "empleados.empl_gerente_id",
            "empleados.empl_dpto_id", "empleados.empl_activo",
            "historico.emphist_id", "historico.emphist_empl_id", "historico.emphist_fecha_retiro",
            "historico.emphist_cargo_id", "historico.emphist_dpto_id");

    private ServerMain() {
    }

    public static void main(String[] args) {
        try {
            run(ServerConfig.load());
        } catch (IOException | SQLException | IllegalArgumentException ex) {
            System.err.println("No se pudo iniciar el servidor: " + ex.getMessage());
            System.exit(1);
        }
    }

    private static void run(ServerConfig config) throws IOException, SQLException {
        DriverManager.setLoginTimeout(5);
        InetAddress bindAddress = InetAddress.getByName(config.host());
        if (!bindAddress.isLoopbackAddress()) {
            throw new IllegalArgumentException("El servidor solo puede escuchar en una dirección loopback.");
        }
        ConnectionFactory connections = new ConnectionFactory(config);
        validateDatabase(connections);
        HrService service = new HrService(connections);
        ThreadPoolExecutor workers = new ThreadPoolExecutor(
                4, 16, 60, TimeUnit.SECONDS, new ArrayBlockingQueue<>(64),
                runnable -> {
                    Thread thread = new Thread(runnable, "rh-client-handler");
                    thread.setDaemon(false);
                    return thread;
                },
                new ThreadPoolExecutor.AbortPolicy());
        Runtime.getRuntime().addShutdownHook(new Thread(() -> {
            workers.shutdown();
            try {
                if (!workers.awaitTermination(5, TimeUnit.SECONDS)) {
                    workers.shutdownNow();
                }
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
                workers.shutdownNow();
            }
        }, "rh-server-shutdown"));

        try (ServerSocket server = new ServerSocket(config.port(), 50, bindAddress)) {
            System.out.printf("Servidor Recursos Humanos escuchando en %s:%d%n",
                    bindAddress.getHostAddress(), config.port());
            while (!server.isClosed()) {
                Socket client = server.accept();
                try {
                    workers.execute(new ClientHandler(client, service));
                } catch (java.util.concurrent.RejectedExecutionException ex) {
                    ClientHandler.reject(client);
                }
            }
        } catch (SocketException ex) {
            if (!workers.isShutdown()) {
                throw ex;
            }
        } finally {
            workers.shutdown();
        }
    }

    private static void validateDatabase(ConnectionFactory connections) throws SQLException {
        try (Connection connection = connections.open();
             Statement statement = connection.createStatement();
             ResultSet rs = statement.executeQuery("SELECT current_database()")) {
            if (!rs.next() || !"recursos_humanos".equals(rs.getString(1))) {
                throw new SQLException("La conexión no corresponde a la base recursos_humanos.");
            }
        }
        try (Connection connection = connections.open();
             PreparedStatement statement = connection.prepareStatement("""
                     SELECT count(*)
                     FROM information_schema.tables
                     WHERE table_schema = 'datos'
                       AND table_name IN ('paises','ciudades','localizaciones','departamentos',
                                          'cargos','empleados','historico')
                       AND table_type = 'BASE TABLE'
                     """);
             ResultSet rs = statement.executeQuery()) {
            if (!rs.next() || rs.getInt(1) != 7) {
                throw new SQLException("El esquema datos no contiene las siete tablas esperadas; no se modificó la BD.");
            }
        }
        Set<String> actualColumns = new HashSet<>();
        try (Connection connection = connections.open();
             PreparedStatement statement = connection.prepareStatement("""
                     SELECT table_name, column_name
                     FROM information_schema.columns
                     WHERE table_schema = 'datos'
                       AND table_name IN ('paises','ciudades','localizaciones','departamentos',
                                          'cargos','empleados','historico')
                     """);
             ResultSet rs = statement.executeQuery()) {
            while (rs.next()) {
                actualColumns.add(rs.getString("table_name") + "." + rs.getString("column_name"));
            }
        }
        if (!actualColumns.containsAll(REQUIRED_COLUMNS)) {
            throw new SQLException("Faltan columnas requeridas en el esquema datos; no se modificó la BD.");
        }
        System.out.println("Conexión de solo lectura y estructura requerida verificadas.");
    }
}
