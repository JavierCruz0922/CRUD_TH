package edu.recursoshumanos.client;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ArrayNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import edu.recursoshumanos.protocol.Response;
import java.awt.BorderLayout;
import java.awt.Component;
import java.awt.FlowLayout;
import java.awt.GridLayout;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.util.ArrayList;
import java.util.List;
import javax.swing.BorderFactory;
import javax.swing.JButton;
import javax.swing.JComboBox;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JTable;
import javax.swing.JTextField;
import javax.swing.table.AbstractTableModel;

final class ConsultasPanel extends JPanel {
    private final ClientRequest request;
    private final JComboBox<QueryItem> querySelector = new JComboBox<>();
    private final JPanel parameters = new JPanel(new GridLayout(0, 2, 8, 6));
    private final JPanel parameterFields = new JPanel(new GridLayout(0, 2, 8, 6));
    private final JLabel description = new JLabel("Seleccione una consulta disponible.");
    private final JLabel status = new JLabel("Las consultas son de solo lectura y se ejecutan en el servidor.");
    private final JLabel pageLabel = new JLabel("Página 1");
    private final JButton previous = new JButton("Anterior");
    private final JButton next = new JButton("Siguiente");
    private final QueryTableModel tableModel = new QueryTableModel();
    private final JTable table = new JTable(tableModel);
    private int page = 1;
    private int pageSize = 25;
    private boolean hasMore;
    private boolean loadingQueries;

    ConsultasPanel(ClientRequest request) {
        super(new BorderLayout(8, 8));
        this.request = request;
        querySelector.addActionListener(event -> showSelectedQuery());
        table.setAutoCreateRowSorter(true);
        table.setFillsViewportHeight(true);
        table.setAutoResizeMode(JTable.AUTO_RESIZE_OFF);
        table.setRowHeight(24);
        previous.setEnabled(false);
        next.setEnabled(false);

        JPanel heading = new JPanel(new BorderLayout(8, 8));
        JLabel title = new JLabel("Consultas configurables");
        title.setFont(title.getFont().deriveFont(java.awt.Font.BOLD, 20f));
        JPanel selector = new JPanel(new FlowLayout(FlowLayout.LEADING, 6, 2));
        selector.add(new JLabel("Consulta"));
        selector.add(querySelector);
        JButton reload = new JButton("Actualizar catálogo");
        reload.addActionListener(event -> loadCatalog());
        selector.add(reload);
        heading.add(title, BorderLayout.NORTH);
        heading.add(selector, BorderLayout.CENTER);

        JPanel queryInfo = new JPanel(new BorderLayout(4, 4));
        queryInfo.add(description, BorderLayout.NORTH);
        parameters.setBorder(BorderFactory.createTitledBorder("Parámetros"));
        queryInfo.add(parameters, BorderLayout.CENTER);
        JButton execute = new JButton("Ejecutar");
        execute.addActionListener(event -> executeQuery());
        JPanel queryActions = new JPanel(new FlowLayout(FlowLayout.LEADING));
        queryActions.add(execute);
        queryInfo.add(queryActions, BorderLayout.SOUTH);
        heading.add(queryInfo, BorderLayout.SOUTH);
        heading.setBorder(BorderFactory.createEmptyBorder(10, 10, 4, 10));

        JPanel footer = new JPanel(new BorderLayout());
        JPanel paging = new JPanel(new FlowLayout(FlowLayout.TRAILING, 6, 4));
        previous.addActionListener(event -> {
            if (page > 1) {
                page--;
                executeQuery();
            }
        });
        next.addActionListener(event -> {
            if (hasMore) {
                page++;
                executeQuery();
            }
        });
        paging.add(previous);
        paging.add(pageLabel);
        paging.add(next);
        footer.add(status, BorderLayout.CENTER);
        footer.add(paging, BorderLayout.EAST);
        footer.setBorder(BorderFactory.createEmptyBorder(0, 10, 8, 10));

        add(heading, BorderLayout.NORTH);
        add(new JScrollPane(table), BorderLayout.CENTER);
        add(footer, BorderLayout.SOUTH);
        showSelectedQuery();
    }

