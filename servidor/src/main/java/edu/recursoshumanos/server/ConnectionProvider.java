package edu.recursoshumanos.server;

import java.sql.Connection;
import java.sql.SQLException;

@FunctionalInterface
interface ConnectionProvider {
    Connection open() throws SQLException;
}
