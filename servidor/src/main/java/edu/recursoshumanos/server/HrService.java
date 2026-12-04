package edu.recursoshumanos.server;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;
import edu.recursoshumanos.protocol.ProtocolCodec;
import edu.recursoshumanos.protocol.Request;
import edu.recursoshumanos.protocol.Response;
import java.math.BigDecimal;
import java.math.RoundingMode;
import java.sql.Connection;
import java.sql.Date;
import java.sql.PreparedStatement;
import java.sql.ResultSet;
import java.sql.SQLException;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.LinkedHashMap;
import java.util.Map;
import java.util.Set;

final class HrService {
    private static final JsonNodeFactory JSON = JsonNodeFactory.instance;
    private static final String EMPLOYEE_SELECT = """
            SELECT e.empl_id, e.empl_primer_nombre, e.empl_segundo_nombre, e.empl_email,
                   e.empl_fecha_nac, e.empl_sueldo, e.empl_comision, e.empl_activo,
                   e.empl_gerente_id, ca.cargo_id, ca.cargo_nombre, d.dpto_id, d.dpto_nombre,
                   l.localiz_id, l.localiz_direccion, ci.ciud_id, ci.ciud_nombre,
                   p.pais_id, p.pais_nombre
            FROM datos.empleados e
            JOIN datos.cargos ca ON ca.cargo_id = e.empl_cargo_id
            JOIN datos.departamentos d ON d.dpto_id = e.empl_dpto_id
            JOIN datos.localizaciones l ON l.localiz_id = d.dpto_localiz_id
            JOIN datos.ciudades ci ON ci.ciud_id = l.localiz_ciudad_id
            JOIN datos.paises p ON p.pais_id = ci.ciud_pais_id
            WHERE e.empl_id = ?
            """;
    private static final Map<String, String> EMPLOYEE_UPDATE_COLUMNS = Map.of(
            "primerNombre", "empl_primer_nombre",
            "segundoNombre", "empl_segundo_nombre",
            "email", "empl_email",
            "fechaNacimiento", "empl_fecha_nac",
            "sueldo", "empl_sueldo",
            "comision", "empl_comision",
            "cargoId", "empl_cargo_id",
            "gerenteId", "empl_gerente_id",
            "departamentoId", "empl_dpto_id");

    private final ConnectionProvider connections;
    private final CatalogReadService catalogReads;
    private final CatalogWriteService catalogWrites;
    private final ConfiguredQueryService configuredQueries;

    HrService(ConnectionProvider connections) {
        this(connections, null);
    }

    HrService(ConnectionProvider connections, ConfiguredQueryService configuredQueries) {
        this.connections = connections;
        this.catalogReads = new CatalogReadService(connections);
        this.catalogWrites = new CatalogWriteService(connections);
        this.configuredQueries = configuredQueries;
    }

    Response handle(Request request) {
        String id = request == null ? null : request.requestId();
        try {
            validateRequest(request);
            JsonNode payload = request.payload();
            return switch (request.operation()) {
                case "PING" -> ok(id, "Servidor disponible", JSON.objectNode().put("status", "UP"));
                case "INSERT_PAIS" -> insertPais(id, payload);
                case "INSERT_CIUDAD" -> insertCiudad(id, payload);
                case "INSERT_LOCALIZACION" -> insertLocalizacion(id, payload);
                case "INSERT_DEPARTAMENTO" -> insertDepartamento(id, payload);
                case "INSERT_CARGO" -> insertCargo(id, payload);
                case "INSERT_EMPLEADO" -> insertEmpleado(id, payload);
                case "SELECT_EMPLEADO" -> selectEmpleado(id, payload);
                case "UPDATE_EMPLEADO" -> updateEmpleado(id, payload);
                case "UPDATE_EMPLEADO_COMPLETO" -> updateEmpleadoCompleto(id, payload);
                case "CAMBIAR_UBICACION_EMPLEADO" -> changeDepartment(id, payload);
                case "DELETE_EMPLEADO" -> retireEmployee(id, payload);
                case "SELECT_HISTORICO_EMPLEADO" -> selectHistory(id, payload);
                case "LIST_CATALOGOS" -> listCatalogs(id);
                case "LIST_EMPLEADOS", "LIST_PAISES", "LIST_CIUDADES", "LIST_LOCALIZACIONES",
                        "LIST_DEPARTAMENTOS", "LIST_CARGOS", "LIST_HISTORICO" ->
                    catalogReads.list(id, request.operation(), payload);
                case "SELECT_PAIS", "SELECT_CIUDAD", "SELECT_LOCALIZACION",
                        "SELECT_DEPARTAMENTO", "SELECT_CARGO", "SELECT_HISTORICO" ->
                    catalogReads.select(id, request.operation(), payload);
                case "UPDATE_PAIS", "UPDATE_CIUDAD", "UPDATE_LOCALIZACION",
                        "UPDATE_DEPARTAMENTO", "UPDATE_CARGO" ->
                    catalogWrites.update(id, request.operation(), payload);
                case "LIST_QUERIES" -> requireConfiguredQueries().list(id);
                case "EXECUTE_QUERY" -> requireConfiguredQueries().execute(id, payload);
                case "EXIT" -> ok(id, "Sesión cerrada", JSON.objectNode());
                default -> throw new DomainException("UNSUPPORTED_OPERATION", "Operación no admitida.");
            };
        } catch (DomainException ex) {
            return Response.error(id, ex.code(), ex.getMessage());
        } catch (SQLException ex) {
            return databaseError(id, ex);
        } catch (RuntimeException ex) {
            return Response.error(id, "INTERNAL_ERROR", "No fue posible completar la solicitud.");
        }
    }

