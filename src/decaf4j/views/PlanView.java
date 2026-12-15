package decaf4j.views;

import decaf4j.database.PlanNode;
import decaf4j.database.QueryPlan;
import decaf4j.views.RowTable.Column;
import java.awt.BorderLayout;
import java.awt.FlowLayout;
import java.awt.Toolkit;
import java.awt.datatransfer.StringSelection;
import java.io.File;
import java.io.IOException;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import javax.imageio.ImageIO;
import javax.swing.BorderFactory;
import javax.swing.Icon;
import javax.swing.JButton;
import javax.swing.JFileChooser;
import javax.swing.JLabel;
import javax.swing.JOptionPane;
import javax.swing.JPanel;
import javax.swing.JScrollPane;
import javax.swing.JSplitPane;
import javax.swing.JTabbedPane;
import javax.swing.JTextArea;
import javax.swing.ListSelectionModel;
import javax.swing.SwingUtilities;
import javax.swing.filechooser.FileNameExtensionFilter;

/**
 * A statement's plan: a line saying what it costs in all, how long the server took to plan and run it when it was run,
 * and its costliest steps; then the plan three ways, as a diagram ({@link PlanDiagram}), as an indented table of its
 * steps with their costs and rows, and as the server's own text (JSON, laid out). Choosing a step in the diagram or the
 * table chooses it in the other and lists everything the server said of it at the side.
 */
final class PlanView extends JPanel {

    /**
     * A step in the table: its position in the plan (as {@link PlanDiagram#nodes()} counts), how deep it is, and the
     * step. The position keeps two alike steps apart.
     */
    value record Line(int index, int depth, PlanNode node) {
    }

    private final QueryPlan plan;
    private final PlanDiagram diagram;
    private final RowTable<Line> tree;
    private final JTextArea details = new JTextArea();
    private final JTabbedPane tabs = new JTabbedPane(JTabbedPane.BOTTOM);
    private boolean choosing;

    PlanView(QueryPlan plan) {
        super(new BorderLayout());
        this.plan = plan;
        diagram = new PlanDiagram(plan, node -> {
            showDetails(node);
            syncTree();
        });
        tree = new RowTable<>(columns(plan));
        tree.setSelectionMode(ListSelectionModel.SINGLE_SELECTION);
        tree.setRows(lines(plan.root()));
        Theme.followEditorFont(tree);
        tree.getSelectionModel().addListSelectionListener(event -> {
            if (!event.getValueIsAdjusting() && !choosing && (tree.selected() != null)) {
                choose(tree.selected().index());
            }
        });

        var header = new JLabel(summary(plan));
        header.setBorder(BorderFactory.createEmptyBorder(4, 8, 4, 8));
        header.setToolTipText(costliestTip(plan));

        var bar = new JPanel(new FlowLayout(FlowLayout.LEFT, 4, 2));
        bar.add(button(Icons.ZOOM_OUT, "Zoom out (Ctrl+wheel)", () -> diagram.setZoom(diagram.zoom() / 1.25)));
        bar.add(button(Icons.ZOOM_IN, "Zoom in (Ctrl+wheel)", () -> diagram.setZoom(diagram.zoom() * 1.25)));
        bar.add(button("1:1", "Actual size", () -> diagram.setZoom(1)));
        bar.add(button("Fit", "Fit the whole plan in the window", this::fit));
        bar.add(button("Save PNG…", "Save the diagram as a PNG image", this::savePng));
        bar.add(button("Copy " + (plan.json() ? "JSON" : "Text"), "Copy the server's plan text", () -> copy(plan.raw())));

        var top = new JPanel(new BorderLayout());
        top.add(header, BorderLayout.CENTER);
        top.add(bar, BorderLayout.EAST);

        var diagramScroll = new JScrollPane(diagram);
        diagramScroll.getVerticalScrollBar().setUnitIncrement(16);
        diagramScroll.getHorizontalScrollBar().setUnitIncrement(16);
        diagramScroll.setBorder(BorderFactory.createEmptyBorder());
        tabs.addTab("Diagram", diagramScroll);
        tabs.addTab("Tree", new JScrollPane(tree));
        var raw = new JTextArea(plan.json() ? ValueViewer.pretty(plan.raw(), plan.raw()) : plan.raw());
        raw.setEditable(false);
        Theme.followEditorFont(raw);
        tabs.addTab(plan.json() ? "JSON" : "Text", new JScrollPane(raw));

        details.setEditable(false);
        details.setLineWrap(true);
        details.setWrapStyleWord(true);
        details.setBorder(BorderFactory.createEmptyBorder(6, 8, 6, 8));
        Theme.followEditorFont(details);
        details.setText("Choose a step to see what the server said of it.");
        var split = new JSplitPane(JSplitPane.HORIZONTAL_SPLIT, tabs, new JScrollPane(details));
        split.setResizeWeight(0.78);
        split.setBorder(BorderFactory.createEmptyBorder());

        add(top, BorderLayout.NORTH);
        add(split, BorderLayout.CENTER);
        SwingUtilities.invokeLater(() -> {
            var costliest = plan.costliest(1);
            var nodes = diagram.nodes();
            for (var i = 0; i < nodes.size(); i++) {
                if (!costliest.isEmpty() && nodes.get(i).equals(costliest.getFirst())) {
                    choose(i);
                    return;
                }
            }
        });
    }

