package edu.recursoshumanos.server;

import java.awt.BorderLayout;
import java.awt.Color;
import java.awt.Dimension;
import java.awt.EventQueue;
import java.awt.FlowLayout;
import java.awt.Font;
import java.awt.Graphics;
import java.awt.GridBagConstraints;
import java.awt.GridBagLayout;
import java.awt.Insets;
import java.awt.event.WindowAdapter;
import java.awt.event.WindowEvent;
import java.io.IOException;
import java.nio.file.Path;
import java.time.ZoneId;
import java.time.format.DateTimeFormatter;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.atomic.AtomicBoolean;
import javax.swing.BorderFactory;
import javax.swing.DefaultListModel;
import javax.swing.JButton;
import javax.swing.JFrame;
import javax.swing.JLabel;
import javax.swing.JList;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JTextField;
import javax.swing.ListSelectionModel;
import javax.swing.WindowConstants;
import javax.swing.border.EmptyBorder;

public final class ServerFrame extends JFrame implements ServerRuntime.Listener {
    private static final int MAX_LOG_ENTRIES = 200;
    private static final DateTimeFormatter LOG_TIME =
            DateTimeFormatter.ofPattern("HH:mm:ss").withZone(ZoneId.systemDefault());

    private final ServerRuntime runtime;
    private final ServerEndpointSettings endpointSettings;
    private final ExecutorService configurationExecutor = Executors.newSingleThreadExecutor(task -> {
        Thread thread = new Thread(task, "rh-server-gui-config");
        thread.setDaemon(true);
        return thread;
    });
    private final AtomicBoolean cancelStartup = new AtomicBoolean();
    private final JTextField hostField = new JTextField(18);
    private final JTextField portField = new JTextField(7);
    private final JLabel tcpStatus = new JLabel("Detenido");
    private final JLabel databaseStatus = new JLabel("No verificada");
    private final JLabel metrics = new JLabel("Conexiones TCP abiertas: 0 | Solicitudes: 0 | Fallidas: 0");
    private final JLabel message = new JLabel("Configure el endpoint y presione Iniciar.");
    private final JButton saveButton = new JButton("Guardar endpoint");
    private final JButton startButton = new JButton("Iniciar");
    private final JButton stopButton = new JButton("Detener");
    private final DefaultListModel<String> eventModel = new DefaultListModel<>();
    private boolean configuring;
    private boolean loadingServerConfig;
    private volatile boolean closing;

    public ServerFrame() throws IOException {
        this(ServerEndpointSettings.load());
    }

    private ServerFrame(ServerEndpointSettings settings) {
        super("Servidor de Recursos Humanos");
        endpointSettings = settings;
        runtime = ServerRuntime.production(this);
        initialize();
    }

    private void initialize() {
        setDefaultCloseOperation(WindowConstants.DO_NOTHING_ON_CLOSE);
        setMinimumSize(new Dimension(820, 570));
        setSize(980, 680);
        setLocationRelativeTo(null);

        JPanel root = new JPanel(new BorderLayout(12, 12));
        root.setBorder(new EmptyBorder(16, 18, 14, 18));
        root.add(createHeader(), BorderLayout.NORTH);
        root.add(createEventPanel(), BorderLayout.CENTER);
        root.add(createFooter(), BorderLayout.SOUTH);
        setContentPane(root);

        hostField.setText(endpointSettings.host());
        portField.setText(Integer.toString(endpointSettings.port()));
        hostField.setEnabled(!ServerEndpointSettings.hasHostEnvironmentOverride(System.getenv()));
        portField.setEnabled(!ServerEndpointSettings.hasPortEnvironmentOverride(System.getenv()));
        saveButton.addActionListener(event -> saveEndpoint());
        startButton.addActionListener(event -> startServer());
        stopButton.addActionListener(event -> stopServer());
        stopButton.setEnabled(false);
        addWindowListener(new WindowAdapter() {
            @Override
            public void windowClosing(WindowEvent event) {
                closeWindow();
            }
        });
        addEvent("GUI del servidor lista; la escucha no inicia automáticamente.");
        updateConfigurationNote();
    }