    private ConfiguredQueryService requireConfiguredQueries() {
        if (configuredQueries == null) {
            throw new DomainException("CONFIGURATION_UNAVAILABLE",
                    "Las consultas configurables no están disponibles en este servidor.");
        }
        return configuredQueries;
    }

    private Response insertPais(String requestId, JsonNode p) throws SQLException {
        int id = positiveId(p, "paisId");
        String name = text(p, "nombre", 100);
        executeInsert("INSERT INTO datos.paises (pais_id, pais_nombre) VALUES (?, ?)",
                statement -> {
                    statement.setInt(1, id);
                    statement.setString(2, name);
                });
        return inserted(requestId, "País creado", "paisId", id);
    }

    private Response insertCiudad(String requestId, JsonNode p) throws SQLException {
        int id = positiveId(p, "ciudadId");
        int countryId = positiveId(p, "paisId");
        String name = text(p, "nombre", 100);
        executeInsert("INSERT INTO datos.ciudades (ciud_id, ciud_pais_id, ciud_nombre) VALUES (?, ?, ?)",
                statement -> {
                    statement.setInt(1, id);
                    statement.setInt(2, countryId);
                    statement.setString(3, name);
                });
        return inserted(requestId, "Ciudad creada", "ciudadId", id);
    }

    private Response insertLocalizacion(String requestId, JsonNode p) throws SQLException {
        int id = positiveId(p, "localizacionId");
        int cityId = positiveId(p, "ciudadId");
        String address = text(p, "direccion", 200);
        executeInsert("INSERT INTO datos.localizaciones (localiz_id, localiz_ciudad_id, localiz_direccion) VALUES (?, ?, ?)",
                statement -> {
                    statement.setInt(1, id);
                    statement.setInt(2, cityId);
                    statement.setString(3, address);
                });
        return inserted(requestId, "Localización creada", "localizacionId", id);
    }

    private Response insertDepartamento(String requestId, JsonNode p) throws SQLException {
        int id = positiveId(p, "departamentoId");
        String name = text(p, "nombre", 100);
        int locationId = positiveId(p, "localizacionId");
        executeInsert("INSERT INTO datos.departamentos (dpto_id, dpto_nombre, dpto_localiz_id) VALUES (?, ?, ?)",
                statement -> {
                    statement.setInt(1, id);
                    statement.setString(2, name);
                    statement.setInt(3, locationId);
                });
        return inserted(requestId, "Departamento creado", "departamentoId", id);
    }

    private Response insertCargo(String requestId, JsonNode p) throws SQLException {
        int id = positiveId(p, "cargoId");
        String name = text(p, "nombre", 100);
        BigDecimal minimum = money(p, "sueldoMinimo");
        BigDecimal maximum = money(p, "sueldoMaximo");
        if (minimum.signum() < 0 || maximum.compareTo(minimum) < 0) {
            throw validation("El rango salarial del cargo no es válido.");
        }
        executeInsert("INSERT INTO datos.cargos (cargo_id, cargo_nombre, cargo_sueldo_minimo, cargo_sueldo_maximo) VALUES (?, ?, ?, ?)",
                statement -> {
                    statement.setInt(1, id);
                    statement.setString(2, name);
                    statement.setBigDecimal(3, minimum);
                    statement.setBigDecimal(4, maximum);
                });
        return inserted(requestId, "Cargo creado", "cargoId", id);
    }

