package edu.recursoshumanos.client;

import java.lang.reflect.InvocationHandler;
import java.lang.reflect.InvocationTargetException;
import java.lang.reflect.Method;
import java.lang.reflect.Proxy;
import java.sql.Connection;
import java.sql.Driver;
import java.sql.DriverManager;
import java.sql.DriverPropertyInfo;
import java.sql.PreparedStatement;
import java.sql.SQLException;
import java.sql.SQLFeatureNotSupportedException;
import java.util.Locale;
import java.util.Properties;
import java.util.logging.Logger;

public final class FaultInjectingPostgresDriver implements Driver {
    private static final String FAULT_ENV = "RH_TEST_DB_FAULT";
    private volatile Driver postgresDriver;

    static {
        try {
            DriverManager.registerDriver(new FaultInjectingPostgresDriver());
        } catch (SQLException ex) {
            throw new ExceptionInInitializerError(ex);
        }
    }

    public FaultInjectingPostgresDriver() {
    }

    @Override
    public Connection connect(String url, Properties info) throws SQLException {
        if (!acceptsURL(url)) {
            return null;
        }
        Connection connection = postgresDriver().connect(url, info);
        String faultMode = System.getenv(FAULT_ENV);
        if (connection == null || faultMode == null || faultMode.isBlank()) {
            return connection;
        }
        InvocationHandler handler = (proxy, method, args) -> {
            Object result = invoke(method, connection, args);
            if ("prepareStatement".equals(method.getName())
                    && args != null && args.length > 0 && args[0] instanceof String sql
                    && shouldInject(faultMode, sql)
                    && result instanceof PreparedStatement statement) {
                return wrap(statement, faultMode);
            }
            return result;
        };
        return proxy(Connection.class, handler);
    }

    @Override
    public boolean acceptsURL(String url) {
        return url != null && url.startsWith("jdbc:postgresql:");
    }

    @Override
    public DriverPropertyInfo[] getPropertyInfo(String url, Properties info) throws SQLException {
        return postgresDriver().getPropertyInfo(url, info);
    }

    @Override
    public int getMajorVersion() {
        return postgresDriver().getMajorVersion();
    }

    @Override
    public int getMinorVersion() {
        return postgresDriver().getMinorVersion();
    }

    @Override
    public boolean jdbcCompliant() {
        return postgresDriver().jdbcCompliant();
    }

    @Override
    public Logger getParentLogger() throws SQLFeatureNotSupportedException {
        return postgresDriver().getParentLogger();
    }

    private Driver postgresDriver() {
        Driver current = postgresDriver;
        if (current == null) {
            synchronized (this) {
                current = postgresDriver;
                if (current == null) {
                    current = new org.postgresql.Driver();
                    postgresDriver = current;
                }
            }
        }
        return current;
    }

    private static boolean shouldInject(String mode, String sql) {
        String normalized = sql.strip().replaceAll("\\s+", " ").toUpperCase(Locale.ROOT);
        return switch (mode) {
            case "retire-update" -> normalized.startsWith(
                    "UPDATE DATOS.EMPLEADOS SET EMPL_ACTIVO = 'N' WHERE EMPL_ID = ?");
            case "country-insert-denied" -> normalized.startsWith("INSERT INTO DATOS.PAISES");
            default -> false;
        };
    }

    private static PreparedStatement wrap(PreparedStatement statement, String mode) {
        InvocationHandler handler = (proxy, method, args) -> {
            if ("executeUpdate".equals(method.getName())) {
                String state = "country-insert-denied".equals(mode) ? "42501" : "XX000";
                System.err.println("Synthetic test fault injected: " + mode);
                throw new SQLException("Synthetic test fault: " + mode, state);
            }
            return invoke(method, statement, args);
        };
        return proxy(PreparedStatement.class, handler);
    }

    @SuppressWarnings("unchecked")
    private static <T> T proxy(Class<T> type, InvocationHandler handler) {
        return (T) Proxy.newProxyInstance(type.getClassLoader(), new Class<?>[] {type}, handler);
    }

    private static Object invoke(Method method, Object target, Object[] args) throws Throwable {
        try {
            return method.invoke(target, args);
        } catch (InvocationTargetException ex) {
            throw ex.getCause();
        }
    }
}
