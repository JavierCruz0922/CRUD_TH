package edu.recursoshumanos.client;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import edu.recursoshumanos.protocol.Response;
import java.awt.BorderLayout;
import java.awt.FlowLayout;
import java.awt.GridLayout;
import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.List;
import java.util.Map;
import javax.swing.BorderFactory;
import javax.swing.JButton;
import javax.swing.JComboBox;
import javax.swing.JLabel;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JTable;
import javax.swing.JTextField;
import javax.swing.table.AbstractTableModel;

abstract class EntityPanel extends JPanel {
    private final ClientRequest request;
    private final EntityDefinition definition;
    private final RecordTableModel model;
    private final JTable table;
    private final JTextField search = new JTextField(22);
    private final Map<String, JTextField> idFilters = new LinkedHashMap<>();
    private final JTextField fromDate = new JTextField(10);
    private final JTextField throughDate = new JTextField(10);
    private final JComboBox<String> activeFilter = new JComboBox<>(
            new String[]{"Todos", "Activos", "Retirados"});
    private final JLabel message = new JLabel("Seleccione Actualizar para consultar los registros.");
    private final JLabel pageLabel = new JLabel("Página 1");
    private final JButton previous = new JButton("Anterior");
    private final JButton next = new JButton("Siguiente");
    private JButton editButton;
    private JButton transferButton;
    private JButton retireButton;
    private int page = 1;
    private boolean hasMore;

    EntityPanel(ClientRequest request, EntityDefinition definition) {
        super(new BorderLayout(8, 8));
        this.request = request;
        this.definition = definition;
        idFilterLabels().keySet().forEach(key -> idFilters.put(key, new JTextField(7)));
        this.model = new RecordTableModel(definition.columns());
        this.table = new JTable(model);
        table.setAutoCreateRowSorter(true);
        table.setSelectionMode(javax.swing.ListSelectionModel.SINGLE_SELECTION);
        table.setFillsViewportHeight(true);
        table.setAutoResizeMode(JTable.AUTO_RESIZE_OFF);
        table.setRowHeight(24);
        table.setBorder(BorderFactory.createEmptyBorder());
        previous.setEnabled(false);
        next.setEnabled(false);

        add(createHeader(), BorderLayout.NORTH);
        add(new JScrollPane(table), BorderLayout.CENTER);
        add(createFooter(), BorderLayout.SOUTH);
        table.getSelectionModel().addListSelectionListener(event -> updateSelectionActions());
        table.addMouseListener(new java.awt.event.MouseAdapter() {
            @Override
            public void mouseClicked(java.awt.event.MouseEvent event) {
                if (event.getClickCount() == 2 && table.getSelectedRow() >= 0) {
                    showSelectedDetails();
                }
            }
        });
        previous.addActionListener(event -> {
            if (page > 1) {
                page--;
                loadPage();
            }
        });
        next.addActionListener(event -> {
            if (hasMore) {
                page++;
                loadPage();
            }
        });
        updateSelectionActions();
    }

    void onShow() {
        loadPage();
    }

