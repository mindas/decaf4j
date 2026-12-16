package decaf4j.views;

import com.formdev.flatlaf.FlatClientProperties;
import decaf4j.models.Work;
import decaf4j.views.ActivityMonitor.Row;
import decaf4j.views.ActivityMonitor.Snapshot;
import java.awt.BorderLayout;
import java.awt.Component;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import javax.swing.BorderFactory;
import javax.swing.JLabel;
import javax.swing.JMenuItem;
import javax.swing.JPanel;
import javax.swing.JPopupMenu;
import javax.swing.JScrollPane;
import javax.swing.JTable;
import javax.swing.ListSelectionModel;
import javax.swing.SwingConstants;
import javax.swing.table.AbstractTableModel;
import javax.swing.table.DefaultTableCellRenderer;
import javax.swing.table.TableCellRenderer;

/**
 * The Activity Monitor, as IntelliJ IDEA has one: where decaf4j's CPU goes, by kind of work and project, now and since
 * decaf4j started, as {@link ActivityMonitor} reads it. The background work that can be turned off is listed for the
 * window's project even while it uses nothing, with a box that turns it on or off for the project; its menu turns it
 * on or off in every project, or leaves the project as the IDE's settings have it.
 */
final class ActivityMonitorPanel extends JPanel {

    static final int WORK = 0;
    static final int PROJECT = 1;
    static final int NOW = 2;
    static final int TOTAL = 3;
    static final int ON = 4;

    private static final String[] COLUMNS = {"Work", "Project", "CPU now", "CPU in all", "On in this project"};

    /**
     * What the panel asks of its window: the project, and whether each kind of work runs in it and why.
     */
    interface Host {

        /**
         * The window's project's name, or empty when it has none.
         */
        String project();

        /**
         * Whether a kind of work runs in the window's project.
         */
        boolean runs(Work work);

        /**
         * What the project's settings say of a kind of work: on, off, or null to leave it to the IDE's settings.
         */
        Boolean projectChoice(Work work);

        /**
         * Turns a kind of work on or off for the window's project, or, for null, leaves it to the IDE's settings.
         */
        void choose(Work work, Boolean on);

        /**
         * Turns a kind of work on or off in the IDE's settings, for every project that leaves it to them.
         */
        void chooseEverywhere(Work work, boolean on);

        /**
         * Opens the project's settings at its background work.
         */
        void openSettings();
    }

    /**
     * A line of the table: a row the monitor read, and the kind of work it can turn off for the window's project, or
     * null.
     */
    private value record Line(Row row, Work switchable) {
    }

    private final Host host;
    private final JLabel summary = new JLabel(" ");
    private final Model model = new Model();
    private final JTable table = new JTable(model);
    private List<Line> lines = List.of();
    private Snapshot snapshot = Snapshot.EMPTY;

    ActivityMonitorPanel(Host host) {
        super(new BorderLayout());
        this.host = host;
        summary.setBorder(BorderFactory.createEmptyBorder(4, 8, 4, 8));
        var hint = new JLabel(
            "100% is one processor busy all the time. Background work that can be turned off has a box; right-click it to"
                + " turn it off in every project."
        );
        hint.putClientProperty(FlatClientProperties.STYLE_CLASS, "small");
        hint.setBorder(BorderFactory.createEmptyBorder(2, 8, 4, 8));
        table.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
        table.setFillsViewportHeight(true);
        table.getTableHeader().setReorderingAllowed(false);
        var numbers = new DefaultTableCellRenderer();
        numbers.setHorizontalAlignment(SwingConstants.RIGHT);
        table.getColumnModel().getColumn(NOW).setCellRenderer(numbers);
        table.getColumnModel().getColumn(TOTAL).setCellRenderer(numbers);
        table.getColumnModel().getColumn(ON).setCellRenderer(new SwitchRenderer(table.getDefaultRenderer(Boolean.class)));
        table.getColumnModel().getColumn(WORK).setPreferredWidth(360);
        table.getColumnModel().getColumn(PROJECT).setPreferredWidth(160);
        table.getColumnModel().getColumn(NOW).setPreferredWidth(80);
        table.getColumnModel().getColumn(TOTAL).setPreferredWidth(90);
        table.getColumnModel().getColumn(ON).setPreferredWidth(120);
        table.addMouseListener(new MouseAdapter() {
            @Override
            public void mousePressed(MouseEvent event) {
                popup(event);
            }

            @Override
            public void mouseReleased(MouseEvent event) {
                popup(event);
            }
        });
        add(summary, BorderLayout.NORTH);
        add(new JScrollPane(table), BorderLayout.CENTER);
        add(hint, BorderLayout.SOUTH);
    }

    /**
     * Shows what a reading of the monitor said.
     */
    void show(Snapshot fresh) {
        snapshot = fresh;
        summary.setText(summaryText(fresh));
        refill();
    }

    /**
     * Shows again whether each kind of work runs, after the settings changed.
     */
    void switchesChanged() {
        refill();
    }

    /**
     * The menu of a line's work, for tests and the mouse; null for a line whose work cannot be turned off.
     */
    JPopupMenu menuFor(int row) {
        if ((row < 0) || (row >= lines.size()) || (lines.get(row).switchable() == null)) {
            return null;
        }
        var work = lines.get(row).switchable();
        var on = host.runs(work);
        var menu = new JPopupMenu();
        var here = new JMenuItem(on ? "Turn Off for This Project" : "Turn On for This Project");
        here.addActionListener(_ -> host.choose(work, !on));
        menu.add(here);
        var everywhere = new JMenuItem(on ? "Turn Off in Every Project" : "Turn On in Every Project");
        everywhere.addActionListener(_ -> host.chooseEverywhere(work, !on));
        menu.add(everywhere);
        var ide = new JMenuItem("Use the IDE Setting for This Project");
        ide.setEnabled(host.projectChoice(work) != null);
        ide.addActionListener(_ -> host.choose(work, null));
        menu.add(ide);
        menu.addSeparator();
        var settings = new JMenuItem("Background Work Settings…");
        settings.addActionListener(_ -> host.openSettings());
        menu.add(settings);
        return menu;
    }