    QueryPlan plan() {
        return plan;
    }

    PlanDiagram diagram() {
        return diagram;
    }

    RowTable<Line> tree() {
        return tree;
    }

    String details() {
        return details.getText();
    }

    JTabbedPane tabs() {
        return tabs;
    }

    /**
     * Chooses the step at a position in the plan, in the diagram and the table.
     */
    void choose(int index) {
        diagram.select(index);
    }

    private void syncTree() {
        var index = diagram.selected();
        if ((index < 0) || (index >= tree.getRowCount())) {
            return;
        }
        choosing = true;
        try {
            tree.setRowSelectionInterval(index, index);
            tree.scrollRectToVisible(tree.getCellRect(index, 0, true));
        } finally {
            choosing = false;
        }
    }

    private void fit() {
        var viewport = diagram.getParent().getSize();
        diagram.setZoom(diagram.fittingZoom(viewport));
    }

    private void savePng() {
        var chooser = new JFileChooser();
        chooser.setFileFilter(new FileNameExtensionFilter("PNG images", "png"));
        chooser.setSelectedFile(new File("plan.png"));
        if (chooser.showSaveDialog(this) != JFileChooser.APPROVE_OPTION) {
            return;
        }
        var file = chooser.getSelectedFile();
        if (!file.getName().toLowerCase(Locale.ROOT).endsWith(".png")) {
            file = new File(file.getParentFile(), file.getName() + ".png");
        }
        try {
            ImageIO.write(diagram.image(), "png", file);
        } catch (IOException e) {
            JOptionPane.showMessageDialog(this, "Could not save the image: " + e.getMessage(), "Save PNG", JOptionPane.ERROR_MESSAGE);
        }
    }

    private static void copy(String text) {
        var selection = new StringSelection(text);
        Toolkit.getDefaultToolkit().getSystemClipboard().setContents(selection, selection);
    }

    private static JButton button(String text, String tip, Runnable action) {
        var button = new JButton(text);
        button.setToolTipText(tip);
        button.setFocusable(false);
        button.addActionListener(_ -> action.run());
        return button;
    }

    private static JButton button(Icon icon, String tip, Runnable action) {
        var button = button("", tip, action);
        button.setIcon(icon);
        return button;
    }

    private void showDetails(PlanNode node) {
        details.setText(describe(plan, node));
        details.setCaretPosition(0);
    }

