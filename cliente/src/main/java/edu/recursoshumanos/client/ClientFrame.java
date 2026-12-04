package edu.recursoshumanos.client;

import com.fasterxml.jackson.databind.node.JsonNodeFactory;
import com.fasterxml.jackson.databind.node.ObjectNode;
import edu.recursoshumanos.protocol.Response;
import java.awt.BorderLayout;
import java.awt.CardLayout;
import java.awt.Color;
import java.awt.Dimension;
import java.awt.EventQueue;
import java.awt.FlowLayout;
import java.awt.Font;
import java.awt.Graphics;
import java.awt.Insets;
import java.awt.event.WindowAdapter;
import java.awt.event.WindowEvent;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.function.Consumer;
import java.util.logging.Level;
import java.util.logging.Logger;
import javax.swing.BorderFactory;
import javax.swing.Box;
import javax.swing.BoxLayout;
import javax.swing.JButton;
import javax.swing.JComponent;
import javax.swing.JFrame;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JTextField;
import javax.swing.Timer;
import javax.swing.WindowConstants;
import javax.swing.border.EmptyBorder;

public final class ClientFrame extends JFrame implements ClientRequest {
    private static final Logger LOGGER = Logger.getLogger(ClientFrame.class.getName());
    private static final JsonNodeFactory JSON = JsonNodeFactory.instance;
    private static final String HOME_CARD = "Inicio";
    private static final String CONFIG_CARD = "Configuración";
    private static final int HEARTBEAT_MILLIS = 10_000;

    private final ExecutorService networkExecutor = Executors.newSingleThreadExecutor(task -> {
        Thread thread = new Thread(task, "rh-client-network");
        thread.setDaemon(true);
        return thread;
    });
    private JPanel headerPanel;
    private JPanel navigationPanel;
    private JPanel contentPanel;
    private JPanel footerPanel;
    private final JPanel cards = new JPanel(new CardLayout());
    private final JLabel connectionStatusLabel = new JLabel("Sin conexión");
    private final JLabel operationStatusLabel = new JLabel("Listo");
    private final JButton reconnectButton = new JButton("Conectar");
    private final List<JButton> navigationButtons = new ArrayList<>();
    private final Timer heartbeat;
    private ClientConfig config;
    private SocketClient client;
    private boolean connected;
    private boolean busy;
    private volatile boolean closing;

    public ClientFrame() {
        this(new ClientConfig("127.0.0.1", 5050), false);
    }

    ClientFrame(ClientConfig config) {
        this(config, true);
    }

    private ClientFrame(ClientConfig initialConfig, boolean connectOnStartup) {
        config = initialConfig;
        initComponents();
        buildHeader();
        buildNavigation();
        buildCards();
        buildFooter();

        reconnectButton.addActionListener(event -> connectToServer());
        heartbeat = new Timer(HEARTBEAT_MILLIS, event -> {
            if (connected && !busy && !closing) {
                send("PING", JSON.objectNode(), response -> {
                    if (response.success()) {
                        setConnectionState(true, "Servidor conectado: "
                                + config.host() + ":" + config.port());
                    } else {
                        setConnectionState(false, "Servidor desconectado");
                    }
                });
            }
        });
        heartbeat.setInitialDelay(HEARTBEAT_MILLIS);
        heartbeat.start();
        addWindowListener(new WindowAdapter() {
            @Override
            public void windowClosing(WindowEvent event) {
                closeWindow();
            }
        });
        setMinimumSize(new Dimension(1024, 700));
        setSize(1280, 820);
        setLocationRelativeTo(null);
        if (connectOnStartup) {
            connectToServer();
        } else {
            setConnectionState(false, "Vista previa — sin conexión");
        }
    }

    static JsonNodeFactory json() {
        return JSON;
    }

    private void initComponents() {
        headerPanel = new JPanel(new BorderLayout(12, 0));
        navigationPanel = new JPanel();
        contentPanel = new JPanel(new BorderLayout());
        footerPanel = new JPanel(new BorderLayout(10, 0));
        setTitle("Recursos Humanos — Cliente TCP");
        setDefaultCloseOperation(WindowConstants.DO_NOTHING_ON_CLOSE);
        setLayout(new BorderLayout());
        headerPanel.setLayout(new BorderLayout(12, 0));
        navigationPanel.setLayout(new BoxLayout(navigationPanel, BoxLayout.Y_AXIS));
        contentPanel.setLayout(new BorderLayout());
        footerPanel.setLayout(new BorderLayout(10, 0));
        getRootPane().setBorder(new EmptyBorder(0, 0, 0, 0));
        add(headerPanel, BorderLayout.NORTH);
        add(navigationPanel, BorderLayout.WEST);
        add(contentPanel, BorderLayout.CENTER);
        add(footerPanel, BorderLayout.SOUTH);
    }

