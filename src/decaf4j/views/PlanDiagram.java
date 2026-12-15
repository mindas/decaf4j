package decaf4j.views;

import com.google.common.escape.Escaper;
import com.google.common.html.HtmlEscapers;
import decaf4j.database.PlanNode;
import decaf4j.database.PlanNode.Kind;
import decaf4j.database.QueryPlan;
import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Dimension;
import java.awt.Font;
import java.awt.FontMetrics;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.Rectangle;
import java.awt.RenderingHints;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.awt.event.MouseWheelEvent;
import java.awt.geom.Path2D;
import java.awt.geom.RoundRectangle2D;
import java.awt.image.BufferedImage;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.function.Consumer;
import javax.swing.JComponent;
import javax.swing.ToolTipManager;

/**
 * A query plan drawn as MySQL Workbench draws its visual explain: a box per step, the result's step at the top and the
 * tables read at the bottom, each step joined to the steps whose rows it takes by a line as thick as the rows that
 * flow up it, labelled with their count. A box is coloured by what the step does (reading a whole table red, a whole
 * index orange, a range of one yellow, looking rows up by key green, a constant blue, other steps grey) and shows its
 * cost and its share of the statement's cost, with a bar under it as long as that share, so the costliest steps stand
 * out; for a plan that was run, the time it took and the rows it really gave. A click chooses a step; Ctrl and the
 * mouse wheel zoom.
 */
final class PlanDiagram extends JComponent {

    private static final Escaper HTML = HtmlEscapers.htmlEscaper();

    static final int BOX_WIDTH = 210;
    static final int BOX_HEIGHT = 78;
    private static final int GAP_X = 26;
    private static final int GAP_Y = 54;
    private static final int MARGIN = 24;
    private static final int LEGEND_HEIGHT = 26;

    /**
     * A step and where its box is, at zoom 1, with the position in {@link #steps} of the step that takes its rows (-1
     * for the top one). Steps are kept by position, not in a map: plan nodes are values, so two alike would be one key.
     */
    private value record Step(PlanNode node, Rectangle box, int parent) {
    }

    private final List<Step> steps = new ArrayList<>();
    private final QueryPlan plan;
    private final Consumer<PlanNode> chosen;
    private int selected = -1;
    private double zoom = 1;
    private int width;
    private int height;

    PlanDiagram(QueryPlan plan, Consumer<PlanNode> chosen) {
        this.plan = plan;
        this.chosen = chosen;
        var leaves = new int[] {0};
        place(plan.root(), 0, -1, leaves);
        width = MARGIN * 2 + Math.max(1, leaves[0]) * (BOX_WIDTH + GAP_X) - GAP_X;
        var depth = steps.stream().map(Step::box).mapToInt(box -> box.y + box.height).max().orElse(BOX_HEIGHT);
        height = depth + MARGIN;
        setOpaque(true);
        ToolTipManager.sharedInstance().registerComponent(this);
        var mouse = new MouseAdapter() {
            @Override
            public void mousePressed(MouseEvent event) {
                var index = indexAt(event.getX(), event.getY());
                if (index >= 0) {
                    select(index);
                }
                requestFocusInWindow();
            }

            @Override
            public void mouseWheelMoved(MouseWheelEvent event) {
                if (event.isControlDown() || event.isMetaDown()) {
                    setZoom(zoom * ((event.getWheelRotation() < 0) ? 1.1 : 1 / 1.1));
                } else {
                    getParent().dispatchEvent(event);
                }
            }
        };
        addMouseListener(mouse);
        addMouseWheelListener(mouse);
        putClientProperty(FontZoom.ZOOMS_ITSELF, true);
        setFocusable(true);
    }

