package edu.recursoshumanos.client;

import java.awt.EventQueue;
import java.io.IOException;
import java.util.logging.Level;
import java.util.logging.Logger;
import javax.swing.JOptionPane;
import javax.swing.UIManager;
import javax.swing.UnsupportedLookAndFeelException;

public final class ClientMain {
    private static final Logger LOGGER = Logger.getLogger(ClientMain.class.getName());

    private ClientMain() {
    }

    public static void main(String[] args) {
        try {
            UIManager.setLookAndFeel(UIManager.getSystemLookAndFeelClassName());
        } catch (ReflectiveOperationException | UnsupportedLookAndFeelException ex) {
            LOGGER.log(Level.WARNING, "No se pudo aplicar el estilo visual del sistema.", ex);
        }

        EventQueue.invokeLater(() -> {
            try {
                new ClientFrame(ClientConfig.load()).setVisible(true);
            } catch (IOException | IllegalArgumentException ex) {
                LOGGER.log(Level.SEVERE, "No se pudo cargar la configuración del cliente.", ex);
                JOptionPane.showMessageDialog(null,
                        "No se pudo cargar la configuración del cliente: " + ex.getMessage(),
                        "Error de configuración", JOptionPane.ERROR_MESSAGE);
            }
        });
    }
}