    private Response insertEmpleado(String requestId, JsonNode p) throws SQLException {
        int id = positiveId(p, "empleadoId");
        String firstName = text(p, "primerNombre", 100);
        String secondName = optionalText(p, "segundoNombre", 100);
        String email = text(p, "email", 150);
        if (!email.matches("^[^\\s@]+@[^\\s@]+\\.[^\\s@]+$")) {
            throw validation("El correo electrónico no tiene un formato válido.");
        }
        LocalDate birthDate = date(p, "fechaNacimiento");
        if (birthDate.isAfter(LocalDate.now())) {
            throw validation("La fecha de nacimiento no puede ser futura.");
        }
        BigDecimal salary = money(p, "sueldo");
        BigDecimal commission = p.has("comision") && !p.get("comision").isNull()
                ? money(p, "comision") : BigDecimal.ZERO.setScale(2);
        if (salary.signum() < 0 || commission.signum() < 0) {
            throw validation("Sueldo y comisión deben ser no negativos.");
        }
        int jobId = positiveId(p, "cargoId");
        Integer managerId = optionalPositiveId(p, "gerenteId");
        int departmentId = positiveId(p, "departamentoId");
        if (managerId != null && managerId == id) {
            throw validation("El empleado no puede ser su propio gerente.");
        }
        executeInsert("""
                INSERT INTO datos.empleados
                    (empl_id, empl_primer_nombre, empl_segundo_nombre, empl_email, empl_fecha_nac,
                     empl_sueldo, empl_comision, empl_cargo_id, empl_gerente_id, empl_dpto_id, empl_activo)
                VALUES (?, ?, ?, ?, ?, ?, ?, ?, ?, ?, 'S')
                """, statement -> {
            statement.setInt(1, id);
            statement.setString(2, firstName);
            setNullableString(statement, 3, secondName);
            statement.setString(4, email);
            statement.setDate(5, Date.valueOf(birthDate));
            statement.setBigDecimal(6, salary);
            statement.setBigDecimal(7, commission);
            statement.setInt(8, jobId);
            setNullableInteger(statement, 9, managerId);
            statement.setInt(10, departmentId);
        });
        ObjectNode result = JSON.objectNode().put("empleadoId", id).put("activo", "S");
        return ok(requestId, "Empleado registrado y activo", result);
    }

    private Response selectEmpleado(String requestId, JsonNode p) throws SQLException {
        int id = positiveId(p, "empleadoId");
        try (Connection connection = connections.open();
             PreparedStatement statement = connection.prepareStatement(EMPLOYEE_SELECT)) {
            statement.setInt(1, id);
            try (ResultSet rs = statement.executeQuery()) {
                if (!rs.next()) {
                    throw new DomainException("NOT_FOUND", "Empleado no encontrado.");
                }
                return ok(requestId, "Empleado consultado", employeeJson(rs));
            }
        }
    }

    private Response updateEmpleado(String requestId, JsonNode p) throws SQLException {
        int id = positiveId(p, "empleadoId");
        String field = requiredText(p, "campo");
        JsonNode value = p.get("valor");
        if (value == null) {
            throw validation("Falta el valor del campo.");
        }
        String column = EMPLOYEE_UPDATE_COLUMNS.get(field);
        if (column == null) {
            throw validation("El campo solicitado no es editable.");
        }
        Object normalized = normalizeUpdateValue(field, value, id);
        String sql = "UPDATE datos.empleados SET " + column + " = ? WHERE empl_id = ? AND empl_activo = 'S'";
        try (Connection connection = connections.open();
             PreparedStatement statement = connection.prepareStatement(sql)) {
            bindUpdate(statement, field, normalized, 1);
            statement.setInt(2, id);
            int updated = statement.executeUpdate();
            if (updated != 1) {
                ensureActive(connection, id);
                throw new DomainException("NOT_FOUND", "Empleado no encontrado.");
            }
            return ok(requestId, "Empleado actualizado",
                    JSON.objectNode().put("empleadoId", id).put("campo", field));
        }
    }

    private Response updateEmpleadoCompleto(String requestId, JsonNode payload) throws SQLException {
        int id = positiveId(payload, "empleadoId");
        JsonNode changes = payload.get("cambios");
        if (changes == null || !changes.isObject() || changes.isEmpty()) {
            throw validation("cambios debe contener al menos un campo editable.");
        }

        Map<String, Object> normalized = new LinkedHashMap<>();
        var fields = changes.fieldNames();
        while (fields.hasNext()) {
            String field = fields.next();
            if (!EMPLOYEE_UPDATE_COLUMNS.containsKey(field)) {
                throw validation("El campo solicitado no es editable.");
            }
            normalized.put(field, normalizeUpdateValue(field, changes.get(field), id));
        }
        String assignments = normalized.keySet().stream()
                .map(field -> EMPLOYEE_UPDATE_COLUMNS.get(field) + " = ?")
                .collect(java.util.stream.Collectors.joining(", "));
        String sql = "UPDATE datos.empleados SET " + assignments
                + " WHERE empl_id = ? AND empl_activo = 'S'";

        try (Connection connection = connections.open()) {
            connection.setAutoCommit(false);
            try {
                JsonNode before = employeeInTransaction(connection, id, true);
                if (!"S".equals(before.path("activo").asText())) {
                    throw new DomainException("ALREADY_RETIRED", "No se puede modificar un empleado retirado.");
                }
                try (PreparedStatement statement = connection.prepareStatement(sql)) {
                    int parameter = 1;
                    for (Map.Entry<String, Object> change : normalized.entrySet()) {
                        bindUpdate(statement, change.getKey(), change.getValue(), parameter++);
                    }
                    statement.setInt(parameter, id);
                    if (statement.executeUpdate() != 1) {
                        ensureActive(connection, id);
                        throw new DomainException("NOT_FOUND", "Empleado no encontrado.");
                    }
                }
                JsonNode updated = employeeInTransaction(connection, id, false);
                commit(connection);
                return ok(requestId, "Empleado actualizado", updated);
            } catch (SQLException | RuntimeException ex) {
                rollback(connection, ex);
                throw ex;
            }
        }
    }