    private JPanel createHeader() {
        JPanel wrapper = new JPanel(new BorderLayout(6, 8));
        JLabel title = new JLabel(definition.title());
        title.setFont(title.getFont().deriveFont(java.awt.Font.BOLD, 20f));
        JPanel titleBar = new JPanel(new BorderLayout());
        titleBar.add(title, BorderLayout.WEST);
        JPanel filters = new JPanel();
        filters.setLayout(new javax.swing.BoxLayout(filters, javax.swing.BoxLayout.Y_AXIS));
        JPanel searchRow = new JPanel(new FlowLayout(FlowLayout.LEADING, 6, 2));
        searchRow.add(new JLabel("Buscar"));
        searchRow.add(search);
        JButton searchButton = new JButton("Buscar");
        searchButton.addActionListener(event -> {
            page = 1;
            loadPage();
        });
        JButton clearButton = new JButton("Limpiar");
        clearButton.addActionListener(event -> {
            search.setText("");
            idFilters.values().forEach(field -> field.setText(""));
            fromDate.setText("");
            throughDate.setText("");
            activeFilter.setSelectedIndex(0);
            page = 1;
            loadPage();
        });
        JButton refreshButton = new JButton("Actualizar");
        refreshButton.addActionListener(event -> loadPage());
        searchRow.add(searchButton);
        searchRow.add(clearButton);
        searchRow.add(refreshButton);
        filters.add(searchRow);
        JPanel idRow = new JPanel(new FlowLayout(FlowLayout.LEADING, 6, 2));
        idFilterLabels().forEach((key, label) -> {
            idRow.add(new JLabel(label));
            idRow.add(idFilters.get(key));
        });
        if (definition.employee()) {
            idRow.add(activeFilter);
        }
        if (!idFilters.isEmpty() || definition.employee()) {
            filters.add(idRow);
        }
        if (definition.history()) {
            JPanel dateRow = new JPanel(new FlowLayout(FlowLayout.LEADING, 6, 2));
            dateRow.add(new JLabel("Desde (AAAA-MM-DD)"));
            dateRow.add(fromDate);
            dateRow.add(new JLabel("Hasta (AAAA-MM-DD)"));
            dateRow.add(throughDate);
            filters.add(dateRow);
        }
        wrapper.add(titleBar, BorderLayout.NORTH);
        wrapper.add(filters, BorderLayout.CENTER);
        wrapper.setBorder(BorderFactory.createEmptyBorder(10, 10, 0, 10));
        return wrapper;
    }

    private JPanel createFooter() {
        JPanel wrapper = new JPanel(new BorderLayout(8, 4));
        JPanel actions = new JPanel(new FlowLayout(FlowLayout.LEADING, 6, 4));
        JButton create = new JButton("Nuevo");
        JButton edit = new JButton("Editar");
        JButton details = new JButton("Detalle");
        create.setVisible(definition.insertOperation() != null);
        edit.setVisible(definition.updateOperation() != null);
        if (definition.insertOperation() != null) {
            create.addActionListener(event -> new RecordEditorDialog(
                    this, definition, request, null, this::loadPage).setVisible(true));
            actions.add(create);
        }
        if (definition.updateOperation() != null) {
            edit.addActionListener(event -> editSelected());
            edit.setName("editRecord");
            editButton = edit;
            actions.add(edit);
        }
        details.addActionListener(event -> showSelectedDetails());
        actions.add(details);
        if (definition.employee()) {
            JButton transfer = new JButton("Trasladar");
            JButton retire = new JButton("Retirar");
            transfer.addActionListener(event -> transferSelected());
            retire.addActionListener(event -> retireSelected());
            transfer.setName("transferEmployee");
            retire.setName("retireEmployee");
            transferButton = transfer;
            retireButton = retire;
            actions.add(transfer);
            actions.add(retire);
        }
        JPanel pagination = new JPanel(new FlowLayout(FlowLayout.TRAILING, 6, 4));
        pagination.add(previous);
        pagination.add(pageLabel);
        pagination.add(next);
        wrapper.add(message, BorderLayout.CENTER);
        wrapper.add(actions, BorderLayout.WEST);
        wrapper.add(pagination, BorderLayout.EAST);
        wrapper.setBorder(BorderFactory.createEmptyBorder(0, 10, 8, 10));
        return wrapper;
    }

    private void loadPage() {
        ObjectNode payload = ClientFrame.json().objectNode()
                .put("page", page)
                .put("pageSize", 25);
        String text = search.getText().trim();
        if (!text.isEmpty()) {
            payload.put("search", text);
        }
        for (Map.Entry<String, JTextField> filter : idFilters.entrySet()) {
            String id = filter.getValue().getText().trim();
            if (id.isEmpty()) {
                continue;
            }
            try {
                int parsedId = Integer.parseInt(id);
                if (parsedId <= 0) {
                    throw new NumberFormatException();
                }
                payload.put(filter.getKey(), parsedId);
            } catch (NumberFormatException ex) {
                message.setText(filter.getKey() + " debe ser un entero positivo.");
                return;
            }
        }
        if (definition.employee()) {
            if (activeFilter.getSelectedIndex() != 0) {
                payload.put("activo", activeFilter.getSelectedIndex() == 1 ? "S" : "N");
            }
        }
        if (definition.history()) {
            if (!fromDate.getText().trim().isEmpty()) {
                payload.put("desde", fromDate.getText().trim());
            }
            if (!throughDate.getText().trim().isEmpty()) {
                payload.put("hasta", throughDate.getText().trim());
            }
        }
        message.setText("Cargando datos…");
        request.send(definition.listOperation(), payload, response -> {
            if (!response.success()) {
                message.setText(response.message() + " (los datos visibles pueden estar desactualizados)");
                return;
            }
            JsonNode data = response.data();
            JsonNode rows = data == null ? null : data.get("rows");
            if (rows == null || !rows.isArray()) {
                message.setText("Respuesta de listado no válida; conserve los datos visibles y revise el servidor.");
                return;
            }
            List<JsonNode> records = new ArrayList<>();
            rows.forEach(records::add);
            model.setRecords(records);
            page = data.path("page").asInt(page);
            hasMore = data.path("hasMore").asBoolean(false);
            pageLabel.setText("Página " + page);
            previous.setEnabled(page > 1);
            next.setEnabled(hasMore);
            message.setText(records.isEmpty() ? "No se encontraron registros." :
                    records.size() + " registro(s) en esta página.");
            updateSelectionActions();
        });
    }