    JTable table() {
        return table;
    }

    JLabel summary() {
        return summary;
    }

    /**
     * What decaf4j used in all, said in a line.
     */
    static String summaryText(Snapshot snapshot) {
        var own = Math.max(0, snapshot.percent() - snapshot.programs());
        return "decaf4j uses " + percent(snapshot.percent()) + " of a processor: " + percent(own) + " itself, "
            + percent(snapshot.programs()) + " in the programs it started. This computer has " + snapshot.processors()
            + " processors.";
    }

    /**
     * A share of a processor as the panel shows it: {@code 12%}, {@code <1%} for a little, {@code 0%} for none.
     */
    static String percent(double value) {
        if ((value > 0) && (value < 0.5)) {
            return "<1%";
        }
        return Math.round(value) + "%";
    }

    /**
     * CPU time as the panel shows it: {@code 0.4 s} under a minute, then {@code 1:05}, then {@code 1:02:05}.
     */
    static String duration(long nanos) {
        var seconds = nanos / 1_000_000_000L;
        if (seconds < 60) {
            return String.format(Locale.ROOT, "%.1f s", nanos / 1e9);
        }
        if (seconds < 3600) {
            return String.format(Locale.ROOT, "%d:%02d", seconds / 60, seconds % 60);
        }
        return String.format(Locale.ROOT, "%d:%02d:%02d", seconds / 3600, (seconds / 60) % 60, seconds % 60);
    }

    /**
     * Rebuilds the lines from the last reading: its rows, with the window's project's switchable work that used nothing
     * added after them.
     */
    private void refill() {
        var project = host.project();
        var fresh = new ArrayList<Line>();
        var listed = new ArrayList<Work>();
        for (var row : snapshot.rows()) {
            var switchable = switchableHere(row, project);
            if ((switchable != null) && row.detail().isEmpty()) {
                listed.add(switchable);
            }
            fresh.add(new Line(row, switchable));
        }
        if (!project.isEmpty()) {
            for (var work : Work.switchables()) {
                if (!listed.contains(work)) {
                    fresh.add(new Line(new Row(work.key(), project, "", 0, 0), work));
                }
            }
        }
        var selected = table.getSelectedRow();
        var editing = table.isEditing();
        lines = fresh;
        if (!editing) {
            model.fireTableDataChanged();
            if ((selected >= 0) && (selected < lines.size())) {
                table.setRowSelectionInterval(selected, selected);
            }
        }
    }

    /**
     * The kind of work a row's is, when it can be turned off and is the window's project's; null otherwise.
     */
    private static Work switchableHere(Row row, String project) {
        var work = Work.byKey(row.work());
        if ((work == null) || !work.switchable() || project.isEmpty()) {
            return null;
        }
        return row.project().equals(project) ? work : null;
    }

    private void popup(MouseEvent event) {
        if (!event.isPopupTrigger()) {
            return;
        }
        var row = table.rowAtPoint(event.getPoint());
        var menu = menuFor(row);
        if (menu != null) {
            table.setRowSelectionInterval(row, row);
            menu.show(table, event.getX(), event.getY());
        }
    }

    /**
     * The lines, with a box in the last column for work that can be turned off for the window's project.
     */
    private final class Model extends AbstractTableModel {

        @Override
        public int getRowCount() {
            return lines.size();
        }

        @Override
        public int getColumnCount() {
            return COLUMNS.length;
        }

        @Override
        public String getColumnName(int column) {
            return COLUMNS[column];
        }

        @Override
        public Class<?> getColumnClass(int column) {
            return (column == ON) ? Boolean.class : String.class;
        }

        @Override
        public Object getValueAt(int rowIndex, int column) {
            var line = lines.get(rowIndex);
            var row = line.row();
            return switch (column) {
                case WORK -> row.label();
                case PROJECT -> row.project();
                case NOW -> percent(row.percent());
                case TOTAL -> duration(row.total());
                default -> (line.switchable() == null) ? null : host.runs(line.switchable());
            };
        }

        @Override
        public boolean isCellEditable(int rowIndex, int column) {
            return (column == ON) && (lines.get(rowIndex).switchable() != null);
        }

        @Override
        public void setValueAt(Object value, int rowIndex, int column) {
            var work = lines.get(rowIndex).switchable();
            if ((work != null) && (value instanceof Boolean on)) {
                host.choose(work, on);
            }
        }
    }

    /**
     * Draws the box for work that can be turned off, and nothing for the rest.
     */
    private static final class SwitchRenderer implements TableCellRenderer {

        private final TableCellRenderer box;
        private final DefaultTableCellRenderer empty = new DefaultTableCellRenderer();

        SwitchRenderer(TableCellRenderer box) {
            this.box = box;
        }

        @Override
        public Component getTableCellRendererComponent(JTable table,
                                                       Object value,
                                                       boolean selected,
                                                       boolean focused,
                                                       int row,
                                                       int column) {
            if (value == null) {
                return empty.getTableCellRendererComponent(table, "", selected, focused, row, column);
            }
            return box.getTableCellRendererComponent(table, value, selected, focused, row, column);
        }
    }
}