    private void buildHeader() {
        JPanel titles = new JPanel();
        titles.setLayout(new BoxLayout(titles, BoxLayout.Y_AXIS));
        JLabel title = new JLabel("RECURSOS HUMANOS");
        title.setFont(title.getFont().deriveFont(Font.BOLD, 18f));
        JLabel subtitle = new JLabel("Gestión conectada al servidor TCP");
        subtitle.setForeground(new Color(90, 100, 110));
        titles.add(title);
        titles.add(Box.createVerticalStrut(3));
        titles.add(subtitle);
        JPanel right = new JPanel(new FlowLayout(FlowLayout.TRAILING, 8, 0));
        right.add(reconnectButton);
        headerPanel.add(titles, BorderLayout.WEST);
        headerPanel.add(right, BorderLayout.EAST);
        headerPanel.setBorder(BorderFactory.createCompoundBorder(
                BorderFactory.createMatteBorder(0, 0, 1, 0, new Color(220, 225, 230)),
                new EmptyBorder(12, 18, 12, 18)));
    }

    private void buildNavigation() {
        navigationPanel.setLayout(new BoxLayout(navigationPanel, BoxLayout.Y_AXIS));
        navigationPanel.setPreferredSize(new Dimension(205, 0));
        navigationPanel.setBackground(new Color(245, 247, 249));
        navigationPanel.setBorder(BorderFactory.createCompoundBorder(
                BorderFactory.createMatteBorder(0, 0, 0, 1, new Color(220, 225, 230)),
                new EmptyBorder(14, 10, 14, 10)));
        JLabel label = new JLabel("MÓDULOS");
        label.setFont(label.getFont().deriveFont(Font.BOLD, 11f));
        label.setForeground(new Color(95, 105, 115));
        label.setBorder(new EmptyBorder(2, 8, 9, 0));
        navigationPanel.add(label);
        addNavigationButton(HOME_CARD);
        addNavigationButton("Empleados");
        addNavigationButton("Países");
        addNavigationButton("Ciudades");
        addNavigationButton("Localizaciones");
        addNavigationButton("Departamentos");
        addNavigationButton("Cargos");
        addNavigationButton("Histórico");
        addNavigationButton("Consultas");
        navigationPanel.add(Box.createVerticalGlue());
        addNavigationButton(CONFIG_CARD);
    }

    private void addNavigationButton(String name) {
        JButton button = new JButton(name);
        button.setHorizontalAlignment(JButton.LEFT);
        button.setFocusable(true);
        button.setMaximumSize(new Dimension(Integer.MAX_VALUE, 38));
        button.setMargin(new Insets(7, 10, 7, 8));
        button.setBorderPainted(false);
        button.setBackground(new Color(245, 247, 249));
        button.addActionListener(event -> showCard(name, button));
        navigationPanel.add(button);
        navigationButtons.add(button);
    }

    private void buildCards() {
        cards.add(createHomePanel(), HOME_CARD);
        cards.add(new EmployeePanel(this), "Empleados");
        cards.add(new CountryPanel(this), "Países");
        cards.add(new CityPanel(this), "Ciudades");
        cards.add(new LocationPanel(this), "Localizaciones");
        cards.add(new DepartmentPanel(this), "Departamentos");
        cards.add(new JobPanel(this), "Cargos");
        cards.add(new HistoryPanel(this), "Histórico");
        cards.add(new ConsultasPanel(this), "Consultas");
        cards.add(createConfigurationPanel(), CONFIG_CARD);
        contentPanel.add(cards, BorderLayout.CENTER);
        showCard(HOME_CARD, null);
    }

    private JPanel createHomePanel() {
        JPanel home = new JPanel(new BorderLayout(10, 10));
        JPanel body = new JPanel();
        body.setLayout(new BoxLayout(body, BoxLayout.Y_AXIS));
        JLabel title = new JLabel("Panel de trabajo");
        title.setFont(title.getFont().deriveFont(Font.BOLD, 24f));
        JLabel help = new JLabel("<html>Seleccione un módulo para consultar los datos actuales "
                + "del servidor. Los cambios se confirman en PostgreSQL por medio del servicio TCP; "
                + "el cliente no ejecuta SQL ni mantiene credenciales de base de datos.</html>");
        help.setMaximumSize(new Dimension(720, 90));
        help.setForeground(new Color(65, 75, 85));
        body.add(title);
        body.add(Box.createVerticalStrut(16));
        body.add(help);
        home.add(body, BorderLayout.NORTH);
        home.setBorder(new EmptyBorder(28, 30, 24, 30));
        return home;
    }

