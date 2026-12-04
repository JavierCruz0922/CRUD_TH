package edu.recursoshumanos.server;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;

final class ConnectionFactory implements ConnectionProvider {
    private final ServerConfig config;

    ConnectionFactory(ServerConfig config) {
        this.config = config;
    }

    @Override
    public Connection open() throws SQLException {
        return DriverManager.getConnection(config.jdbcUrl(), config.dbUser(), config.dbPassword());
    }
}
