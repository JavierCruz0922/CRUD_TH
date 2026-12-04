package edu.recursoshumanos.server;

import java.sql.Connection;
import java.sql.DriverManager;
import java.sql.SQLException;

final class ConnectionFactory {
    private final ServerConfig config;

    ConnectionFactory(ServerConfig config) {
        this.config = config;
    }

    Connection open() throws SQLException {
        return DriverManager.getConnection(config.jdbcUrl(), config.dbUser(), config.dbPassword());
    }
}