    /**
     * Lays out a step and those under it, the leaves left to right in the order the plan gives them and each step
     * centred over its children; gives the step's box.
     */
    private Rectangle place(PlanNode node, int depth, int parent, int[] leaves) {
        var index = steps.size();
        steps.add(null);
        var y = MARGIN + LEGEND_HEIGHT + depth * (BOX_HEIGHT + GAP_Y);
        Rectangle box;
        if (node.children().isEmpty()) {
            box = new Rectangle(MARGIN + leaves[0] * (BOX_WIDTH + GAP_X), y, BOX_WIDTH, BOX_HEIGHT);
            leaves[0]++;
        } else {
            Rectangle first = null;
            Rectangle last = null;
            for (var child : node.children()) {
                var placed = place(child, depth + 1, index, leaves);
                if (first == null) {
                    first = placed;
                }
                last = placed;
            }
            var centre = (first.x + last.x + BOX_WIDTH) / 2;
            box = new Rectangle(centre - BOX_WIDTH / 2, y, BOX_WIDTH, BOX_HEIGHT);
        }
        steps.set(index, new Step(node, box, parent));
        return box;
    }

    QueryPlan plan() {
        return plan;
    }

    /**
     * The steps in the order they are laid out, the top one first, as the tree view lists them.
     */
    List<PlanNode> nodes() {
        return steps.stream().map(Step::node).toList();
    }

    int selected() {
        return selected;
    }

    /**
     * Chooses the step at a position in {@link #nodes()}.
     */
    void select(int index) {
        if ((index < 0) || (index >= steps.size())) {
            return;
        }
        selected = index;
        repaint();
        scrollRectToVisible(scaled(steps.get(index).box()));
        chosen.accept(steps.get(index).node());
    }

    double zoom() {
        return zoom;
    }

    void setZoom(double newZoom) {
        zoom = Math.max(0.3, Math.min(3, newZoom));
        revalidate();
        repaint();
    }

    /**
     * The zoom at which the whole plan fits in a size.
     */
    double fittingZoom(Dimension size) {
        return Math.min(1.5, Math.min(size.width / (double) width, size.height / (double) height));
    }

    @Override
    public Dimension getPreferredSize() {
        return new Dimension((int) Math.ceil(width * zoom), (int) Math.ceil(height * zoom));
    }

    private Rectangle scaled(Rectangle box) {
        return new Rectangle((int) (box.x * zoom), (int) (box.y * zoom), (int) (box.width * zoom), (int) (box.height * zoom));
    }

    int indexAt(int x, int y) {
        for (var i = 0; i < steps.size(); i++) {
            if (scaled(steps.get(i).box()).contains(x, y)) {
                return i;
            }
        }
        return -1;
    }

    /**
     * Where the box of the step at a position in {@link #nodes()} is drawn, for tests.
     */
    Rectangle boxOf(int index) {
        return scaled(steps.get(index).box());
    }

    @Override
    public String getToolTipText(MouseEvent event) {
        var index = indexAt(event.getX(), event.getY());
        if (index < 0) {
            return null;
        }
        var node = steps.get(index).node();
        var text = new StringBuilder("<html><b>").append(HTML.escape(node.operation())).append("</b>");
        if (!node.object().isEmpty()) {
            text.append("<br>on ").append(HTML.escape(node.object()));
        }
        text.append("<br><i>").append(node.kind().description()).append("</i>");
        if (!Double.isNaN(node.cost())) {
            text.append("<br>Cost ").append(number(node.cost())).append(" with the steps under it");
        }
        if (!Double.isNaN(node.selfCost())) {
            text.append("<br>Its own cost ").append(number(node.selfCost()))
                .append(" (").append(percent(plan.share(node))).append(" of the statement)");
        }
        if (!Double.isNaN(node.rows())) {
            text.append("<br>Estimated rows ").append(number(node.rows()));
        }
        if (node.analyzed()) {
            text.append("<br>Actual: ").append(actual(node));
        }
        return text.append("</html>").toString();
    }

    @Override
    protected void paintComponent(Graphics graphics) {
        var g = (Graphics2D) graphics.create();
        g.setColor(getBackground());
        g.fillRect(0, 0, getWidth(), getHeight());
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        CodeEditor.applyTextHints(g);
        g.scale(zoom, zoom);
        paintLegend(g);
        for (var step : steps) {
            if (step.parent() >= 0) {
                paintEdge(g, step.box(), steps.get(step.parent()).box(), step.node());
            }
        }
        for (var i = 0; i < steps.size(); i++) {
            paintBox(g, steps.get(i).node(), steps.get(i).box(), i == selected);
        }
        g.dispose();
    }

