package decaf4j.views;

import decaf4j.controllers.ProfilerController;
import decaf4j.flight.RecordingSettings;
import decaf4j.flight.RemoteJvm;
import decaf4j.flight.RemoteRecording;
import decaf4j.flight.Server;
import decaf4j.flight.Servers;
import java.awt.BorderLayout;
import java.awt.FlowLayout;
import java.awt.GridBagConstraints;
import java.awt.GridBagLayout;
import java.awt.Insets;
import java.awt.Window;
import java.time.Duration;
import java.util.List;
import java.util.function.Consumer;
import javax.swing.BorderFactory;
import javax.swing.JButton;
import javax.swing.JCheckBox;
import javax.swing.JComboBox;
import javax.swing.JComponent;
import javax.swing.JDialog;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JSpinner;
import javax.swing.JTextField;
import javax.swing.SpinnerNumberModel;
import javax.swing.SwingUtilities;

/**
 * Lets the user choose a server, one of the JVMs that run on it, and how to record it, and starts the recording.
 */
final class RecordDialog extends JDialog {

    private static final int DEFAULT_MINUTES = 30;

    private final ProfilerController profiler;
    private final Consumer<RemoteRecording> recorded;
    private final Servers servers = Servers.load();
    private final JComboBox<String> destination = new JComboBox<>();
    private final JTextField jump = new JTextField();
    private final JCheckBox sudo = new JCheckBox("Use sudo there");
    private final JButton connect = new JButton("Connect");
    private final RowTable<RemoteJvm> table = new RowTable<>(List.of(
        new RowTable.Column<>("Process", RemoteJvm::pid, 80),
        new RowTable.Column<>("Program", RemoteJvm::program, 0),
        new RowTable.Column<>("Container", RemoteJvm::containerLabel, 150),
        new RowTable.Column<>("User", RemoteJvm::user, 100),
        new RowTable.Column<>("", jvm -> (jvm.reach() == RemoteJvm.Reach.NONE) ? "needs sudo" : "", 90)
    ));
    private final JSpinner minutes = new JSpinner(new SpinnerNumberModel(DEFAULT_MINUTES, 1, (int) RemoteRecording.LONGEST.toMinutes(), 5));
    private final JCheckBox allocations = new JCheckBox(
        "Allocations too on Java " + (RecordingSettings.CHEAP_ALLOCATIONS - 1) + " and older"
    );
    private final JButton record = new JButton("Record");
    private final JLabel message = new JLabel(" ");

    /**
     * The server whose JVMs are listed, or null.
     */
    private Server connected;

    /**
     * Whether an answer is waited for.
     */
    private boolean busy;

    RecordDialog(Window owner, ProfilerController profiler, Consumer<RemoteRecording> recorded) {
        super(owner, "Record a Program on a Server", ModalityType.MODELESS);
        this.profiler = profiler;
        this.recorded = recorded;
        setDefaultCloseOperation(DISPOSE_ON_CLOSE);
        destination.setEditable(true);
        destination.addItem("");
        servers.list().forEach(each -> destination.addItem(each.destination()));
        destination.addActionListener(_ -> recall());
        destination.setToolTipText("As ssh takes it: a name of your ~/.ssh/config, user@host, or ssh://user@host:port");
        jump.putClientProperty("JTextField.placeholderText", "Only if your ssh configuration doesn't name it");
        jump.setToolTipText("A host to go through, as ssh -J takes it");
        sudo.setToolTipText("For programs other users run and those in containers. It must work without a password.");
        allocations.setToolTipText("The JVM has no cheap way to sample them before Java " + RecordingSettings.CHEAP_ALLOCATIONS +
            ", so a busy program is slowed more. Newer ones always have them.");
        minutes.setToolTipText("The JVM stops by itself then, even if the connection is lost");
        connect.addActionListener(_ -> connect());
        record.addActionListener(_ -> record());
        table.getSelectionModel().addListSelectionListener(_ -> enableButtons());
        table.onActivate(_ -> record());
        if (!servers.list().isEmpty()) {
            destination.setSelectedIndex(1);
        }
        add(form(), BorderLayout.NORTH);
        add(new JScrollPane(table), BorderLayout.CENTER);
        add(bottom(), BorderLayout.SOUTH);
        getRootPane().setDefaultButton(connect);
        DiffFrame.bindKey(getRootPane(), "ESCAPE", this::dispose);
        setSize(820, 480);
        setLocationRelativeTo(owner);
        enableButtons();
    }