    private void showSelectedDetails() {
        JsonNode record = selectedRecord();
        if (record == null) {
            message.setText("Seleccione un registro de la tabla.");
            return;
        }
        ObjectNode payload = ClientFrame.json().objectNode().put(definition.idKey(),
                record.path(definition.idKey()).asInt());
        request.send(definition.detailOperation(), payload, response -> {
            if (!response.success() || response.data() == null) {
                message.setText(response.message());
                return;
            }
            RecordEditorDialog.showDetails(this, definition.title(), response.data());
        });
    }

    private void editSelected() {
        JsonNode selected = selectedRecord();
        if (selected == null) {
            message.setText("Seleccione un registro para editar.");
            return;
        }
        if (definition.employee() && !"S".equals(selected.path("activo").asText())) {
            message.setText("Los empleados retirados son de solo lectura.");
            return;
        }
        request.send(definition.detailOperation(),
                ClientFrame.json().objectNode().put(definition.idKey(),
                        selected.path(definition.idKey()).asInt()), response -> {
                    if (!response.success() || response.data() == null) {
                        message.setText(response.message());
                        loadPage();
                        return;
                    }
                    new RecordEditorDialog(this, definition, request, response.data(), this::loadPage)
                            .setVisible(true);
                });
    }

    private void transferSelected() {
        JsonNode selected = selectedRecord();
        if (selected == null) {
            message.setText("Seleccione un empleado para trasladar.");
            return;
        }
        if (!"S".equals(selected.path("activo").asText())) {
            message.setText("No se puede trasladar un empleado retirado.");
            return;
        }
        int answer = JOptionPane.showConfirmDialog(this,
                "Origen actual: " + selected.path("departamento").asText() + " — "
                        + selected.path("direccion").asText() + ", "
                        + selected.path("ciudad").asText()
                        + "\nSeleccione un departamento destino.",
                "Traslado de empleado", JOptionPane.OK_CANCEL_OPTION, JOptionPane.QUESTION_MESSAGE);
        if (answer != JOptionPane.OK_OPTION) {
            return;
        }
        EntityPickerDialog.Selection department = EntityPickerDialog.choose(
                this, request, "Seleccione departamento destino",
                "LIST_DEPARTAMENTOS", "departamentoId",
                List.of(new EntityColumn("departamentoId", "ID", true),
                        new EntityColumn("nombre", "Departamento", false),
                        new EntityColumn("ciudad", "Ciudad", false)));
        if (department == null) {
            return;
        }
        ObjectNode payload = ClientFrame.json().objectNode()
                .put("empleadoId", selected.path("empleadoId").asInt())
                .put("departamentoId", department.id());
        request.send("CAMBIAR_UBICACION_EMPLEADO", payload, response -> {
            message.setText(response.message());
            if (response.success()) {
                loadPage();
            }
        });
    }

