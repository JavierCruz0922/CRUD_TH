package edu.recursoshumanos.server;

import java.io.IOException;
import java.sql.Connection;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.sql.Statement;
import java.util.HashSet;
import java.util.Set;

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
        ServerConfig config;
        try {
            config = ServerConfig.load();
        } catch (IOException | IllegalArgumentException ex) {
            System.err.println("No se pudo iniciar el servidor: " + ex.getMessage());
            System.exit(1);
            return;
        }
        ServerRuntime runtime = ServerRuntime.production(new ServerRuntime.Listener() {
            @Override
            public void onSnapshot(ServerRuntime.Snapshot snapshot) {
            }

            @Override
            public void onEvent(String message) {
                System.out.println(message);
            }
        });
        Thread shutdownHook = new Thread(() -> {
            runtime.stop();
            try {
                runtime.await();
            } catch (InterruptedException ex) {
                Thread.currentThread().interrupt();
            }
        }, "rh-server-shutdown");
        Runtime.getRuntime().addShutdownHook(shutdownHook);
        runtime.start(config);
        try {
            runtime.await();
        } catch (InterruptedException ex) {
            runtime.stop();
            Thread.currentThread().interrupt();
            System.err.println("Espera del servidor interrumpida; se solicitó un apagado ordenado.");
        }
        if (runtime.state() == ServerRuntime.State.ERROR) {
            System.exit(1);
        }
    }

    static void validateDatabase(ConnectionFactory connections) throws SQLException {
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
    }
}