    private JPanel createConfigurationPanel() {
        JPanel panel = new JPanel(new BorderLayout(12, 12));
        JPanel form = new JPanel(new java.awt.GridBagLayout());
        java.awt.GridBagConstraints constraints = new java.awt.GridBagConstraints();
        constraints.insets = new Insets(6, 6, 6, 6);
        constraints.anchor = java.awt.GridBagConstraints.LINE_START;
        constraints.gridx = 0;
        constraints.gridy = 0;
        form.add(new JLabel("Host del servidor"), constraints);
        constraints.gridx = 1;
        JTextField host = new JTextField(config.host(), 24);
        form.add(host, constraints);
        constraints.gridx = 0;
        constraints.gridy++;
        form.add(new JLabel("Puerto"), constraints);
        constraints.gridx = 1;
        JTextField port = new JTextField(Integer.toString(config.port()), 8);
        form.add(port, constraints);
        constraints.gridx = 1;
        constraints.gridy++;
        JButton apply = new JButton("Guardar y reconectar");
        apply.addActionListener(event -> {
            String hostValue = host.getText().trim();
            int portValue;
            try {
                portValue = Integer.parseInt(port.getText().trim());
                if (hostValue.isBlank() || portValue < 1 || portValue > 65535) {
                    throw new NumberFormatException();
                }
            } catch (NumberFormatException ex) {
                operationStatusLabel.setText("Host requerido y puerto entre 1 y 65535.");
                return;
            }
            ClientConfig updatedConfig = new ClientConfig(hostValue, portValue);
            try {
                ClientConfig.savePreferences(updatedConfig, java.nio.file.Path.of(
                        System.getProperty("user.home")));
            } catch (IOException ex) {
                operationStatusLabel.setText("No se pudo guardar la preferencia del cliente: "
                        + ex.getMessage());
                return;
            }
            config = updatedConfig;
            connectToServer();
        });
        form.add(apply, constraints);
        String environmentNote = ClientConfig.hasEnvironmentOverride(System.getenv())
                ? "RH_CLIENT_HOST/RH_CLIENT_PORT y RH_CLIENT_CONFIG_FILE pueden prevalecer al "
                        + "reiniciar; la preferencia se usa cuando las fuentes de mayor prioridad "
                        + "no definen el endpoint."
                : "El endpoint se guarda en las preferencias privadas de este usuario.";
        JLabel note = new JLabel("<html>" + environmentNote
                + " No guarda credenciales ni modifica la configuración de PostgreSQL.</html>");
        note.setForeground(new Color(85, 95, 105));
        panel.add(form, BorderLayout.NORTH);
        panel.add(note, BorderLayout.CENTER);
        panel.setBorder(new EmptyBorder(24, 28, 24, 28));
        return panel;
    }

    private void buildFooter() {
        footerPanel.add(operationStatusLabel, BorderLayout.CENTER);
        footerPanel.add(connectionStatusLabel, BorderLayout.EAST);
        footerPanel.setBorder(BorderFactory.createCompoundBorder(
                BorderFactory.createMatteBorder(1, 0, 0, 0, new Color(220, 225, 230)),
                new EmptyBorder(8, 14, 8, 14)));
    }

    private void showCard(String name, JButton selectedButton) {
        ((CardLayout) cards.getLayout()).show(cards, name);
        navigationButtons.forEach(button -> {
            boolean selected = button == selectedButton;
            button.setOpaque(selected);
            button.setBackground(selected ? new Color(220, 232, 245) : new Color(245, 247, 249));
            button.setForeground(selected ? new Color(20, 70, 120) : Color.DARK_GRAY);
        });
        JComponent current = findCard(name);
        if (current instanceof EntityPanel entityPanel) {
            entityPanel.onShow();
        } else if (current instanceof ConsultasPanel consultasPanel) {
            consultasPanel.onShow();
        }
    }

    private JComponent findCard(String name) {
        for (java.awt.Component component : cards.getComponents()) {
            if (name.equals(component.getName())) {
                return (JComponent) component;
            }
        }
        int index = switch (name) {
            case HOME_CARD -> 0;
            case "Empleados" -> 1;
            case "Países" -> 2;
            case "Ciudades" -> 3;
            case "Localizaciones" -> 4;
            case "Departamentos" -> 5;
            case "Cargos" -> 6;
            case "Histórico" -> 7;
            case "Consultas" -> 8;
            case CONFIG_CARD -> 9;
            default -> -1;
        };
        return index >= 0 && index < cards.getComponentCount()
                ? (JComponent) cards.getComponent(index) : null;
    }