    private void retireSelected() {
        JsonNode selected = selectedRecord();
        if (selected == null) {
            message.setText("Seleccione un empleado para retirar.");
            return;
        }
        if (!"S".equals(selected.path("activo").asText())) {
            message.setText("El empleado ya está retirado; no se puede repetir la operación.");
            return;
        }
        JTextField historyId = new JTextField(12);
        JPanel prompt = new JPanel(new GridLayout(0, 1, 4, 4));
        prompt.add(new JLabel("Empleado: " + selected.path("empleadoId").asText()
                + " — " + selected.path("primerNombre").asText()));
        prompt.add(new JLabel("Cargo: " + selected.path("cargo").asText()
                + " | Departamento: " + selected.path("departamento").asText()));
        prompt.add(new JLabel("Ubicación: " + selected.path("direccion").asText()
                + ", " + selected.path("ciudad").asText()));
        prompt.add(new JLabel("El servidor guardará el histórico y marcará el empleado como retirado."));
        prompt.add(new JLabel("ID nuevo de histórico"));
        prompt.add(historyId);
        int answer = JOptionPane.showConfirmDialog(this, prompt, "Confirmar retiro lógico",
                JOptionPane.OK_CANCEL_OPTION, JOptionPane.WARNING_MESSAGE);
        if (answer != JOptionPane.OK_OPTION) {
            message.setText("Retiro cancelado; no se envió ninguna solicitud.");
            return;
        }
        try {
            int id = Integer.parseInt(historyId.getText().trim());
            if (id <= 0) {
                throw new NumberFormatException();
            }
            request.send("DELETE_EMPLEADO", ClientFrame.json().objectNode()
                    .put("empleadoId", selected.path("empleadoId").asInt())
                    .put("historicoId", id), response -> {
                        message.setText(response.message());
                        if (response.success()) {
                            loadPage();
                        }
                    });
        } catch (NumberFormatException ex) {
            message.setText("El ID de histórico debe ser un entero positivo.");
        }
    }

    private JsonNode selectedRecord() {
        int selected = table.getSelectedRow();
        if (selected < 0) {
            return null;
        }
        return model.recordAt(table.convertRowIndexToModel(selected));
    }

    private void updateSelectionActions() {
        boolean selected = table.getSelectedRow() >= 0;
        boolean activeEmployee = selected && (!definition.employee()
                || "S".equals(selectedRecord().path("activo").asText()));
        if (editButton != null) {
            editButton.setEnabled(activeEmployee);
        }
        if (transferButton != null) {
            transferButton.setEnabled(activeEmployee);
        }
        if (retireButton != null) {
            retireButton.setEnabled(activeEmployee);
        }
    }

    private Map<String, String> idFilterLabels() {
        Map<String, String> labels = new LinkedHashMap<>();
        labels.put(definition.idKey(), "ID");
        switch (definition.listOperation()) {
            case "LIST_EMPLEADOS" -> {
                labels.put("cargoId", "Cargo ID");
                labels.put("departamentoId", "Departamento ID");
                labels.put("ciudadId", "Ciudad ID");
            }
            case "LIST_CIUDADES" -> labels.put("paisId", "País ID");
            case "LIST_LOCALIZACIONES" -> {
                labels.put("ciudadId", "Ciudad ID");
                labels.put("paisId", "País ID");
            }
            case "LIST_DEPARTAMENTOS" -> {
                labels.put("localizacionId", "Localización ID");
                labels.put("ciudadId", "Ciudad ID");
            }
            case "LIST_HISTORICO" -> {
                labels.put("empleadoId", "Empleado ID");
                labels.put("cargoId", "Cargo ID");
                labels.put("departamentoId", "Departamento ID");
            }
            default -> {
            }
        }
        return labels;
    }

    record EntityColumn(String key, String label, boolean numeric) {
    }

    record FormField(String key, String label, boolean required,
                     String referenceOperation, String referenceId,
                     List<EntityColumn> referenceColumns) {
        static FormField text(String key, String label, boolean required) {
            return new FormField(key, label, required, null, null, List.of());
        }

        static FormField reference(String key, String label, boolean required,
                                   String operation, String idKey, List<EntityColumn> columns) {
            return new FormField(key, label, required, operation, idKey, columns);
        }
    }

