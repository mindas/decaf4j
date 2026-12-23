package decaf4j.views;

import decaf4j.controllers.ProfilerController;
import decaf4j.profile.JavaProcess;
import java.awt.BorderLayout;
import java.awt.FlowLayout;
import java.awt.Window;
import java.util.List;
import java.util.function.Consumer;
import javax.swing.BorderFactory;
import javax.swing.JButton;
import javax.swing.JDialog;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.SwingUtilities;

/**
 * Lets the user choose one of the JVMs they run.
 */
final class ProcessDialog extends JDialog {

    private final ProfilerController profiler;
    private final RowTable<JavaProcess> table = new RowTable<>(List.of(
        new RowTable.Column<>("Process", JavaProcess::pid, 80),
        new RowTable.Column<>("Program", JavaProcess::name, 0),
        new RowTable.Column<>("", process -> process.started() ? "started here" : "", 100)
    ));
    private final JLabel message = new JLabel("Looking for running JVMs…");
    private final JButton choose;
    private final Consumer<JavaProcess> chosen;

    /**
     * @param about   what will be done with the program, said above the list
     * @param action  what the button says
     */
    ProcessDialog(Window owner,
                  ProfilerController profiler,
                  String title,
                  String about,
                  String action,
                  Consumer<JavaProcess> chosen) {
        super(owner, title, ModalityType.MODELESS);
        this.profiler = profiler;
        this.chosen = chosen;
        setDefaultCloseOperation(DISPOSE_ON_CLOSE);
        var heading = new JLabel(about);
        heading.setBorder(BorderFactory.createEmptyBorder(10, 10, 10, 10));
        message.setBorder(BorderFactory.createEmptyBorder(0, 6, 0, 0));
        choose = new JButton(action);
        choose.setEnabled(false);
        choose.addActionListener(_ -> choose(table.selected()));
        table.getSelectionModel().addListSelectionListener(_ -> choose.setEnabled(table.selected() != null));
        table.onActivate(this::choose);
        var cancel = new JButton("Cancel");
        cancel.addActionListener(_ -> dispose());
        var refresh = new JButton("Refresh", Icons.REFRESH);
        refresh.addActionListener(_ -> refresh());
        var buttons = new JPanel(new FlowLayout(FlowLayout.RIGHT));
        buttons.add(refresh);
        buttons.add(cancel);
        buttons.add(choose);
        var bottom = new JPanel(new BorderLayout());
        bottom.add(message, BorderLayout.CENTER);
        bottom.add(buttons, BorderLayout.EAST);
        add(heading, BorderLayout.NORTH);
        add(new JScrollPane(table), BorderLayout.CENTER);
        add(bottom, BorderLayout.SOUTH);
        getRootPane().setDefaultButton(choose);
        DiffFrame.bindKey(getRootPane(), "ESCAPE", this::dispose);
        setSize(720, 380);
        setLocationRelativeTo(owner);
        refresh();
    }

    private void refresh() {
        profiler.processes(new ProfilerController.Answer<>() {
            @Override
            public void done(List<JavaProcess> processes) {
                SwingUtilities.invokeLater(() -> {
                    table.setRows(processes);
                    message.setText(processes.isEmpty() ? "No other JVM of yours is running" : "");
                    if ((table.selected() == null) && !processes.isEmpty()) {
                        table.setRowSelectionInterval(0, 0);
                    }
                });
            }

            @Override
            public void failed(String problem) {
                SwingUtilities.invokeLater(() -> message.setText(problem));
            }
        });
    }

    RowTable<JavaProcess> table() {
        return table;
    }

    void choose(JavaProcess process) {
        if (process != null) {
            dispose();
            chosen.accept(process);
        }
    }
}