    void onShow() {
        loadCatalog();
    }

    private void loadCatalog() {
        loadingQueries = true;
        status.setText("Cargando catálogo de consultas…");
        request.send("LIST_QUERIES", ClientFrame.json().objectNode(), response -> {
            loadingQueries = false;
            if (!response.success()) {
                status.setText(response.message());
                return;
            }
            JsonNode queries = response.data() == null ? null : response.data().get("consultas");
            if (queries == null || !queries.isArray()) {
                status.setText("El servidor devolvió un catálogo de consultas no válido.");
                return;
            }
            String selectedId = selectedQuery() == null ? null : selectedQuery().id();
            querySelector.removeAllItems();
            for (JsonNode query : queries) {
                ArrayNode queryParameters = query.path("parametros").isArray()
                        ? (ArrayNode) query.path("parametros") : ClientFrame.json().arrayNode();
                querySelector.addItem(new QueryItem(query.path("id").asText(),
                        query.path("nombre").asText(), query.path("descripcion").asText(),
                        query.path("maxFilas").asInt(100), queryParameters.deepCopy()));
            }
            if (selectedId != null) {
                for (int i = 0; i < querySelector.getItemCount(); i++) {
                    if (selectedId.equals(querySelector.getItemAt(i).id())) {
                        querySelector.setSelectedIndex(i);
                        break;
                    }
                }
            }
            showSelectedQuery();
            status.setText(querySelector.getItemCount() == 0
                    ? "No hay consultas activas en el servidor."
                    : querySelector.getItemCount() + " consulta(s) activa(s).");
        });
    }

    private void showSelectedQuery() {
        QueryItem item = selectedQuery();
        page = 1;
        pageSize = item == null ? 25 : Math.min(25, item.maxRows());
        pageLabel.setText("Página 1");
        previous.setEnabled(false);
        next.setEnabled(false);
        tableModel.setResult(List.of(), List.of());
        parameterFields.removeAll();
        if (item == null) {
            description.setText("Seleccione una consulta disponible.");
            parameters.removeAll();
            parameters.revalidate();
            parameters.repaint();
            return;
        }
        description.setText("<html><b>" + escape(item.description()) + "</b></html>");
        for (JsonNode parameter : item.parameters()) {
            String name = parameter.path("nombre").asText();
            String type = parameter.path("tipo").asText();
            boolean required = parameter.path("requerido").asBoolean();
            JTextField field = new JTextField(22);
            field.setName(name);
            parameterFields.add(new JLabel(name + " (" + type + ")" + (required ? " *" : "")));
            parameterFields.add(field);
        }
        parameters.removeAll();
        parameters.setLayout(new BorderLayout());
        parameters.add(parameterFields, BorderLayout.NORTH);
        parameters.revalidate();
        parameters.repaint();
    }