    private Response changeDepartment(String requestId, JsonNode p) throws SQLException {
        int employeeId = positiveId(p, "empleadoId");
        int departmentId = positiveId(p, "departamentoId");
        try (Connection connection = connections.open()) {
            connection.setAutoCommit(false);
            try {
                JsonNode before = employeeInTransaction(connection, employeeId, true);
                if (!"S".equals(before.path("activo").asText())) {
                    throw new DomainException("ALREADY_RETIRED", "No se puede cambiar un empleado retirado.");
                }
                try (PreparedStatement statement = connection.prepareStatement(
                        "UPDATE datos.empleados SET empl_dpto_id = ? WHERE empl_id = ? AND empl_activo = 'S'")) {
                    statement.setInt(1, departmentId);
                    statement.setInt(2, employeeId);
                    if (statement.executeUpdate() != 1) {
                        throw new DomainException("NOT_FOUND", "Empleado no encontrado.");
                    }
                }
                JsonNode after = employeeInTransaction(connection, employeeId, false);
                commit(connection);
                ObjectNode result = JSON.objectNode();
                result.set("antes", before);
                result.set("despues", after);
                return ok(requestId, "Asignación de departamento actualizada", result);
            } catch (SQLException | RuntimeException ex) {
                rollback(connection, ex);
                throw ex;
            }
        }
    }

    private Response retireEmployee(String requestId, JsonNode p) throws SQLException {
        int employeeId = positiveId(p, "empleadoId");
        int historyId = positiveId(p, "historicoId");
        try (Connection connection = connections.open()) {
            connection.setAutoCommit(false);
            try {
                int jobId;
                int departmentId;
                try (PreparedStatement statement = connection.prepareStatement("""
                        SELECT empl_activo, empl_cargo_id, empl_dpto_id
                        FROM datos.empleados WHERE empl_id = ? FOR UPDATE
                        """)) {
                    statement.setInt(1, employeeId);
                    try (ResultSet rs = statement.executeQuery()) {
                        if (!rs.next()) {
                            throw new DomainException("NOT_FOUND", "Empleado no encontrado.");
                        }
                        if (!"S".equals(rs.getString("empl_activo"))) {
                            throw new DomainException("ALREADY_RETIRED", "El empleado ya está retirado.");
                        }
                        jobId = rs.getInt("empl_cargo_id");
                        departmentId = rs.getInt("empl_dpto_id");
                    }
                }
                LocalDate retiredOn;
                try (PreparedStatement statement = connection.prepareStatement("""
                        INSERT INTO datos.historico
                            (emphist_id, emphist_empl_id, emphist_fecha_retiro, emphist_cargo_id, emphist_dpto_id)
                        VALUES (?, ?, CURRENT_DATE, ?, ?)
                        RETURNING emphist_fecha_retiro
                        """)) {
                    statement.setInt(1, historyId);
                    statement.setInt(2, employeeId);
                    statement.setInt(3, jobId);
                    statement.setInt(4, departmentId);
                    try (ResultSet rs = statement.executeQuery()) {
                        if (!rs.next()) {
                            throw new SQLException("No se obtuvo el registro histórico.");
                        }
                        retiredOn = rs.getDate(1).toLocalDate();
                    }
                }
                try (PreparedStatement statement = connection.prepareStatement(
                        "UPDATE datos.empleados SET empl_activo = 'N' WHERE empl_id = ? AND empl_activo = 'S'")) {
                    statement.setInt(1, employeeId);
                    if (statement.executeUpdate() != 1) {
                        throw new DomainException("ALREADY_RETIRED", "El empleado ya no está activo.");
                    }
                }
                commit(connection);
                ObjectNode result = JSON.objectNode()
                        .put("empleadoId", employeeId)
                        .put("historicoId", historyId)
                        .put("fechaRetiro", retiredOn.toString())
                        .put("cargoId", jobId)
                        .put("departamentoId", departmentId)
                        .put("activo", "N");
                return ok(requestId, "Retiro confirmado y registrado en histórico", result);
            } catch (SQLException | RuntimeException ex) {
                rollback(connection, ex);
                throw ex;
            }
        }
    }

