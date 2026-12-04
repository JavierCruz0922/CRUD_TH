package edu.recursoshumanos.client;

import java.awt.Component;
import java.awt.Container;
import java.util.List;
import javax.swing.JTable;
import javax.swing.SwingUtilities;
import org.junit.jupiter.api.Test;
import static org.junit.jupiter.api.Assertions.assertEquals;
import static org.junit.jupiter.api.Assertions.assertFalse;
import static org.junit.jupiter.api.Assertions.assertNotNull;

class ClientSwingPanelTest {
    @Test
    void entityAndQueryTablesAreStructuredAndReadOnly() throws Exception {
        SwingUtilities.invokeAndWait(() -> {
            ClientRequest noNetwork = (operation, payload, callback) -> {
            };
            List<Container> entityPanels = List.of(
                    new EmployeePanel(noNetwork),
                    new CountryPanel(noNetwork),
                    new CityPanel(noNetwork),
                    new LocationPanel(noNetwork),
                    new DepartmentPanel(noNetwork),
                    new JobPanel(noNetwork),
                    new HistoryPanel(noNetwork));
            ConsultasPanel queries = new ConsultasPanel(noNetwork);
            JTable queryTable = findTable(queries);

            for (Container panel : entityPanels) {
                JTable entityTable = findTable(panel);
                assertNotNull(entityTable);
                assertFalse(entityTable.getModel().isCellEditable(0, 0));
            }
            JTable employeeTable = findTable(entityPanels.get(0));
            assertEquals(10, employeeTable.getColumnCount());
            assertNotNull(queryTable);
            assertFalse(queryTable.getModel().isCellEditable(0, 0));
        });
    }

    private static JTable findTable(Container container) {
        for (Component component : container.getComponents()) {
            if (component instanceof JTable table) {
                return table;
            }
            if (component instanceof Container child) {
                JTable table = findTable(child);
                if (table != null) {
                    return table;
                }
            }
        }
        return null;
    }
}