    private void executeQuery() {
        QueryItem item = selectedQuery();
        if (item == null || loadingQueries) {
            status.setText("No hay una consulta seleccionada.");
            return;
        }
        ObjectNode payload = ClientFrame.json().objectNode()
                .put("queryId", item.id())
                .put("page", page)
                .put("pageSize", pageSize);
        ObjectNode values = payload.putObject("parameters");
        try {
            for (JsonNode parameter : item.parameters()) {
                String name = parameter.path("nombre").asText();
                String type = parameter.path("tipo").asText();
                boolean required = parameter.path("requerido").asBoolean();
                JTextField field = findParameterField(name);
                String value = field.getText().trim();
                if (value.isEmpty()) {
                    if (required) {
                        throw new IllegalArgumentException("Complete el parámetro " + name + ".");
                    }
                    values.putNull(name);
                    continue;
                }
                switch (type) {
                    case "INTEGER" -> values.put(name, Integer.parseInt(value));
                    case "DECIMAL" -> values.put(name, new BigDecimal(value).toPlainString());
                    case "DATE" -> values.put(name, LocalDate.parse(value).toString());
                    case "BOOLEAN" -> {
                        if (!"true".equalsIgnoreCase(value) && !"false".equalsIgnoreCase(value)) {
                            throw new IllegalArgumentException(name + " debe ser true o false.");
                        }
                        values.put(name, Boolean.parseBoolean(value));
                    }
                    case "STRING" -> values.put(name, value);
                    default -> throw new IllegalArgumentException("Tipo de parámetro no reconocido: " + type);
                }
            }
        } catch (NumberFormatException | java.time.DateTimeException ex) {
            status.setText("Revise los tipos de los parámetros; fecha AAAA-MM-DD e importes decimales.");
            return;
        } catch (IllegalArgumentException ex) {
            status.setText(ex.getMessage());
            return;
        }
        status.setText("Ejecutando consulta…");
        request.send("EXECUTE_QUERY", payload, response -> {
            if (!response.success()) {
                status.setText(response.message() + " (los datos visibles pueden estar desactualizados)");
                return;
            }
            JsonNode data = response.data();
            JsonNode resultColumns = data == null ? null : data.get("columns");
            JsonNode rows = data == null ? null : data.get("rows");
            if (resultColumns == null || !resultColumns.isArray()
                    || rows == null || !rows.isArray()) {
                status.setText("La respuesta tabular no tiene el formato esperado.");
                return;
            }
            List<QueryColumn> columns = new ArrayList<>();
            resultColumns.forEach(column -> columns.add(new QueryColumn(
                    column.path("key").asText(), column.path("label").asText(),
                    column.path("type").asText())));
            List<JsonNode> resultRows = new ArrayList<>();
            rows.forEach(resultRows::add);
            tableModel.setResult(columns, resultRows);
            page = data.path("page").asInt(page);
            pageSize = data.path("pageSize").asInt(pageSize);
            hasMore = data.path("hasMore").asBoolean(false);
            pageLabel.setText("Página " + page);
            previous.setEnabled(page > 1);
            next.setEnabled(hasMore);
            status.setText(resultRows.size() + " fila(s) en esta página."
                    + (hasMore ? " Hay más resultados." : ""));
        });
    }

    private JTextField findParameterField(String name) {
        for (Component component : parameterFields.getComponents()) {
            if (component instanceof JTextField field && name.equals(field.getName())) {
                return field;
            }
        }
        throw new IllegalStateException("No se encontró el editor del parámetro " + name + ".");
    }

    private QueryItem selectedQuery() {
        return (QueryItem) querySelector.getSelectedItem();
    }

    private static String escape(String text) {
        return text.replace("&", "&amp;").replace("<", "&lt;").replace(">", "&gt;");
    }

    private record QueryItem(String id, String name, String description,
                             int maxRows, ArrayNode parameters) {
        @Override
        public String toString() {
            return name;
        }
    }

    private record QueryColumn(String key, String label, String type) {
    }

    private static final class QueryTableModel extends AbstractTableModel {
        private List<QueryColumn> columns = List.of();
        private List<JsonNode> rows = List.of();

        void setResult(List<QueryColumn> columns, List<JsonNode> rows) {
            this.columns = List.copyOf(columns);
            this.rows = List.copyOf(rows);
            fireTableStructureChanged();
        }

        @Override
        public int getRowCount() {
            return rows.size();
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
            String type = columns.get(columnIndex).type();
            return "INTEGER".equals(type) || "DECIMAL".equals(type)
                    ? BigDecimal.class : String.class;
        }

        @Override
        public Object getValueAt(int rowIndex, int columnIndex) {
            JsonNode value = rows.get(rowIndex).get(columnIndex);
            if (value == null || value.isNull()) {
                return "INTEGER".equals(columns.get(columnIndex).type())
                        || "DECIMAL".equals(columns.get(columnIndex).type()) ? null : "";
            }
            String type = columns.get(columnIndex).type();
            return "INTEGER".equals(type) || "DECIMAL".equals(type)
                    ? new BigDecimal(value.asText()) : value.asText();
        }

        @Override
        public boolean isCellEditable(int row, int column) {
            return false;
        }
    }
}