    @Override
    public void onSnapshot(ServerRuntime.Snapshot snapshot) {
        EventQueue.invokeLater(() -> applySnapshot(snapshot));
    }

    @Override
    public void onEvent(String event) {
        EventQueue.invokeLater(() -> addEvent(event));
    }

    private JPanel createHeader() {
        JPanel header = new JPanel(new BorderLayout(10, 10));
        JLabel title = new JLabel("SERVIDOR TCP — RECURSOS HUMANOS");
        title.setFont(title.getFont().deriveFont(Font.BOLD, 20f));
        JLabel subtitle = new JLabel("Control local; la base de datos se valida antes de abrir el puerto.");
        subtitle.setForeground(new Color(80, 90, 100));
        JPanel titles = new JPanel(new BorderLayout(0, 3));
        titles.add(title, BorderLayout.NORTH);
        titles.add(subtitle, BorderLayout.SOUTH);
        header.add(titles, BorderLayout.NORTH);

        JPanel settings = new JPanel(new GridBagLayout());
        settings.setBorder(BorderFactory.createTitledBorder("IP de escucha y puerto TCP"));
        GridBagConstraints constraints = new GridBagConstraints();
        constraints.insets = new Insets(5, 6, 5, 6);
        constraints.anchor = GridBagConstraints.LINE_START;
        constraints.gridx = 0;
        constraints.gridy = 0;
        settings.add(new JLabel("IP / host"), constraints);
        constraints.gridx = 1;
        settings.add(hostField, constraints);
        constraints.gridx = 2;
        settings.add(new JLabel("Puerto"), constraints);
        constraints.gridx = 3;
        settings.add(portField, constraints);
        constraints.gridx = 4;
        settings.add(saveButton, constraints);
        constraints.gridx = 5;
        settings.add(startButton, constraints);
        constraints.gridx = 6;
        settings.add(stopButton, constraints);

        constraints.gridx = 0;
        constraints.gridy = 1;
        constraints.gridwidth = 7;
        constraints.fill = GridBagConstraints.HORIZONTAL;
        JLabel note = new JLabel(configurationPrecedence());
        note.setForeground(new Color(80, 90, 100));
        settings.add(note, constraints);
        header.add(settings, BorderLayout.CENTER);
        return header;
    }

    private JPanel createEventPanel() {
        JPanel panel = new JPanel(new BorderLayout(8, 8));
        JPanel statusRow = new JPanel(new FlowLayout(FlowLayout.LEADING, 18, 4));
        JLabel tcpLabel = new JLabel("TCP:");
        JLabel databaseLabel = new JLabel("PostgreSQL:");
        tcpStatus.setIcon(new StatusIcon(new Color(130, 130, 130)));
        databaseStatus.setIcon(new StatusIcon(new Color(130, 130, 130)));
        statusRow.add(tcpLabel);
        statusRow.add(tcpStatus);
        statusRow.add(databaseLabel);
        statusRow.add(databaseStatus);
        panel.add(statusRow, BorderLayout.NORTH);

        JList<String> events = new JList<>(eventModel);
        events.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
        events.setFocusable(false);
        events.setFont(new Font(Font.MONOSPACED, Font.PLAIN, 12));
        JScrollPane scroll = new JScrollPane(events);
        scroll.setBorder(BorderFactory.createTitledBorder("Eventos técnicos (sin payload ni datos personales)"));
        panel.add(scroll, BorderLayout.CENTER);
        return panel;
    }

    private JPanel createFooter() {
        JPanel footer = new JPanel(new BorderLayout(8, 4));
        message.setForeground(new Color(55, 65, 75));
        footer.add(message, BorderLayout.NORTH);
        footer.add(metrics, BorderLayout.EAST);
        return footer;
    }

