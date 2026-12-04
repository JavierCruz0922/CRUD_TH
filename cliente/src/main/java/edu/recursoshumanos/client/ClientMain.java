package edu.recursoshumanos.client;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;
import edu.recursoshumanos.protocol.ProtocolCodec;
import edu.recursoshumanos.protocol.Response;
import java.io.IOException;
import java.math.BigDecimal;
import java.net.ConnectException;
import java.util.Scanner;

public final class ClientMain {
    private static final JsonNodeFactory JSON = JsonNodeFactory.instance;
    private final Scanner scanner = new Scanner(System.in);
    private SocketClient client;

    private ClientMain() {
    }

    public static void main(String[] args) {
        new ClientMain().start();
    }

    private void start() {
        try {
            ClientConfig config = ClientConfig.load();
            client = new SocketClient(config.host(), config.port());
            show(client.send("PING", null));
            menuLoop();
        } catch (ConnectException ex) {
            System.err.println("No se pudo conectar al servidor. Inícielo y verifique host y puerto.");
        } catch (IOException ex) {
            System.err.println("Falló la comunicación con el servidor: " + ex.getMessage());
        } catch (IllegalArgumentException ex) {
            System.err.println("Configuración del cliente no válida: " + ex.getMessage());
        } finally {
            if (client != null) {
                try {
                    show(client.send("EXIT", JSON.objectNode()));
                } catch (IOException ex) {
                    System.err.println("No se pudo confirmar el cierre de sesión.");
                }
                try {
                    client.close();
                } catch (IOException ex) {
                    System.err.println("No se pudo cerrar completamente la conexión.");
                }
            }
        }
    }

    private void menuLoop() throws IOException {
        boolean running = true;
        while (running) {
            printMenu();
            String option = prompt("Opción: ");
            try {
                switch (option) {
                    case "1" -> createCountry();
                    case "2" -> createCity();
                    case "3" -> createLocation();
                    case "4" -> createDepartment();
                    case "5" -> createJob();
                    case "6" -> createEmployee();
                    case "7" -> selectEmployee();
                    case "8" -> updateEmployee();
                    case "9" -> changeDepartment();
                    case "10" -> retireEmployee();
                    case "11" -> selectHistory();
                    case "12" -> listCatalogs();
                    case "0" -> running = false;
                    default -> System.out.println("Opción no válida; intente de nuevo.");
                }
            } catch (IOException ex) {
                System.err.println("La solicitud no pudo confirmarse. Si era una escritura, consulte el estado por ID antes de repetirla.");
                throw ex;
            } catch (IllegalArgumentException ex) {
                System.out.println("Dato inválido: " + ex.getMessage());
            }
        }
    }

    private void createCountry() throws IOException {
        ObjectNode p = JSON.objectNode().put("paisId", positiveId("ID de país"))
                .put("nombre", prompt("Nombre: "));
        show(client.send("INSERT_PAIS", p));
    }

    private void createCity() throws IOException {
        ObjectNode p = JSON.objectNode().put("ciudadId", positiveId("ID de ciudad"))
                .put("paisId", positiveId("ID de país existente"))
                .put("nombre", prompt("Nombre de la ciudad: "));
        show(client.send("INSERT_CIUDAD", p));
    }

    private void createLocation() throws IOException {
        ObjectNode p = JSON.objectNode().put("localizacionId", positiveId("ID de localización"))
                .put("ciudadId", positiveId("ID de ciudad existente"))
                .put("direccion", prompt("Dirección de la oficina: "));
        show(client.send("INSERT_LOCALIZACION", p));
    }

    private void createDepartment() throws IOException {
        ObjectNode p = JSON.objectNode().put("departamentoId", positiveId("ID de departamento"))
                .put("nombre", prompt("Nombre: "))
                .put("localizacionId", positiveId("ID de localización existente"));
        show(client.send("INSERT_DEPARTAMENTO", p));
    }

    private void createJob() throws IOException {
        ObjectNode p = JSON.objectNode().put("cargoId", positiveId("ID de cargo"))
                .put("nombre", prompt("Nombre: "))
                .put("sueldoMinimo", prompt("Sueldo mínimo: "))
                .put("sueldoMaximo", prompt("Sueldo máximo: "));
        show(client.send("INSERT_CARGO", p));
    }

    private void createEmployee() throws IOException {
        ObjectNode p = JSON.objectNode()
                .put("empleadoId", positiveId("ID de empleado"))
                .put("primerNombre", prompt("Primer nombre: "));
        p.put("segundoNombre", nullableText("Segundo nombre (vacío si no aplica): "));
        p.put("email", prompt("Correo: "));
        p.put("fechaNacimiento", prompt("Fecha de nacimiento (AAAA-MM-DD): "));
        p.put("sueldo", prompt("Sueldo: "));
        String commission = prompt("Comisión (vacío = 0): ");
        if (commission.isBlank()) {
            p.put("comision", BigDecimal.ZERO);
        } else {
            p.put("comision", commission);
        }
        p.put("cargoId", positiveId("ID de cargo existente"));
        String manager = prompt("ID de gerente (vacío si no aplica): ");
        if (manager.isBlank()) {
            p.putNull("gerenteId");
        } else {
            p.put("gerenteId", parsePositive(manager, "gerenteId"));
        }
        p.put("departamentoId", positiveId("ID de departamento existente"));
        show(client.send("INSERT_EMPLEADO", p));
    }