    private void paintLegend(Graphics2D g) {
        var font = getFont().deriveFont(Font.PLAIN, 11f);
        g.setFont(font);
        var metrics = g.getFontMetrics();
        var x = MARGIN;
        var y = MARGIN - 6;
        for (var kind : List.of(Kind.FULL_SCAN, Kind.INDEX_SCAN, Kind.RANGE, Kind.LOOKUP, Kind.UNIQUE_LOOKUP, Kind.CONST)) {
            g.setColor(fill(kind));
            g.fillRoundRect(x, y, 12, 12, 4, 4);
            g.setColor(getForeground());
            var label = legend(kind);
            g.drawString(label, x + 16, y + 10);
            x += 16 + metrics.stringWidth(label) + 14;
        }
    }

    private static String legend(Kind kind) {
        return switch (kind) {
            case FULL_SCAN -> "Full table scan";
            case INDEX_SCAN -> "Full index scan";
            case RANGE -> "Index range";
            case LOOKUP -> "Key lookup";
            case UNIQUE_LOOKUP -> "Unique key lookup";
            case CONST -> "Constant";
            default -> kind.description();
        };
    }

    private void paintEdge(Graphics2D g, Rectangle from, Rectangle to, PlanNode child) {
        var rows = child.rows();
        if (child.analyzed() && !Double.isNaN(child.actualRows())) {
            rows = child.actualRows() * (Double.isNaN(child.loops()) ? 1 : Math.max(1, child.loops()));
        }
        var thickness = Double.isNaN(rows) ? 1f : (float) Math.min(10, 1 + Math.log10(Math.max(1, rows)) * 1.6);
        var startX = from.x + from.width / 2.0;
        var startY = (double) from.y;
        var endX = to.x + to.width / 2.0;
        var endY = to.y + (double) to.height + 6;
        var middleY = startY - (GAP_Y / 2.0);
        var line = new Path2D.Double();
        line.moveTo(startX, startY);
        line.lineTo(startX, middleY);
        line.lineTo(endX, middleY);
        line.lineTo(endX, endY);
        var colour = Theme.hint();
        g.setColor(colour);
        g.setStroke(new BasicStroke(thickness, BasicStroke.CAP_BUTT, BasicStroke.JOIN_ROUND));
        g.draw(line);
        var arrow = new Path2D.Double();
        arrow.moveTo(endX - 5, endY + 1);
        arrow.lineTo(endX, endY - 6);
        arrow.lineTo(endX + 5, endY + 1);
        arrow.closePath();
        g.setStroke(new BasicStroke(1));
        g.fill(arrow);
        if (!Double.isNaN(rows)) {
            g.setFont(getFont().deriveFont(Font.PLAIN, 11f));
            var label = number(rows) + ((rows == 1) ? " row" : " rows");
            g.setColor(getForeground());
            g.drawString(label, (float) startX + thickness / 2 + 4, (float) (startY - 8));
        }
    }

    private void paintBox(Graphics2D g, PlanNode node, Rectangle box, boolean isSelected) {
        var shape = new RoundRectangle2D.Double(box.x, box.y, box.width, box.height, 10, 10);
        g.setColor(fill(node.kind()));
        g.fill(shape);
        g.setStroke(new BasicStroke(isSelected ? 3f : 1f));
        g.setColor(isSelected ? Theme.lookLink() : fill(node.kind()).darker());
        g.draw(shape);
        g.setStroke(new BasicStroke(1));
        var text = new Color(0x1E1E1E);
        var bold = getFont().deriveFont(Font.BOLD, 12f);
        var plain = getFont().deriveFont(Font.PLAIN, 11f);
        g.setFont(bold);
        g.setColor(text);
        var inner = box.width - 16;
        var y = box.y + 17;
        g.drawString(fit(g.getFontMetrics(), node.operation(), inner), box.x + 8, y);
        g.setFont(plain);
        y += 15;
        if (!node.object().isEmpty()) {
            g.drawString(fit(g.getFontMetrics(), node.object(), inner), box.x + 8, y);
        }
        y += 15;
        var figures = new ArrayList<String>();
        if (!Double.isNaN(node.cost())) {
            figures.add("cost " + number(node.cost()));
        }
        var share = plan.share(node);
        if (share > 0) {
            figures.add("own " + percent(share));
        }
        if (!Double.isNaN(node.rows())) {
            figures.add(number(node.rows()) + " rows");
        }
        g.drawString(fit(g.getFontMetrics(), String.join(" · ", figures), inner), box.x + 8, y);
        y += 14;
        if (node.analyzed()) {
            g.drawString(fit(g.getFontMetrics(), actual(node), inner), box.x + 8, y);
        }
        // The share of the statement's cost that is the step's own, as a bar along the box's bottom.
        var barWidth = (int) Math.round((box.width - 2) * share);
        if (barWidth > 0) {
            g.setColor(heat(share));
            g.fillRect(box.x + 1, box.y + box.height - 6, barWidth, 5);
        }
    }