    private void saveEndpoint() {
        String host = hostField.getText().trim();
        int port = parsePort();
        if (port < 0 || configuring || runtime.state() == ServerRuntime.State.RUNNING
                || runtime.state() == ServerRuntime.State.STARTING
                || runtime.state() == ServerRuntime.State.STOPPING) {
            return;
        }
        configuring = true;
        updateControls(runtime.snapshot());
        configurationExecutor.execute(() -> {
            try {
                ServerEndpointSettings.validateLoopback(host);
                ServerEndpointSettings.savePreferences(host, port, Path.of(System.getProperty("user.home")));
                EventQueue.invokeLater(() -> {
                    configuring = false;
                    message.setText("Endpoint guardado en las preferencias locales del usuario.");
                    addEvent("Preferencia de endpoint guardada.");
                    updateControls(runtime.snapshot());
                });
            } catch (IOException | IllegalArgumentException ex) {
                EventQueue.invokeLater(() -> showConfigurationError(
                        "No se pudo guardar el endpoint: " + ex.getMessage()));
            } finally {
                if (closing) {
                    EventQueue.invokeLater(this::disposeWindow);
                }
            }
        });
    }

    private void startServer() {
        String host = hostField.getText().trim();
        int port = parsePort();
        if (port < 0 || configuring || closing) {
            return;
        }
        configuring = true;
        loadingServerConfig = true;
        cancelStartup.set(false);
        message.setText("Validando endpoint y cargando configuración privada…");
        updateControls(runtime.snapshot());
        configurationExecutor.execute(() -> {
            try {
                ServerEndpointSettings.validateLoopback(host);
                ServerConfig config = ServerConfig.load().withEndpoint(host, port);
                if (cancelStartup.get()) {
                    EventQueue.invokeLater(() -> {
                        configuring = false;
                        loadingServerConfig = false;
                        if (closing) {
                            disposeWindow();
                        } else {
                            message.setText("Inicio cancelado.");
                            updateControls(runtime.snapshot());
                        }
                    });
                    return;
                }
                EventQueue.invokeLater(() -> {
                    configuring = false;
                    loadingServerConfig = false;
                    if (!closing) {
                        runtime.start(config);
                        updateControls(runtime.snapshot());
                    } else {
                        disposeWindow();
                    }
                });
            } catch (IOException | IllegalArgumentException | IllegalStateException ex) {
                EventQueue.invokeLater(() -> {
                    loadingServerConfig = false;
                    showConfigurationError("No se pudo iniciar: " + ex.getMessage());
                });
            } finally {
                if (cancelStartup.get()) {
                    EventQueue.invokeLater(() -> {
                        configuring = false;
                        loadingServerConfig = false;
                        if (closing) {
                            disposeWindow();
                        } else {
                            updateControls(runtime.snapshot());
                        }
                    });
                }
            }
        });
    }

    private void stopServer() {
        if (configuring) {
            if (loadingServerConfig) {
                cancelStartup.set(true);
                message.setText("Cancelando la carga de configuración…");
                stopButton.setEnabled(false);
            }
            return;
        }
        runtime.stop();
    }

    private int parsePort() {
        try {
            int port = Integer.parseInt(portField.getText().trim());
            if (port < 1 || port > 65535) {
                throw new NumberFormatException();
            }
            return port;
        } catch (NumberFormatException ex) {
            message.setText("El puerto debe ser un entero entre 1 y 65535.");
            return -1;
        }
    }