    private Response selectHistory(String requestId, JsonNode p) throws SQLException {
        int employeeId = positiveId(p, "empleadoId");
        ArrayNode history = JSON.arrayNode();
        try (Connection connection = connections.open()) {
            try (PreparedStatement employee = connection.prepareStatement(
                    "SELECT 1 FROM datos.empleados WHERE empl_id = ?")) {
                employee.setInt(1, employeeId);
                try (ResultSet rs = employee.executeQuery()) {
                    if (!rs.next()) {
                        throw new DomainException("NOT_FOUND", "Empleado no encontrado.");
                    }
                }
            }
            try (PreparedStatement statement = connection.prepareStatement("""
                     SELECT h.emphist_id, h.emphist_fecha_retiro, h.emphist_cargo_id,
                            c.cargo_nombre, h.emphist_dpto_id, d.dpto_nombre
                     FROM datos.historico h
                     JOIN datos.cargos c ON c.cargo_id = h.emphist_cargo_id
                     JOIN datos.departamentos d ON d.dpto_id = h.emphist_dpto_id
                     WHERE h.emphist_empl_id = ?
                     ORDER BY h.emphist_fecha_retiro, h.emphist_id
                     """)) {
                statement.setInt(1, employeeId);
                try (ResultSet rs = statement.executeQuery()) {
                    while (rs.next()) {
                        ObjectNode item = JSON.objectNode()
                                .put("historicoId", rs.getInt("emphist_id"))
                                .put("fechaRetiro", rs.getDate("emphist_fecha_retiro").toLocalDate().toString())
                                .put("cargoId", rs.getInt("emphist_cargo_id"))
                                .put("cargo", rs.getString("cargo_nombre"))
                                .put("departamentoId", rs.getInt("emphist_dpto_id"))
                                .put("departamento", rs.getString("dpto_nombre"));
                        history.add(item);
                    }
                }
            }
        }
        ObjectNode result = JSON.objectNode().put("empleadoId", employeeId);
        result.set("historicos", history);
        return ok(requestId, "Histórico consultado", result);
    }

    private Response listCatalogs(String requestId) throws SQLException {
        ObjectNode result = JSON.objectNode();
        result.set("paises", queryRows("SELECT pais_id AS id, pais_nombre AS nombre FROM datos.paises ORDER BY pais_id LIMIT 20"));
        result.set("ciudades", queryRows("""
                SELECT c.ciud_id AS id, c.ciud_nombre AS nombre, c.ciud_pais_id AS referenciaId,
                       p.pais_nombre AS referencia
                FROM datos.ciudades c JOIN datos.paises p ON p.pais_id = c.ciud_pais_id
                ORDER BY c.ciud_id LIMIT 20
                """));
        result.set("localizaciones", queryRows("""
                SELECT l.localiz_id AS id, l.localiz_direccion AS nombre, l.localiz_ciudad_id AS referenciaId,
                       c.ciud_nombre AS referencia
                FROM datos.localizaciones l JOIN datos.ciudades c ON c.ciud_id = l.localiz_ciudad_id
                ORDER BY l.localiz_id LIMIT 20
                """));
        result.set("departamentos", queryRows("""
                SELECT d.dpto_id AS id, d.dpto_nombre AS nombre, d.dpto_localiz_id AS referenciaId,
                       l.localiz_direccion AS referencia
                FROM datos.departamentos d JOIN datos.localizaciones l ON l.localiz_id = d.dpto_localiz_id
                ORDER BY d.dpto_id LIMIT 20
                """));
        result.set("cargos", queryRows("""
                SELECT cargo_id AS id, cargo_nombre AS nombre,
                       cargo_sueldo_minimo AS sueldoMinimo, cargo_sueldo_maximo AS sueldoMaximo
                FROM datos.cargos ORDER BY cargo_id LIMIT 20
                """));
        return ok(requestId, "Catálogos (máximo 20 filas por tipo)", result);
    }

    private ArrayNode queryRows(String sql) throws SQLException {
        ArrayNode rows = JSON.arrayNode();
        try (Connection connection = connections.open();
             PreparedStatement statement = connection.prepareStatement(sql);
             ResultSet rs = statement.executeQuery()) {
            int columns = rs.getMetaData().getColumnCount();
            while (rs.next()) {
                ObjectNode row = JSON.objectNode();
                for (int i = 1; i <= columns; i++) {
                    Object value = rs.getObject(i);
                    String name = rs.getMetaData().getColumnLabel(i);
                    if (value instanceof BigDecimal decimal) {
                        row.put(name, decimal.toPlainString());
                    } else if (value instanceof Number number) {
                        row.put(name, number.longValue());
                    } else {
                        row.put(name, value == null ? null : value.toString());
                    }
                }
                rows.add(row);
            }
        }
        return rows;
    }

    private JsonNode employeeInTransaction(Connection connection, int id, boolean lock) throws SQLException {
        String sql = EMPLOYEE_SELECT + (lock ? " FOR UPDATE OF e" : "");
        try (PreparedStatement statement = connection.prepareStatement(sql)) {
            statement.setInt(1, id);
            try (ResultSet rs = statement.executeQuery()) {
                if (!rs.next()) {
                    throw new DomainException("NOT_FOUND", "Empleado no encontrado.");
                }
                return employeeJson(rs);
            }
        }
    }