    private JComponent form() {
        var form = new JPanel(new GridBagLayout());
        form.setBorder(BorderFactory.createEmptyBorder(10, 10, 6, 10));
        var about = new JLabel("""
            <html>The program's own JVM records where its time goes, which slows it by about 1 %. Nothing is
            installed on the server, and the program goes on running. Leave Server blank for this computer.</html>""");
        var at = new GridBagConstraints();
        at.insets = new Insets(3, 3, 6, 3);
        at.fill = GridBagConstraints.HORIZONTAL;
        at.gridwidth = 3;
        form.add(about, at);
        at.gridwidth = 1;
        at.insets = new Insets(3, 3, 3, 3);
        at.gridy = 1;
        form.add(new JLabel("Server:"), at);
        at.weightx = 1;
        form.add(destination, at);
        at.weightx = 0;
        form.add(connect, at);
        at.gridy = 2;
        form.add(new JLabel("Jump host:"), at);
        form.add(jump, at);
        form.add(sudo, at);
        return form;
    }

    private JComponent bottom() {
        var options = new JPanel(new FlowLayout(FlowLayout.LEFT, 6, 4));
        options.add(new JLabel("Stop after"));
        options.add(minutes);
        options.add(new JLabel("minutes"));
        options.add(allocations);
        var cancel = new JButton("Cancel");
        cancel.addActionListener(_ -> dispose());
        var buttons = new JPanel(new FlowLayout(FlowLayout.RIGHT));
        buttons.add(cancel);
        buttons.add(record);
        message.setBorder(BorderFactory.createEmptyBorder(4, 12, 0, 12));
        var bottom = new JPanel(new BorderLayout());
        bottom.add(message, BorderLayout.NORTH);
        bottom.add(options, BorderLayout.WEST);
        bottom.add(buttons, BorderLayout.EAST);
        return bottom;
    }

    /**
     * Fills in how the server chosen was reached before.
     */
    private void recall() {
        for (var each : servers.list()) {
            if (each.destination().equals(destinationText())) {
                jump.setText(each.jump());
                sudo.setSelected(each.sudo());
            }
        }
    }

    private String destinationText() {
        return String.valueOf(destination.getEditor().getItem()).strip();
    }

    /**
     * Fills in the form, as the user would.
     */
    void enter(Server server) {
        destination.setSelectedItem(server.destination());
        jump.setText(server.jump());
        sudo.setSelected(server.sudo());
    }

    void connect() {
        if (busy) {
            return;
        }
        var server = new Server(destinationText(), jump.getText(), sudo.isSelected());
        connected = null;
        table.setRows(List.of());
        waitFor("Looking for JVMs on " + server.name() + "…");
        profiler.jvms(server, new ProfilerController.Answer<>() {
            @Override
            public void done(List<RemoteJvm> jvms) {
                SwingUtilities.invokeLater(() -> {
                    connected = server;
                    table.setRows(jvms);
                    if (!jvms.isEmpty()) {
                        table.setRowSelectionInterval(0, 0);
                    }
                    getRootPane().setDefaultButton(record);
                    ready(jvms.isEmpty() ? "No JVM runs on " + server.name() : " ");
                });
            }

            @Override
            public void failed(String problem) {
                SwingUtilities.invokeLater(() -> ready(problem));
            }
        });
    }

    void record() {
        var jvm = table.selected();
        if (busy || (jvm == null) || (connected == null) || (jvm.reach() == RemoteJvm.Reach.NONE)) {
            return;
        }
        waitFor("Starting to record " + jvm.shortName() + "…");
        var limit = Duration.ofMinutes((Integer) minutes.getValue());
        profiler.record(connected, jvm, limit, allocations.isSelected(), new ProfilerController.Answer<>() {
            @Override
            public void done(RemoteRecording recording) {
                SwingUtilities.invokeLater(() -> {
                    dispose();
                    recorded.accept(recording);
                });
            }

            @Override
            public void failed(String problem) {
                SwingUtilities.invokeLater(() -> ready(problem));
            }
        });
    }

    private void waitFor(String doing) {
        busy = true;
        message.setText(doing);
        message.setToolTipText(null);
        enableButtons();
    }

    private void ready(String result) {
        busy = false;
        message.setText(result);
        message.setToolTipText(result.isBlank() ? null : result);
        enableButtons();
    }

    private void enableButtons() {
        var jvm = table.selected();
        connect.setEnabled(!busy);
        record.setEnabled(!busy && (jvm != null) && (jvm.reach() != RemoteJvm.Reach.NONE));
    }

    RowTable<RemoteJvm> table() {
        return table;
    }

    String message() {
        return message.getText();
    }
}
