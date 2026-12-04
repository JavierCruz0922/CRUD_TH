package edu.recursoshumanos.server;

import java.awt.EventQueue;
import java.awt.GraphicsEnvironment;
import java.io.IOException;
import javax.swing.JOptionPane;

public final class ServerGuiMain {
    private ServerGuiMain() {
    }

    public static void main(String[] args) {
        if (GraphicsEnvironment.isHeadless()) {
            System.err.println("La GUI del servidor requiere un entorno gráfico.");
            System.exit(1);
            return;
        }
        EventQueue.invokeLater(() -> {
            try {
                new ServerFrame().setVisible(true);
            } catch (IOException | IllegalArgumentException ex) {
                JOptionPane.showMessageDialog(null,
                        "No se pudo cargar el endpoint del servidor: " + ex.getMessage(),
                        "Configuración del servidor", JOptionPane.ERROR_MESSAGE);
            }
        });
    }
}