    private void applySnapshot(ServerRuntime.Snapshot snapshot) {
        tcpStatus.setText(snapshot.state().name());
        tcpStatus.setIcon(new StatusIcon(switch (snapshot.state()) {
            case RUNNING -> new Color(35, 155, 75);
            case STARTING, STOPPING -> new Color(220, 160, 30);
            case ERROR -> new Color(190, 55, 55);
            case STOPPED -> new Color(130, 130, 130);
        }));
        String dbText = switch (snapshot.databaseStatus()) {
            case NOT_CHECKED -> "No verificada";
            case CHECKING -> "Verificando…";
            case AVAILABLE -> "Disponible ("
                    + LOG_TIME.format(snapshot.databaseCheckedAt()) + ")";
            case UNAVAILABLE -> "No disponible ("
                    + LOG_TIME.format(snapshot.databaseCheckedAt()) + ")";
        };
        databaseStatus.setText(dbText);
        databaseStatus.setIcon(new StatusIcon(switch (snapshot.databaseStatus()) {
            case AVAILABLE -> new Color(35, 155, 75);
            case CHECKING -> new Color(220, 160, 30);
            case UNAVAILABLE -> new Color(190, 55, 55);
            case NOT_CHECKED -> new Color(130, 130, 130);
        }));
        metrics.setText("Conexiones TCP abiertas: " + snapshot.activeConnections()
                + " | Solicitudes: " + snapshot.requests() + " | Fallidas: " + snapshot.failures());
        updateControls(snapshot);
        if (closing && !configuring
                && (snapshot.state() == ServerRuntime.State.STOPPED
                || snapshot.state() == ServerRuntime.State.ERROR)) {
            disposeWindow();
        }
    }

    private void updateControls(ServerRuntime.Snapshot snapshot) {
        boolean stopped = snapshot.state() == ServerRuntime.State.STOPPED
                || snapshot.state() == ServerRuntime.State.ERROR;
        boolean canEdit = stopped && !configuring && !closing;
        saveButton.setEnabled(canEdit);
        startButton.setEnabled(canEdit);
        hostField.setEnabled(canEdit
                && !ServerEndpointSettings.hasHostEnvironmentOverride(System.getenv()));
        portField.setEnabled(canEdit
                && !ServerEndpointSettings.hasPortEnvironmentOverride(System.getenv()));
        stopButton.setEnabled(!closing && (loadingServerConfig
                || snapshot.state() == ServerRuntime.State.RUNNING
                || snapshot.state() == ServerRuntime.State.STARTING));
    }

    private void updateConfigurationNote() {
        addEvent("Precedencia de endpoint: RH_SERVER_HOST/RH_SERVER_PORT > preferencias GUI "
                + "> config/servidor.properties > valores predeterminados.");
        if (ServerEndpointSettings.hasHostEnvironmentOverride(System.getenv())
                || ServerEndpointSettings.hasPortEnvironmentOverride(System.getenv())) {
            message.setText("Las variables RH_SERVER_* prevalecen; sus campos correspondientes están bloqueados.");
        }
    }

    private String configurationPrecedence() {
        return "Variables RH_SERVER_* > preferencias locales de endpoint > servidor.properties > 127.0.0.1:5050.";
    }

    private void showConfigurationError(String text) {
        configuring = false;
        message.setText(text);
        addEvent(text);
        updateControls(runtime.snapshot());
        if (closing) {
            disposeWindow();
        }
    }

    private void closeWindow() {
        closing = true;
        if (configuring) {
            cancelStartup.set(true);
            message.setText("Cerrando después de cancelar la configuración…");
            return;
        }
        if (runtime.state() == ServerRuntime.State.RUNNING
                || runtime.state() == ServerRuntime.State.STARTING
                || runtime.state() == ServerRuntime.State.STOPPING) {
            runtime.stop();
            return;
        }
        disposeWindow();
    }

    private void disposeWindow() {
        if (!isDisplayable()) {
            return;
        }
        configurationExecutor.shutdown();
        dispose();
    }

    private void addEvent(String event) {
        if (!EventQueue.isDispatchThread()) {
            EventQueue.invokeLater(() -> addEvent(event));
            return;
        }
        eventModel.addElement(LOG_TIME.format(java.time.Instant.now()) + "  " + event);
        while (eventModel.size() > MAX_LOG_ENTRIES) {
            eventModel.remove(0);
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