    private ObjectNode employeeJson(ResultSet rs) throws SQLException {
        ObjectNode employee = JSON.objectNode()
                .put("empleadoId", rs.getInt("empl_id"))
                .put("primerNombre", rs.getString("empl_primer_nombre"))
                .put("email", rs.getString("empl_email"))
                .put("fechaNacimiento", rs.getDate("empl_fecha_nac").toLocalDate().toString())
                .put("sueldo", rs.getBigDecimal("empl_sueldo").toPlainString())
                .put("activo", rs.getString("empl_activo"))
                .put("estado", "S".equals(rs.getString("empl_activo")) ? "Activo" : "Retirado")
                .put("cargoId", rs.getInt("cargo_id"))
                .put("cargo", rs.getString("cargo_nombre"))
                .put("departamentoId", rs.getInt("dpto_id"))
                .put("departamento", rs.getString("dpto_nombre"))
                .put("localizacionId", rs.getInt("localiz_id"))
                .put("direccion", rs.getString("localiz_direccion"))
                .put("ciudadId", rs.getInt("ciud_id"))
                .put("ciudad", rs.getString("ciud_nombre"))
                .put("paisId", rs.getInt("pais_id"))
                .put("pais", rs.getString("pais_nombre"));
        String secondName = rs.getString("empl_segundo_nombre");
        employee.put("segundoNombre", secondName);
        BigDecimal commission = rs.getBigDecimal("empl_comision");
        if (commission == null) {
            employee.putNull("comision");
        } else {
            employee.put("comision", commission.toPlainString());
        }
        int managerId = rs.getInt("empl_gerente_id");
        if (rs.wasNull()) {
            employee.putNull("gerenteId");
        } else {
            employee.put("gerenteId", managerId);
        }
        return employee;
    }

    private Object normalizeUpdateValue(String field, JsonNode value, int employeeId) {
        boolean nullable = field.equals("segundoNombre") || field.equals("comision") || field.equals("gerenteId");
        if (value.isNull()) {
            if (!nullable) {
                throw validation("El campo no admite valor nulo.");
            }
            return null;
        }
        return switch (field) {
            case "primerNombre" -> nonBlank(value, "primerNombre", 100);
            case "segundoNombre" -> boundedText(value, "segundoNombre", 100);
            case "email" -> {
                String email = boundedText(value, "email", 150);
                if (!email.matches("^[^\\s@]+@[^\\s@]+\\.[^\\s@]+$")) {
                    throw validation("El correo electrónico no tiene un formato válido.");
                }
                yield email;
            }
            case "fechaNacimiento" -> {
                LocalDate date = parseDate(value, "fechaNacimiento");
                if (date.isAfter(LocalDate.now())) {
                    throw validation("La fecha de nacimiento no puede ser futura.");
                }
                yield date;
            }
            case "sueldo", "comision" -> {
                BigDecimal amount = parseMoney(value, field);
                if (amount.signum() < 0) {
                    throw validation("El importe debe ser no negativo.");
                }
                yield amount;
            }
            case "cargoId", "departamentoId" -> positiveInteger(value, field);
            case "gerenteId" -> {
                int manager = positiveInteger(value, field);
                if (manager == employeeId) {
                    throw validation("El empleado no puede ser su propio gerente.");
                }
                yield manager;
            }
            default -> throw validation("El campo solicitado no es editable.");
        };
    }

    private void bindUpdate(PreparedStatement statement, String field, Object value, int parameter)
            throws SQLException {
        if (value == null) {
            statement.setNull(parameter, switch (field) {
                case "segundoNombre" -> java.sql.Types.VARCHAR;
                case "comision", "sueldo" -> java.sql.Types.NUMERIC;
                default -> java.sql.Types.INTEGER;
            });
        } else if (value instanceof String text) {
            statement.setString(parameter, text);
        } else if (value instanceof LocalDate date) {
            statement.setDate(parameter, Date.valueOf(date));
        } else if (value instanceof BigDecimal amount) {
            statement.setBigDecimal(parameter, amount);
        } else if (value instanceof Integer number) {
            statement.setInt(parameter, number);
        } else {
            throw new IllegalStateException("Tipo de actualización no permitido.");
        }
    }

    private void ensureActive(Connection connection, int employeeId) throws SQLException {
        try (PreparedStatement statement = connection.prepareStatement(
                "SELECT empl_activo FROM datos.empleados WHERE empl_id = ?")) {
            statement.setInt(1, employeeId);
            try (ResultSet rs = statement.executeQuery()) {
                if (rs.next() && "N".equals(rs.getString(1))) {
                    throw new DomainException("ALREADY_RETIRED", "No se puede modificar un empleado retirado.");
                }
            }
        }
    }

    private void executeInsert(String sql, StatementBinder binder) throws SQLException {
        try (Connection connection = connections.open();
             PreparedStatement statement = connection.prepareStatement(sql)) {
            binder.bind(statement);
            if (statement.executeUpdate() != 1) {
                throw new SQLException("La inserción no afectó una fila.");
            }
        }
    }