    static record EntityDefinition(String title, String listOperation, String detailOperation,
                                   String idKey, List<EntityColumn> columns, boolean employee,
                                   boolean history, String insertOperation, String updateOperation,
                                   List<FormField> fields) {
        private static final List<EntityColumn> COUNTRY_COLUMNS = List.of(
                new EntityColumn("paisId", "ID", true), new EntityColumn("nombre", "País", false));
        private static final List<EntityColumn> CITY_COLUMNS = List.of(
                new EntityColumn("ciudadId", "ID", true), new EntityColumn("nombre", "Ciudad", false),
                new EntityColumn("pais", "País", false));
        private static final List<EntityColumn> LOCATION_COLUMNS = List.of(
                new EntityColumn("localizacionId", "ID", true),
                new EntityColumn("direccion", "Dirección", false),
                new EntityColumn("ciudad", "Ciudad", false), new EntityColumn("pais", "País", false));
        private static final List<EntityColumn> DEPARTMENT_COLUMNS = List.of(
                new EntityColumn("departamentoId", "ID", true),
                new EntityColumn("nombre", "Departamento", false),
                new EntityColumn("direccion", "Dirección", false),
                new EntityColumn("ciudad", "Ciudad", false));
        private static final List<EntityColumn> JOB_COLUMNS = List.of(
                new EntityColumn("cargoId", "ID", true), new EntityColumn("nombre", "Cargo", false),
                new EntityColumn("sueldoMinimo", "Sueldo mínimo", true),
                new EntityColumn("sueldoMaximo", "Sueldo máximo", true));
        private static final List<EntityColumn> EMPLOYEE_COLUMNS = List.of(
                new EntityColumn("empleadoId", "ID", true), new EntityColumn("primerNombre", "Nombre", false),
                new EntityColumn("segundoNombre", "Segundo nombre", false),
                new EntityColumn("email", "Correo", false), new EntityColumn("cargo", "Cargo", false),
                new EntityColumn("departamento", "Departamento", false),
                new EntityColumn("ciudad", "Ciudad", false), new EntityColumn("sueldo", "Sueldo", true),
                new EntityColumn("direccion", "Dirección", false),
                new EntityColumn("activo", "Estado", false));
        private static final List<EntityColumn> HISTORY_COLUMNS = List.of(
                new EntityColumn("historicoId", "ID histórico", true),
                new EntityColumn("empleadoId", "ID empleado", true),
                new EntityColumn("primerNombre", "Empleado", false),
                new EntityColumn("fechaRetiro", "Fecha de retiro", false),
                new EntityColumn("cargo", "Cargo", false),
                new EntityColumn("departamento", "Departamento", false));

        static EntityDefinition employees() {
            return new EntityDefinition("Empleados", "LIST_EMPLEADOS", "SELECT_EMPLEADO",
                    "empleadoId", EMPLOYEE_COLUMNS, true, false, "INSERT_EMPLEADO",
                    "UPDATE_EMPLEADO_COMPLETO", List.of(
                    FormField.text("primerNombre", "Primer nombre", true),
                    FormField.text("segundoNombre", "Segundo nombre", false),
                    FormField.text("email", "Correo", true),
                    FormField.text("fechaNacimiento", "Fecha de nacimiento (AAAA-MM-DD)", true),
                    FormField.text("sueldo", "Sueldo", true),
                    FormField.text("comision", "Comisión", false),
                    FormField.reference("cargoId", "Cargo", true, "LIST_CARGOS", "cargoId", JOB_COLUMNS),
                    FormField.reference("gerenteId", "Gerente (opcional)", false,
                            "LIST_EMPLEADOS", "empleadoId", EMPLOYEE_COLUMNS),
                    FormField.reference("departamentoId", "Departamento", true,
                            "LIST_DEPARTAMENTOS", "departamentoId", DEPARTMENT_COLUMNS)));
        }

        static EntityDefinition countries() {
            return new EntityDefinition("Países", "LIST_PAISES", "SELECT_PAIS", "paisId",
                    COUNTRY_COLUMNS, false, false, "INSERT_PAIS", "UPDATE_PAIS",
                    List.of(FormField.text("nombre", "Nombre", true)));
        }

        static EntityDefinition cities() {
            return new EntityDefinition("Ciudades", "LIST_CIUDADES", "SELECT_CIUDAD", "ciudadId",
                    CITY_COLUMNS, false, false, "INSERT_CIUDAD", "UPDATE_CIUDAD",
                    List.of(FormField.text("nombre", "Nombre", true),
                            FormField.reference("paisId", "País", true,
                                    "LIST_PAISES", "paisId", COUNTRY_COLUMNS)));
        }

        static EntityDefinition locations() {
            return new EntityDefinition("Localizaciones", "LIST_LOCALIZACIONES",
                    "SELECT_LOCALIZACION", "localizacionId", LOCATION_COLUMNS, false, false,
                    "INSERT_LOCALIZACION", "UPDATE_LOCALIZACION",
                    List.of(FormField.text("direccion", "Dirección de oficina", true),
                            FormField.reference("ciudadId", "Ciudad", true,
                                    "LIST_CIUDADES", "ciudadId", CITY_COLUMNS)));
        }

        static EntityDefinition departments() {
            return new EntityDefinition("Departamentos", "LIST_DEPARTAMENTOS",
                    "SELECT_DEPARTAMENTO", "departamentoId", DEPARTMENT_COLUMNS, false, false,
                    "INSERT_DEPARTAMENTO", "UPDATE_DEPARTAMENTO",
                    List.of(FormField.text("nombre", "Nombre", true),
                            FormField.reference("localizacionId", "Localización", true,
                                    "LIST_LOCALIZACIONES", "localizacionId", LOCATION_COLUMNS)));
        }

        static EntityDefinition jobs() {
            return new EntityDefinition("Cargos", "LIST_CARGOS", "SELECT_CARGO", "cargoId",
                    JOB_COLUMNS, false, false, "INSERT_CARGO", "UPDATE_CARGO",
                    List.of(FormField.text("nombre", "Nombre", true),
                            FormField.text("sueldoMinimo", "Sueldo mínimo", true),
                            FormField.text("sueldoMaximo", "Sueldo máximo", true)));
        }

        static EntityDefinition historyModule() {
            return new EntityDefinition("Histórico", "LIST_HISTORICO", "SELECT_HISTORICO",
                    "historicoId", HISTORY_COLUMNS, false, true, null, null, List.of());
        }
    }