    /**
     * What a step that was run took: its time, and the rows it gave over its loops.
     */
    static String actual(PlanNode node) {
        var parts = new ArrayList<String>();
        if (!Double.isNaN(node.actualTime())) {
            parts.add(String.format(Locale.ROOT, "%.3f ms", node.actualTime()));
        }
        if (!Double.isNaN(node.actualRows())) {
            var loops = Double.isNaN(node.loops()) ? 1 : node.loops();
            parts.add(number(node.actualRows()) + " rows" + ((loops > 1) ? " × " + number(loops) + " loops" : ""));
        }
        return String.join(" · ", parts);
    }

    /**
     * The colour of a kind of step, as MySQL Workbench colours them.
     */
    static Color fill(Kind kind) {
        return switch (kind) {
            case FULL_SCAN -> new Color(0xE57373);
            case INDEX_SCAN -> new Color(0xF4A460);
            case RANGE -> new Color(0xF6D365);
            case LOOKUP -> new Color(0x9CCC65);
            case UNIQUE_LOOKUP -> new Color(0x66BB6A);
            case CONST -> new Color(0x64B5F6);
            case QUERY -> new Color(0xB39DDB);
            case CHANGE -> new Color(0xF48FB1);
            case JOIN, SORT, AGGREGATE, MATERIALIZE, UNION, SUBQUERY, LIMIT, OTHER -> new Color(0xCFD8DC);
        };
    }

    /**
     * From yellow for a small share of the cost to deep red for all of it.
     */
    static Color heat(double share) {
        var t = Math.max(0, Math.min(1, share));
        return new Color(0.95f, (float) (0.8 * (1 - t)), 0.1f);
    }

    static String number(double value) {
        if (Double.isNaN(value)) {
            return "?";
        }
        if (value == Math.rint(value) && Math.abs(value) < 1e12) {
            return String.format(Locale.ROOT, "%,d", (long) value);
        }
        if (Math.abs(value) >= 100) {
            return String.format(Locale.ROOT, "%,.0f", value);
        }
        if (Math.abs(value) >= 0.01) {
            return String.format(Locale.ROOT, "%.2f", value);
        }
        return String.format(Locale.ROOT, "%.2g", value);
    }

    static String percent(double share) {
        return (share < 0.01) ? "<1%" : Math.round(share * 100) + "%";
    }

    private static String fit(FontMetrics metrics, String text, int room) {
        if (metrics.stringWidth(text) <= room) {
            return text;
        }
        var end = text.length();
        while ((end > 0) && (metrics.stringWidth(text.substring(0, end) + "…") > room)) {
            end--;
        }
        return text.substring(0, end) + "…";
    }

    /**
     * The diagram drawn into an image at zoom 1, to save as PNG.
     */
    BufferedImage image() {
        var image = new BufferedImage(width, height, BufferedImage.TYPE_INT_ARGB);
        var g = image.createGraphics();
        var saved = zoom;
        zoom = 1;
        setSize(width, height);
        paintComponent(g);
        zoom = saved;
        g.dispose();
        revalidate();
        return image;
    }
}