    /**
     * Everything known of a step, as text: what it does, its figures, then the server's own properties of it.
     */
    static String describe(QueryPlan plan, PlanNode node) {
        var text = new StringBuilder(node.operation());
        if (!node.object().isEmpty()) {
            text.append(" on ").append(node.object());
        }
        text.append('\n').append(node.kind().description()).append("\n\n");
        figure(text, "Cost", node.cost());
        figure(text, "Own cost", node.selfCost());
        if (plan.share(node) > 0) {
            text.append("Share of the statement: ").append(PlanDiagram.percent(plan.share(node))).append('\n');
        }
        figure(text, "Estimated rows", node.rows());
        figure(text, "Actual rows", node.actualRows());
        if (!Double.isNaN(node.actualTime())) {
            text.append(String.format(Locale.ROOT, "Actual time: %.3f ms%n", node.actualTime()));
        }
        figure(text, "Loops", node.loops());
        if (!node.properties().isEmpty()) {
            text.append('\n');
            for (var property : node.properties()) {
                text.append(property.name()).append(": ").append(property.value()).append('\n');
            }
        }
        return text.toString().stripTrailing();
    }

    private static void figure(StringBuilder text, String name, double value) {
        if (!Double.isNaN(value)) {
            text.append(name).append(": ").append(PlanDiagram.number(value)).append('\n');
        }
    }

    /**
     * The line over the plan: what kind of plan it is, its total cost, the server's timings, and its costliest step.
     */
    static String summary(QueryPlan plan) {
        var parts = new ArrayList<String>();
        parts.add(plan.analyzed() ? "EXPLAIN ANALYZE" : "EXPLAIN");
        if (!Double.isNaN(plan.totalCost())) {
            parts.add("total cost " + PlanDiagram.number(plan.totalCost()));
        }
        if (!Double.isNaN(plan.planningTime())) {
            parts.add(String.format(Locale.ROOT, "planning %.3f ms", plan.planningTime()));
        }
        if (!Double.isNaN(plan.executionTime())) {
            parts.add(String.format(Locale.ROOT, "execution %.3f ms", plan.executionTime()));
        }
        var costliest = plan.costliest(1);
        if (!costliest.isEmpty()) {
            var node = costliest.getFirst();
            var name = node.object().isEmpty() ? node.operation() : node.operation() + " on " + node.object();
            parts.add("costliest: " + name + " (" + PlanDiagram.percent(plan.share(node)) + ")");
        }
        return String.join("  ·  ", parts);
    }

    private static String costliestTip(QueryPlan plan) {
        var costliest = plan.costliest(5);
        if (costliest.isEmpty()) {
            return null;
        }
        var text = new StringBuilder("<html><b>Costliest steps</b>");
        for (var node : costliest) {
            text.append("<br>").append(PlanDiagram.percent(plan.share(node))).append("  ")
                .append(node.operation().replace("<", "&lt;"));
            if (!node.object().isEmpty()) {
                text.append(" on ").append(node.object().replace("<", "&lt;"));
            }
        }
        return text.append("</html>").toString();
    }

    /**
     * The plan's steps in the order the diagram lays them out: each step, then the steps under it.
     */
    static List<Line> lines(PlanNode root) {
        var lines = new ArrayList<Line>();
        addLines(root, 0, lines);
        return lines;
    }

    private static void addLines(PlanNode node, int depth, List<Line> lines) {
        lines.add(new Line(lines.size(), depth, node));
        for (var child : node.children()) {
            addLines(child, depth + 1, lines);
        }
    }

    private static List<Column<Line>> columns(QueryPlan plan) {
        var columns = new ArrayList<Column<Line>>();
        columns.add(new Column<>("Step", line -> "    ".repeat(line.depth()) + line.node().operation(), 0));
        columns.add(new Column<>("On", line -> line.node().object(), 160));
        columns.add(new Column<>("Cost", line -> PlanDiagram.number(line.node().cost()), 80));
        columns.add(new Column<>("Own", line -> PlanDiagram.number(line.node().selfCost()), 80));
        columns.add(new Column<>("Share", line -> PlanDiagram.percent(plan.share(line.node())), 60));
        columns.add(new Column<>("Rows", line -> PlanDiagram.number(line.node().rows()), 80));
        if (plan.analyzed()) {
            columns.add(new Column<>("Actual rows", line -> PlanDiagram.number(line.node().actualRows()), 90));
            columns.add(new Column<>("Time ms", line -> PlanDiagram.number(line.node().actualTime()), 80));
            columns.add(new Column<>("Loops", line -> PlanDiagram.number(line.node().loops()), 60));
        }
        return columns;
    }
}