    private static final class RecordTableModel extends AbstractTableModel {
        private final List<EntityColumn> columns;
        private List<JsonNode> records = List.of();

        private RecordTableModel(List<EntityColumn> columns) {
            this.columns = columns;
        }

        void setRecords(List<JsonNode> records) {
            this.records = List.copyOf(records);
            fireTableDataChanged();
        }

        JsonNode recordAt(int index) {
            return records.get(index);
        }

        @Override
        public int getRowCount() {
            return records.size();
        }

        @Override
        public int getColumnCount() {
            return columns.size();
        }

        @Override
        public String getColumnName(int column) {
            return columns.get(column).label();
        }

        @Override
        public Class<?> getColumnClass(int columnIndex) {
            return columns.get(columnIndex).numeric() ? java.math.BigDecimal.class : String.class;
        }

        @Override
        public Object getValueAt(int rowIndex, int columnIndex) {
            JsonNode value = records.get(rowIndex).get(columns.get(columnIndex).key());
            if (value == null || value.isNull()) {
                return "";
            }
            if (columns.get(columnIndex).numeric()) {
                return new java.math.BigDecimal(value.asText());
            }
            return value.asText();
        }
    }
}

final class EmployeePanel extends EntityPanel {
    EmployeePanel(ClientRequest request) {
        super(request, EntityDefinition.employees());
    }
}

final class CountryPanel extends EntityPanel {
    CountryPanel(ClientRequest request) {
        super(request, EntityDefinition.countries());
    }
}

final class CityPanel extends EntityPanel {
    CityPanel(ClientRequest request) {
        super(request, EntityDefinition.cities());
    }
}

final class LocationPanel extends EntityPanel {
    LocationPanel(ClientRequest request) {
        super(request, EntityDefinition.locations());
    }
}

final class DepartmentPanel extends EntityPanel {
    DepartmentPanel(ClientRequest request) {
        super(request, EntityDefinition.departments());
    }
}

final class JobPanel extends EntityPanel {
    JobPanel(ClientRequest request) {
        super(request, EntityDefinition.jobs());
    }
}

final class HistoryPanel extends EntityPanel {
    HistoryPanel(ClientRequest request) {
        super(request, EntityDefinition.historyModule());
    }
}
