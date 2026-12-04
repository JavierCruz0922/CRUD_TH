package edu.recursoshumanos.client;

import com.fasterxml.jackson.databind.JsonNode;
import com.fasterxml.jackson.databind.node.ObjectNode;
import edu.recursoshumanos.protocol.Response;
import java.awt.BorderLayout;
import java.awt.Component;
import java.awt.FlowLayout;
import java.awt.GridLayout;
import java.awt.Window;
import java.math.BigDecimal;
import java.time.LocalDate;
import java.time.format.DateTimeParseException;
import java.util.LinkedHashMap;
import java.util.Map;
import javax.swing.BorderFactory;
import javax.swing.JButton;
import javax.swing.JDialog;
import javax.swing.JLabel;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JTextField;
import javax.swing.SwingUtilities;

final class RecordEditorDialog extends JDialog {
    private final EntityPanel.EntityDefinition definition;
    private final ClientRequest request;
    private final JsonNode originalRecord;
    private final Runnable afterSave;
    private final JTextField idField = new JTextField(16);
    private final Map<String, JTextField> fields = new LinkedHashMap<>();
    private final JLabel message = new JLabel("Complete los campos requeridos.");
    private final JButton save = new JButton("Guardar");
    private boolean saving;

    RecordEditorDialog(Component parent, EntityPanel.EntityDefinition definition,
                       ClientRequest request, JsonNode originalRecord, Runnable afterSave) {
        super(SwingUtilities.getWindowAncestor(parent),
                originalRecord == null ? "Nuevo — " + definition.title()
                        : "Editar — " + definition.title(),
                ModalityType.APPLICATION_MODAL);
        this.definition = definition;
        this.request = request;
        this.originalRecord = originalRecord;
        this.afterSave = afterSave;
        buildForm();
        setDefaultCloseOperation(DO_NOTHING_ON_CLOSE);
        addWindowListener(new java.awt.event.WindowAdapter() {
            @Override
            public void windowClosing(java.awt.event.WindowEvent event) {
                cancel();
            }
        });
        setSize(650, Math.min(720, 140 + definition.fields().size() * 48));
        setMinimumSize(new java.awt.Dimension(560, 420));
        setLocationRelativeTo(parent);
    }

    static void showDetails(Component parent, String title, JsonNode record) {
        JPanel details = new JPanel(new GridLayout(0, 2, 8, 6));
        record.fields().forEachRemaining(entry -> {
            details.add(new JLabel(displayLabel(entry.getKey()) + ":"));
            JsonNode value = entry.getValue();
            details.add(new JLabel(value == null || value.isNull() ? "—" : value.asText()));
        });
        JOptionPane.showMessageDialog(parent, details, "Detalle — " + title,
                JOptionPane.INFORMATION_MESSAGE);
    }

    private void buildForm() {
        JPanel form = new JPanel(new GridLayout(0, 2, 8, 8));
        form.setBorder(BorderFactory.createEmptyBorder(12, 12, 12, 12));
        form.add(new JLabel("ID (clave primaria)"));
        idField.setEditable(originalRecord == null);
        if (originalRecord != null) {
            idField.setText(originalRecord.path(definition.idKey()).asText());
        }
        form.add(idField);
        for (EntityPanel.FormField field : definition.fields()) {
            JTextField input = new JTextField(24);
            JsonNode original = originalRecord == null ? null : originalRecord.get(field.key());
            if (original != null && !original.isNull()) {
                input.putClientProperty("referenceId", original.asText());
                input.setText(original.asText());
                if (field.referenceOperation() != null) {
                    JsonNode display = originalRecord.get(referenceDisplayField(field.key()));
                    if (display != null && !display.isNull()) {
                        input.setText(original.asText() + " — " + display.asText());
                    }
                }
            }
            fields.put(field.key(), input);
            String label = field.label() + (field.required() ? " *" : "");
            form.add(new JLabel(label));
            if (field.referenceOperation() == null) {
                form.add(input);
            } else {
                input.setEditable(false);
                JPanel relation = new JPanel(new BorderLayout(4, 0));
                relation.add(input, BorderLayout.CENTER);
                JButton choose = new JButton("Seleccionar…");
                choose.addActionListener(event -> chooseReference(field, input));
                relation.add(choose, BorderLayout.EAST);
                if (!field.required()) {
                    JButton clear = new JButton("Limpiar");
                    clear.addActionListener(event -> {
                        input.putClientProperty("referenceId", null);
                        input.setText("");
                    });
                    relation.add(clear, BorderLayout.SOUTH);
                }
                form.add(relation);
            }
        }
        JPanel buttons = new JPanel(new FlowLayout(FlowLayout.TRAILING));
        JButton cancel = new JButton("Cancelar");
        cancel.addActionListener(event -> cancel());
        save.addActionListener(event -> saveRecord());
        buttons.add(cancel);
        buttons.add(save);
        JPanel footer = new JPanel(new BorderLayout());
        footer.add(message, BorderLayout.CENTER);
        footer.add(buttons, BorderLayout.EAST);
        footer.setBorder(BorderFactory.createEmptyBorder(4, 12, 10, 12));
        add(new JScrollPane(form), BorderLayout.CENTER);
        add(footer, BorderLayout.SOUTH);
    }

    private void chooseReference(EntityPanel.FormField field, JTextField input) {
        EntityPickerDialog.Selection selected = EntityPickerDialog.choose(this, request, field.label(),
                field.referenceOperation(), field.referenceId(), field.referenceColumns());
        if (selected != null) {
            input.putClientProperty("referenceId", Integer.toString(selected.id()));
            input.setText(selected.label());
        }
    }