    private static void rollback(Connection connection, Exception original) {
        try {
            connection.rollback();
        } catch (SQLException rollbackError) {
            original.addSuppressed(rollbackError);
        }
    }

    private static void commit(Connection connection) throws SQLException {
        try {
            connection.commit();
        } catch (SQLException ex) {
            throw new DomainException("TRANSACTION_FAILED",
                    "La confirmación no pudo verificarse; consulte el estado por ID antes de reintentar.");
        }
    }

    private static Response databaseError(String requestId, SQLException ex) {
        String state = ex.getSQLState();
        if (state == null) {
            return Response.error(requestId, "DATABASE_UNAVAILABLE", "No fue posible acceder a PostgreSQL.");
        }
        return switch (state) {
            case "23505" -> Response.error(requestId, "DUPLICATE_KEY", "El identificador o valor único ya existe.");
            case "23503" -> Response.error(requestId, "FOREIGN_KEY_ERROR", "La referencia indicada no existe o está en uso.");
            case "23514", "23502" -> Response.error(requestId, "CHECK_VIOLATION", "Los datos no cumplen las restricciones.");
            case "40001", "40P01" -> Response.error(requestId, "TRANSACTION_FAILED", "Conflicto concurrente; consulte el estado antes de reintentar.");
            default -> state.startsWith("08")
                    ? Response.error(requestId, "DATABASE_UNAVAILABLE", "No fue posible acceder a PostgreSQL.")
                    : Response.error(requestId, "TRANSACTION_FAILED", "La operación no se completó.");
        };
    }

    private static void validateRequest(Request request) {
        if (request == null || request.version() != Request.CURRENT_VERSION
                || request.requestId() == null || request.requestId().isBlank()
                || request.requestId().length() > 80
                || request.operation() == null || request.operation().isBlank()) {
            throw new DomainException("BAD_REQUEST", "Solicitud incompleta o versión no compatible.");
        }
        if (!request.operation().equals("PING") && !request.operation().equals("EXIT")
                && (request.payload() == null || !request.payload().isObject())) {
            throw validation("El contenido de la solicitud debe ser un objeto JSON.");
        }
        Set<String> allowed = allowedFields(request.operation());
        if (allowed == null) {
            return;
        }
        JsonNode payload = request.payload();
        if (payload != null && payload.isObject()) {
            payload.fieldNames().forEachRemaining(field -> {
                if (!allowed.contains(field)) {
                    throw new DomainException("BAD_REQUEST", "La solicitud contiene campos no admitidos.");
                }
            });
        }
    }

    private static Set<String> allowedFields(String operation) {
        return switch (operation) {
            case "PING", "EXIT", "LIST_CATALOGOS", "LIST_QUERIES" -> Set.of();
            case "EXECUTE_QUERY" -> Set.of("queryId", "parameters", "page", "pageSize");
            case "INSERT_PAIS" -> Set.of("paisId", "nombre");
            case "INSERT_CIUDAD" -> Set.of("ciudadId", "paisId", "nombre");
            case "INSERT_LOCALIZACION" -> Set.of("localizacionId", "ciudadId", "direccion");
            case "INSERT_DEPARTAMENTO" -> Set.of("departamentoId", "nombre", "localizacionId");
            case "INSERT_CARGO" -> Set.of("cargoId", "nombre", "sueldoMinimo", "sueldoMaximo");
            case "INSERT_EMPLEADO" -> Set.of("empleadoId", "primerNombre", "segundoNombre", "email",
                    "fechaNacimiento", "sueldo", "comision", "cargoId", "gerenteId", "departamentoId");
            case "SELECT_EMPLEADO", "SELECT_HISTORICO_EMPLEADO" -> Set.of("empleadoId");
            case "UPDATE_EMPLEADO" -> Set.of("empleadoId", "campo", "valor");
            case "UPDATE_EMPLEADO_COMPLETO" -> Set.of("empleadoId", "cambios");
            case "CAMBIAR_UBICACION_EMPLEADO" -> Set.of("empleadoId", "departamentoId");
            case "DELETE_EMPLEADO" -> Set.of("empleadoId", "historicoId");
            case "UPDATE_PAIS" -> Set.of("paisId", "cambios");
            case "UPDATE_CIUDAD" -> Set.of("ciudadId", "cambios");
            case "UPDATE_LOCALIZACION" -> Set.of("localizacionId", "cambios");
            case "UPDATE_DEPARTAMENTO" -> Set.of("departamentoId", "cambios");
            case "UPDATE_CARGO" -> Set.of("cargoId", "cambios");
            case "LIST_EMPLEADOS" -> Set.of(
                    "page", "pageSize", "empleadoId", "search", "cargoId",
                    "departamentoId", "ciudadId", "activo");
            case "LIST_PAISES" -> Set.of("page", "pageSize", "paisId", "search");
            case "LIST_CIUDADES" -> Set.of("page", "pageSize", "ciudadId", "paisId", "search");
            case "LIST_LOCALIZACIONES" -> Set.of(
                    "page", "pageSize", "localizacionId", "ciudadId", "paisId", "search");
            case "LIST_DEPARTAMENTOS" -> Set.of(
                    "page", "pageSize", "departamentoId", "localizacionId", "ciudadId", "search");
            case "LIST_CARGOS" -> Set.of("page", "pageSize", "cargoId", "search");
            case "LIST_HISTORICO" -> Set.of(
                    "page", "pageSize", "historicoId", "empleadoId", "cargoId",
                    "departamentoId", "desde", "hasta", "search");
            case "SELECT_PAIS" -> Set.of("paisId");
            case "SELECT_CIUDAD" -> Set.of("ciudadId");
            case "SELECT_LOCALIZACION" -> Set.of("localizacionId");
            case "SELECT_DEPARTAMENTO" -> Set.of("departamentoId");
            case "SELECT_CARGO" -> Set.of("cargoId");
            case "SELECT_HISTORICO" -> Set.of("historicoId");
            default -> null;
        };
    }

