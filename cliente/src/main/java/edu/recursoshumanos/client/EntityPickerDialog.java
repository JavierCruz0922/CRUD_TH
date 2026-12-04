package edu.recursoshumanos.client;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import edu.recursoshumanos.protocol.Response;
import java.awt.BorderLayout;
import java.awt.Component;
import java.awt.FlowLayout;
import java.awt.Window;
import java.util.ArrayList;
import java.util.List;
import javax.swing.JButton;
import javax.swing.JDialog;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JTable;
import javax.swing.JTextField;
import javax.swing.ListSelectionModel;
import javax.swing.table.DefaultTableModel;

final class EntityPickerDialog extends JDialog {
    private final ClientRequest request;
    private final String listOperation;
    private final String idKey;
    private final List<EntityPanel.EntityColumn> columns;
    private final JTextField search = new JTextField(22);
    private final JLabel status = new JLabel("Busque el registro que desea seleccionar.");
    private final JButton previous = new JButton("Anterior");
    private final JButton next = new JButton("Siguiente");
    private final JButton select = new JButton("Seleccionar");
    private final Model model;
    private final JTable table;
    private int page = 1;
    private boolean hasMore;
    private Selection selection;

    static Selection choose(Component parent, ClientRequest request, String title,
                            String listOperation, String idKey,
                            List<EntityPanel.EntityColumn> columns) {
        Window owner = javax.swing.SwingUtilities.getWindowAncestor(parent);
        EntityPickerDialog dialog = new EntityPickerDialog(owner, request, title,
                listOperation, idKey, columns);
        dialog.setVisible(true);
        return dialog.selection;
    }

    private EntityPickerDialog(Window owner, ClientRequest request, String title,
                               String listOperation, String idKey,
                               List<EntityPanel.EntityColumn> columns) {
        super(owner, title, ModalityType.APPLICATION_MODAL);
        this.request = request;
        this.listOperation = listOperation;
        this.idKey = idKey;
        this.columns = List.copyOf(columns);
        model = new Model(columns);
        table = new JTable(model);
        table.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
        table.setAutoCreateRowSorter(true);
        table.setFillsViewportHeight(true);

        JPanel controls = new JPanel(new FlowLayout(FlowLayout.LEADING));
        controls.add(new JLabel("Buscar"));
        controls.add(search);
        JButton searchButton = new JButton("Buscar");
        searchButton.addActionListener(event -> {
            page = 1;
            load();
        });
        controls.add(searchButton);

        JPanel bottom = new JPanel(new BorderLayout());
        JPanel paging = new JPanel(new FlowLayout(FlowLayout.TRAILING));
        JLabel pageLabel = new JLabel("Página 1");
        previous.addActionListener(event -> {
            if (page > 1) {
                page--;
                pageLabel.setText("Página " + page);
                load();
            }
        });
        next.addActionListener(event -> {
            if (hasMore) {
                page++;
                pageLabel.setText("Página " + page);
                load();
            }
        });
        JButton cancel = new JButton("Cancelar");
        cancel.addActionListener(event -> dispose());
        select.setEnabled(false);
        select.addActionListener(event -> selectCurrent());
        paging.add(previous);
        paging.add(pageLabel);
        paging.add(next);
        paging.add(select);
        paging.add(cancel);
        bottom.add(status, BorderLayout.CENTER);
        bottom.add(paging, BorderLayout.EAST);
        bottom.setBorder(javax.swing.BorderFactory.createEmptyBorder(5, 8, 8, 8));

        table.getSelectionModel().addListSelectionListener(event ->
                select.setEnabled(table.getSelectedRow() >= 0));
        table.addMouseListener(new java.awt.event.MouseAdapter() {
            @Override
            public void mouseClicked(java.awt.event.MouseEvent event) {
                if (event.getClickCount() == 2 && table.getSelectedRow() >= 0) {
                    selectCurrent();
                }
            }
        });
        add(controls, BorderLayout.NORTH);
        add(new JScrollPane(table), BorderLayout.CENTER);
        add(bottom, BorderLayout.SOUTH);
        setSize(760, 470);
        setLocationRelativeTo(owner);
        load();
    }

    private void load() {
        ObjectNode payload = ClientFrame.json().objectNode().put("page", page).put("pageSize", 25);
        String filter = search.getText().trim();
        if (!filter.isEmpty()) {
            payload.put("search", filter);
        }
        if ("LIST_EMPLEADOS".equals(listOperation)) {
            payload.put("activo", "S");
        }
        status.setText("Cargando opciones…");
        request.send(listOperation, payload, response -> {
            if (!response.success()) {
                status.setText(response.message());
                return;
            }
            JsonNode data = response.data();
            JsonNode rows = data == null ? null : data.get("rows");
            if (rows == null || !rows.isArray()) {
                status.setText("El servidor devolvió una lista no válida.");
                return;
            }
            List<JsonNode> records = new ArrayList<>();
            rows.forEach(records::add);
            model.setRecords(records);
            page = data.path("page").asInt(page);
            hasMore = data.path("hasMore").asBoolean(false);
            previous.setEnabled(page > 1);
            next.setEnabled(hasMore);
            status.setText(records.size() + " opción(es) en esta página.");
        });
    }

    private void selectCurrent() {
        int selected = table.getSelectedRow();
        if (selected < 0) {
            return;
        }
        JsonNode record = model.recordAt(table.convertRowIndexToModel(selected));
        if (!record.path(idKey).canConvertToInt()) {
            status.setText("El registro no contiene un ID válido.");
            return;
        }
        int id = record.path(idKey).intValue();
        StringBuilder label = new StringBuilder(Integer.toString(id));
        for (int i = 1; i < columns.size(); i++) {
            JsonNode value = record.get(columns.get(i).key());
            if (value != null && !value.isNull() && !value.asText().isBlank()) {
                label.append(" — ").append(value.asText());
            }
        }
        selection = new Selection(id, label.toString());
        dispose();
    }

    record Selection(int id, String label) {
    }

    private static final class Model extends DefaultTableModel {
        private final List<EntityPanel.EntityColumn> columns;
        private List<JsonNode> records = List.of();

        private Model(List<EntityPanel.EntityColumn> columns) {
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
            return records == null ? 0 : records.size();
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
        public Object getValueAt(int row, int column) {
            JsonNode value = records.get(row).get(columns.get(column).key());
            return value == null || value.isNull() ? "" : value.asText();
        }

        @Override
        public boolean isCellEditable(int row, int column) {
            return false;
        }
    }
}