    private void saveRecord() {
        ObjectNode payload;
        try {
            payload = buildPayload();
        } catch (IllegalArgumentException ex) {
            message.setText(ex.getMessage());
            return;
        }
        saving = true;
        save.setEnabled(false);
        message.setText("Guardando…");
        String operation = originalRecord == null
                ? definition.insertOperation() : definition.updateOperation();
        request.send(operation, payload, response -> {
            saving = false;
            save.setEnabled(true);
            message.setText(response.message());
            if (response.success()) {
                afterSave.run();
                dispose();
            }
        });
    }

    private ObjectNode buildPayload() {
        ObjectNode payload = ClientFrame.json().objectNode();
        if (originalRecord == null) {
            payload.put(definition.idKey(), positiveId(idField.getText(), "ID"));
        } else {
            payload.put(definition.idKey(), originalRecord.path(definition.idKey()).asInt());
        }
        ObjectNode changes = originalRecord == null ? payload : ClientFrame.json().objectNode();
        for (EntityPanel.FormField field : definition.fields()) {
            String raw = fields.get(field.key()).getText().trim();
            if (field.referenceOperation() != null) {
                Object referenceId = fields.get(field.key()).getClientProperty("referenceId");
                if (referenceId == null) {
                    if (field.required()) {
                        throw new IllegalArgumentException(field.label() + " es obligatorio.");
                    }
                    changes.putNull(field.key());
                } else {
                    changes.put(field.key(), positiveId(referenceId.toString(), field.label()));
                }
                continue;
            }
            if (raw.isEmpty()) {
                if (field.required()) {
                    throw new IllegalArgumentException(field.label() + " es obligatorio.");
                }
                if (originalRecord == null && "comision".equals(field.key())) {
                    changes.put(field.key(), "0");
                } else {
                    changes.putNull(field.key());
                }
                continue;
            }
            if (isDecimalField(field.key())) {
                try {
                    changes.put(field.key(), new BigDecimal(raw).toPlainString());
                } catch (NumberFormatException ex) {
                    throw new IllegalArgumentException(field.label() + " debe ser un importe decimal válido.");
                }
            } else if ("fechaNacimiento".equals(field.key())) {
                try {
                    changes.put(field.key(), LocalDate.parse(raw).toString());
                } catch (DateTimeParseException ex) {
                    throw new IllegalArgumentException("La fecha debe tener el formato AAAA-MM-DD.");
                }
            } else {
                changes.put(field.key(), raw);
            }
        }
        if (originalRecord != null) {
            payload.set("cambios", changes);
        }
        return payload;
    }

    private void cancel() {
        if (saving) {
            return;
        }
        if (hasChanges()) {
            int answer = JOptionPane.showConfirmDialog(this,
                    "Hay cambios sin guardar. ¿Desea cerrar el formulario?",
                    "Descartar cambios", JOptionPane.YES_NO_OPTION, JOptionPane.WARNING_MESSAGE);
            if (answer != JOptionPane.YES_OPTION) {
                return;
            }
        }
        dispose();
    }

    private boolean hasChanges() {
        if (originalRecord == null) {
            if (!idField.getText().isBlank()) {
                return true;
            }
            return fields.values().stream().anyMatch(field -> !field.getText().isBlank());
        }
        for (Map.Entry<String, JTextField> entry : fields.entrySet()) {
            JsonNode original = originalRecord.get(entry.getKey());
            EntityPanel.FormField field = definition.fields().stream()
                    .filter(candidate -> candidate.key().equals(entry.getKey()))
                    .findFirst().orElseThrow();
            if (field.referenceOperation() != null) {
                String originalId = original == null || original.isNull() ? null : original.asText();
                Object currentId = entry.getValue().getClientProperty("referenceId");
                if (!java.util.Objects.equals(originalId, currentId)) {
                    return true;
                }
                continue;
            }
            String oldValue = original == null || original.isNull() ? "" : original.asText();
            if (!oldValue.equals(entry.getValue().getText().trim())) {
                return true;
            }
        }
        return false;
    }

    private static boolean isDecimalField(String field) {
        return "sueldo".equals(field) || "comision".equals(field)
                || "sueldoMinimo".equals(field) || "sueldoMaximo".equals(field);
    }

    private static String referenceDisplayField(String field) {
        return switch (field) {
            case "cargoId" -> "cargo";
            case "departamentoId" -> "departamento";
            case "localizacionId" -> "direccion";
            case "ciudadId" -> "ciudad";
            case "paisId" -> "pais";
            default -> "";
        };
    }

    private static int positiveId(String value, String label) {
        try {
            int id = Integer.parseInt(value.trim());
            if (id > 0) {
                return id;
            }
        } catch (NumberFormatException ex) {
            throw new IllegalArgumentException(label + " debe ser un entero positivo.");
        }
        throw new IllegalArgumentException(label + " debe ser un entero positivo.");
    }

    private static String displayLabel(String key) {
        return switch (key) {
            case "empleadoId" -> "ID empleado";
            case "historicoId" -> "ID histórico";
            case "primerNombre" -> "Primer nombre";
            case "segundoNombre" -> "Segundo nombre";
            case "fechaNacimiento" -> "Fecha de nacimiento";
            case "fechaRetiro" -> "Fecha de retiro";
            case "sueldoMinimo" -> "Sueldo mínimo";
            case "sueldoMaximo" -> "Sueldo máximo";
            case "departamentoId" -> "ID departamento";
            case "localizacionId" -> "ID localización";
            case "ciudadId" -> "ID ciudad";
            case "paisId" -> "ID país";
            default -> key.substring(0, 1).toUpperCase(java.util.Locale.ROOT)
                    + key.substring(1).replaceAll("([a-z])([A-Z])", "$1 $2");
        };
    }
}