    private void connectToServer() {
        if (closing || busy) {
            return;
        }
        busy = true;
        reconnectButton.setEnabled(false);
        setConnectionState(false, "Conectando a " + config.host() + ":" + config.port());
        networkExecutor.execute(() -> {
            closeClient();
            try {
                SocketClient newClient = new SocketClient(config.host(), config.port());
                Response response = newClient.send("PING", JSON.objectNode());
                if (response.success()) {
                    client = newClient;
                } else {
                    newClient.close();
                }
                EventQueue.invokeLater(() -> {
                    busy = false;
                    reconnectButton.setEnabled(!closing);
                    setConnectionState(response.success(),
                            response.success() ? "Servidor conectado: "
                                    + config.host() + ":" + config.port()
                                    : "El servidor rechazó la conexión");
                    operationStatusLabel.setText(response.message());
                });
            } catch (IOException ex) {
                closeClient();
                EventQueue.invokeLater(() -> {
                    busy = false;
                    reconnectButton.setEnabled(!closing);
                    setConnectionState(false, "Servidor desconectado");
                    operationStatusLabel.setText("No se pudo conectar: " + ex.getMessage());
                });
            }
        });
    }

    @Override
    public void send(String operation, ObjectNode payload, Consumer<Response> callback) {
        if (!connected || client == null || busy || closing) {
            String message = closing ? "La ventana se está cerrando."
                    : busy ? "Hay otra solicitud en curso; espere a que termine."
                    : "No hay conexión con el servidor.";
            operationStatusLabel.setText(message);
            callback.accept(Response.error(null, "CLIENT_NOT_READY", message));
            return;
        }
        busy = true;
        reconnectButton.setEnabled(false);
        operationStatusLabel.setText("Procesando " + operation + "…");
        networkExecutor.execute(() -> {
            try {
                Response response = client.send(operation, payload);
                if ("PING".equals(operation) && !response.success()) {
                    closeClient();
                }
                EventQueue.invokeLater(() -> {
                    busy = false;
                    reconnectButton.setEnabled(!closing);
                    if ("PING".equals(operation)) {
                        setConnectionState(response.success(),
                                response.success() ? "Servidor conectado: "
                                        + config.host() + ":" + config.port()
                                        : "Servidor desconectado");
                    }
                    if (!closing) {
                        callback.accept(response);
                    }
                });
            } catch (IOException ex) {
                closeClient();
                Response failure = Response.error(null, "NETWORK_ERROR",
                        "No se confirmó la respuesta. Consulte por ID antes de repetir una escritura.");
                EventQueue.invokeLater(() -> {
                    busy = false;
                    reconnectButton.setEnabled(!closing);
                    setConnectionState(false, "Conexión interrumpida");
                    operationStatusLabel.setText("Error de comunicación: " + ex.getMessage());
                    if (!closing) {
                        callback.accept(failure);
                    }
                });
            }
        });
    }

    private void setConnectionState(boolean isConnected, String label) {
        connected = isConnected;
        connectionStatusLabel.setText(label);
        connectionStatusLabel.setIcon(new StatusIcon(isConnected
                ? new Color(35, 155, 75) : new Color(190, 55, 55)));
        reconnectButton.setEnabled(!busy && !closing);
    }

    private void closeWindow() {
        if (closing) {
            return;
        }
        closing = true;
        heartbeat.stop();
        connected = false;
        reconnectButton.setEnabled(false);
        connectionStatusLabel.setText("Cerrando conexión…");
        networkExecutor.execute(() -> {
            if (client != null) {
                try {
                    client.send("EXIT", JSON.objectNode());
                } catch (IOException ex) {
                    LOGGER.log(Level.FINE, "No se recibió confirmación al cerrar la sesión.", ex);
                }
                closeClient();
            }
            networkExecutor.shutdown();
        });
        dispose();
    }

    private void closeClient() {
        if (client == null) {
            return;
        }
        try {
            client.close();
        } catch (IOException ex) {
            LOGGER.log(Level.WARNING, "No se pudo cerrar completamente la conexión.", ex);
        } finally {
            client = null;
        }
    }

    private static final class StatusIcon implements javax.swing.Icon {
        private final Color color;

        private StatusIcon(Color color) {
            this.color = color;
        }

        @Override
        public void paintIcon(java.awt.Component component, Graphics graphics, int x, int y) {
            graphics.setColor(color);
            graphics.fillOval(x + 2, y + 2, 10, 10);
        }

        @Override
        public int getIconWidth() {
            return 14;
        }

        @Override
        public int getIconHeight() {
            return 14;
        }
    }
}