    private static int positiveId(JsonNode node, String key) {
        return positiveInteger(required(node, key), key);
    }

    private static Integer optionalPositiveId(JsonNode node, String key) {
        JsonNode value = node.get(key);
        return value == null || value.isNull() ? null : positiveInteger(value, key);
    }

    private static int positiveInteger(JsonNode value, String name) {
        if (!value.isIntegralNumber() || !value.canConvertToInt() || value.intValue() <= 0) {
            throw validation(name + " debe ser un entero positivo.");
        }
        return value.intValue();
    }

    private static String text(JsonNode node, String key, int maxLength) {
        return nonBlank(required(node, key), key, maxLength);
    }

    private static String requiredText(JsonNode node, String key) {
        return nonBlank(required(node, key), key, 100);
    }

    private static String nonBlank(JsonNode value, String name, int maxLength) {
        String text = boundedText(value, name, maxLength);
        if (text.isBlank()) {
            throw validation(name + " es obligatorio.");
        }
        return text;
    }

    private static String optionalText(JsonNode node, String key, int maxLength) {
        JsonNode value = node.get(key);
        return value == null || value.isNull() ? null : boundedText(value, key, maxLength);
    }

    private static String boundedText(JsonNode value, String name, int maxLength) {
        if (!value.isTextual() || value.textValue().length() > maxLength) {
            throw validation(name + " debe ser texto de hasta " + maxLength + " caracteres.");
        }
        return value.textValue();
    }

    private static BigDecimal money(JsonNode node, String key) {
        return parseMoney(required(node, key), key);
    }

    private static BigDecimal parseMoney(JsonNode value, String name) {
        try {
            if (!value.isNumber() && !value.isTextual()) {
                throw new NumberFormatException();
            }
            BigDecimal amount = new BigDecimal(value.asText()).setScale(2, RoundingMode.UNNECESSARY);
            if (amount.precision() > 12) {
                throw validation(name + " excede NUMERIC(12,2).");
            }
            return amount;
        } catch (NumberFormatException | ArithmeticException ex) {
            throw validation(name + " debe ser un decimal con máximo dos cifras decimales.");
        }
    }

    private static LocalDate date(JsonNode node, String key) {
        return parseDate(required(node, key), key);
    }

    private static LocalDate parseDate(JsonNode value, String name) {
        if (!value.isTextual()) {
            throw validation(name + " debe usar formato YYYY-MM-DD.");
        }
        try {
            return LocalDate.parse(value.textValue());
        } catch (DateTimeParseException ex) {
            throw validation(name + " debe usar una fecha válida YYYY-MM-DD.");
        }
    }

    private static JsonNode required(JsonNode node, String key) {
        JsonNode value = node == null ? null : node.get(key);
        if (value == null || value.isNull()) {
            throw validation("Falta el campo obligatorio " + key + ".");
        }
        return value;
    }

    private static void setNullableString(PreparedStatement statement, int index, String value) throws SQLException {
        if (value == null) {
            statement.setNull(index, java.sql.Types.VARCHAR);
        } else {
            statement.setString(index, value);
        }
    }

    private static void setNullableInteger(PreparedStatement statement, int index, Integer value) throws SQLException {
        if (value == null) {
            statement.setNull(index, java.sql.Types.INTEGER);
        } else {
            statement.setInt(index, value);
        }
    }

    private static Response inserted(String requestId, String message, String key, int value) {
        return ok(requestId, message, JSON.objectNode().put(key, value));
    }

    private static Response ok(String requestId, String message, JsonNode data) {
        return Response.success(requestId, message, data);
    }

    private static DomainException validation(String message) {
        return new DomainException("VALIDATION_ERROR", message);
    }

    @FunctionalInterface
    private interface StatementBinder {
        void bind(PreparedStatement statement) throws SQLException;
    }
}