    private void selectEmployee() throws IOException {
        show(client.send("SELECT_EMPLEADO",
                JSON.objectNode().put("empleadoId", positiveId("ID de empleado"))));
    }

    private void updateEmployee() throws IOException {
        int employeeId = positiveId("ID de empleado");
        String[] fields = {"primerNombre", "segundoNombre", "email", "fechaNacimiento",
            "sueldo", "comision", "cargoId", "gerenteId", "departamentoId"};
        System.out.println("Campos: 1 primer nombre, 2 segundo nombre, 3 email, 4 fecha de nacimiento,");
        System.out.println("        5 sueldo, 6 comisión, 7 cargo ID, 8 gerente ID, 9 departamento ID");
        int choice = positiveId("Campo (1-9)");
        if (choice > fields.length) {
            throw new IllegalArgumentException("Seleccione un campo entre 1 y 9.");
        }
        String field = fields[choice - 1];
        String entered = prompt("Nuevo valor (vacío elimina un opcional): ");
        Object value = switch (field) {
            case "segundoNombre" -> entered.isBlank() ? null : entered;
            case "comision" -> entered.isBlank() ? null : entered;
            case "gerenteId" -> entered.isBlank() ? null : parsePositive(entered, field);
            case "cargoId", "departamentoId" -> parsePositive(entered, field);
            default -> entered;
        };
        ObjectNode p = JSON.objectNode().put("empleadoId", employeeId).put("campo", field);
        if (value == null) {
            p.putNull("valor");
        } else if (value instanceof Integer number) {
            p.put("valor", number);
        } else {
            p.put("valor", value.toString());
        }
        show(client.send("UPDATE_EMPLEADO", p));
    }

    private void changeDepartment() throws IOException {
        System.out.println("Se cambiará la ubicación de su departamento; no un domicilio personal.");
        ObjectNode p = JSON.objectNode()
                .put("empleadoId", positiveId("ID de empleado"))
                .put("departamentoId", positiveId("ID de departamento destino"));
        show(client.send("CAMBIAR_UBICACION_EMPLEADO", p));
    }

    private void retireEmployee() throws IOException {
        ObjectNode p = JSON.objectNode()
                .put("empleadoId", positiveId("ID de empleado"))
                .put("historicoId", positiveId("ID nuevo de histórico"));
        String confirmation = prompt("Confirme el retiro escribiendo RETIRAR: ");
        if (!"RETIRAR".equals(confirmation)) {
            System.out.println("Retiro cancelado; no se envió ninguna solicitud.");
            return;
        }
        show(client.send("DELETE_EMPLEADO", p));
    }

    private void selectHistory() throws IOException {
        show(client.send("SELECT_HISTORICO_EMPLEADO",
                JSON.objectNode().put("empleadoId", positiveId("ID de empleado"))));
    }

    private void listCatalogs() throws IOException {
        show(client.send("LIST_CATALOGOS", JSON.objectNode()));
    }

    private void show(Response response) {
        if (response.success()) {
            System.out.println(response.message());
        } else {
            System.out.printf("Error [%s]: %s%n", response.code(), response.message());
        }
        JsonNode data = response.data();
        if (data != null && !data.isNull() && !data.isEmpty()) {
            try {
                System.out.println(ProtocolCodec.mapper().writerWithDefaultPrettyPrinter().writeValueAsString(data));
            } catch (IOException ex) {
                System.out.println("No se pudo mostrar el detalle recibido.");
            }
        }
    }

    private void printMenu() {
        System.out.println();
        System.out.println("RECURSOS HUMANOS - CLIENTE SOCKET");
        System.out.println("1. Crear país");
        System.out.println("2. Crear ciudad");
        System.out.println("3. Crear localización");
        System.out.println("4. Crear departamento");
        System.out.println("5. Crear cargo");
        System.out.println("6. Registrar empleado");
        System.out.println("7. Consultar empleado");
        System.out.println("8. Actualizar datos de empleado");
        System.out.println("9. Cambiar ubicación / departamento");
        System.out.println("10. Retirar empleado (lógico)");
        System.out.println("11. Consultar histórico");
        System.out.println("12. Consultar catálogos");
        System.out.println("0. Salir");
    }

    private String prompt(String label) {
        System.out.print(label);
        return scanner.nextLine().trim();
    }

    private String nullableText(String label) {
        String value = prompt(label);
        return value.isBlank() ? null : value;
    }

    private int positiveId(String label) {
        return parsePositive(prompt(label), label);
    }

    private static int parsePositive(String value, String label) {
        try {
            int parsed = Integer.parseInt(value);
            if (parsed <= 0) {
                throw new NumberFormatException();
            }
            return parsed;
        } catch (NumberFormatException ex) {
            throw new IllegalArgumentException(label + " debe ser un entero positivo.");
        }
    }

}
