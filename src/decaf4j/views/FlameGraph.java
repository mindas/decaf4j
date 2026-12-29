package decaf4j.views;

import decaf4j.flight.CallTree;
import decaf4j.flight.Hotspots;
import decaf4j.profile.StackLine;
import java.awt.Color;
import java.awt.Dimension;
import java.awt.Graphics;
import java.awt.Rectangle;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.util.ArrayList;
import java.util.List;
import java.util.Locale;
import java.util.function.Consumer;
import java.util.function.LongFunction;
import java.util.function.Predicate;
import javax.swing.JComponent;
import javax.swing.JMenuItem;
import javax.swing.JPopupMenu;
import javax.swing.JViewport;
import javax.swing.Scrollable;
import javax.swing.SwingUtilities;
import javax.swing.ToolTipManager;
import javax.swing.UIManager;

/**
 * A flame graph, hanging from the top: each bar is a method, as wide as what it counts for with all it called, and under it
 * are the methods it called. A click on a bar makes it as wide as the window, a click on one above it widens the view
 * again, and a double click opens its source. The user's own methods stand out.
 */
final class FlameGraph extends JComponent implements Scrollable {

    private static final int LEAST_WIDTH = 2;

    /**
     * A bar as it was last drawn.
     */
    private value record Bar(CallTree node, Rectangle bounds) {
    }

    private final Consumer<StackLine> open;
    private final List<Bar> bars = new ArrayList<>();

    /**
     * From the whole to the method the view is filled with.
     */
    private final List<CallTree> path = new ArrayList<>();
    private Predicate<String> ours = _ -> false;
    private LongFunction<String> amount = Long::toString;
    private String search = "";

    FlameGraph(Consumer<StackLine> open) {
        this.open = open;
        ToolTipManager.sharedInstance().registerComponent(this);
        addMouseListener(new MouseAdapter() {
            @Override
            public void mousePressed(MouseEvent event) {
                showMenu(event);
            }

            @Override
            public void mouseReleased(MouseEvent event) {
                showMenu(event);
            }

            @Override
            public void mouseClicked(MouseEvent event) {
                var node = at(event);
                if ((node == null) || !SwingUtilities.isLeftMouseButton(event)) {
                    return;
                }
                if (event.getClickCount() == 1) {
                    zoom(node);
                } else if (node.frame() != null) {
                    open.accept(node.frame());
                }
            }
        });
    }

    /**
     * @param amount  how to say what a bar counts for
     */
    void show(CallTree tree, Predicate<String> newOurs, LongFunction<String> newAmount) {
        path.clear();
        path.add(tree);
        ours = newOurs;
        amount = newAmount;
        revalidate();
        repaint();
    }

    /**
     * Makes the methods whose class or name has {@code text} in it stand out.
     */
    void search(String text) {
        search = text.toLowerCase(Locale.ROOT);
        repaint();
    }

    private CallTree root() {
        return path.isEmpty() ? null : path.getFirst();
    }

    private void showMenu(MouseEvent event) {
        var node = event.isPopupTrigger() ? at(event) : null;
        if ((node == null) || (node.frame() == null)) {
            return;
        }
        var menu = new JPopupMenu();
        var source = new JMenuItem("Open Source");
        source.addActionListener(_ -> open.accept(node.frame()));
        menu.add(source);
        var all = new JMenuItem("Show All");
        all.setEnabled(path.size() > 1);
        all.addActionListener(_ -> zoom(root()));
        menu.add(all);
        menu.show(this, event.getX(), event.getY());
    }

    /**
     * Fills the view with a method and what it called.
     */
    void zoom(CallTree node) {
        var found = new ArrayList<CallTree>();
        if ((root() == null) || !find(root(), node, found)) {
            return;
        }
        path.clear();
        path.addAll(found.reversed());
        revalidate();
        repaint();
    }

    /**
     * Gathers the nodes from {@code node} up to {@code from}.
     */
    private static boolean find(CallTree from, CallTree node, List<CallTree> found) {
        if (from == node) {
            found.add(from);
            return true;
        }
        for (var child : from.children()) {
            if (find(child, node, found)) {
                found.add(from);
                return true;
            }
        }
        return false;
    }

    private CallTree at(MouseEvent event) {
        for (var bar : bars) {
            if (bar.bounds().contains(event.getPoint())) {
                return bar.node();
            }
        }
        return null;
    }

    @Override
    public String getToolTipText(MouseEvent event) {
        var node = at(event);
        if ((node == null) || (node.frame() == null)) {
            return null;
        }
        return node.frame().className() + "." + node.frame().method() + ": " + share(node) + ", " + amount.apply(node.weight());
    }

    private String share(CallTree node) {
        return String.format(Locale.ROOT, "%.1f %%", 100.0 * node.weight() / Math.max(1, root().weight()));
    }

    private int rowHeight() {
        return getFontMetrics(getFont()).getHeight() + 4;
    }

    @Override
    public Dimension getPreferredSize() {
        var rows = path.isEmpty() ? 1 : path.size() - 1 + path.getLast().depth();
        return new Dimension(300, rows * rowHeight());
    }

    @Override
    protected void paintComponent(Graphics graphics) {
        var g = graphics.create();
        try {
            bars.clear();
            g.setFont(getFont());
            if ((root() == null) || (root().weight() == 0)) {
                g.setColor(Theme.hint());
                g.drawString("Nothing of this was recorded in the time chosen", 12, 24);
                return;
            }
            for (var i = 0; i < path.size() - 1; i++) {
                paintBar(g, path.get(i), 0, i, getWidth());
            }
            paint(g, path.getLast(), 0, path.size() - 1, getWidth());
        } finally {
            g.dispose();
        }
    }

    private void paint(Graphics g, CallTree node, double x, int row, double width) {
        paintBar(g, node, x, row, width);
        var at = x;
        for (var child : node.children()) {
            var wide = width * child.weight() / Math.max(1, node.weight());
            if (wide >= LEAST_WIDTH) {
                paint(g, child, at, row + 1, wide);
            }
            at += wide;
        }
    }

    private void paintBar(Graphics g, CallTree node, double x, int row, double width) {
        var left = (int) Math.round(x);
        var bounds = new Rectangle(left, row * rowHeight(), (int) Math.round(x + width) - left, rowHeight());
        bars.add(new Bar(node, bounds));
        if (!bounds.intersects(getVisibleRect())) {
            return;
        }
        g.setColor(color(node));
        g.fillRect(bounds.x, bounds.y, Math.max(1, bounds.width - 1), bounds.height - 1);
        if (bounds.width < 24) {
            return;
        }
        g.setColor(UIManager.getColor("Label.foreground"));
        var clipped = g.create(bounds.x, bounds.y, bounds.width - 3, bounds.height);
        var metrics = g.getFontMetrics();
        clipped.drawString(label(node, bounds.width - 8, metrics::stringWidth), 4, metrics.getAscent() + 1);
        clipped.dispose();
    }

    private interface Measure {

        int of(String text);
    }

    /**
     * The most that fits of a method's class and name; its name is the last to go.
     */
    private String label(CallTree node, int width, Measure measure) {
        if (node.frame() == null) {
            return "All: " + amount.apply(node.weight());
        }
        var type = node.frame().className();
        var brief = type.substring(type.lastIndexOf('.') + 1) + "." + node.frame().method();
        var whole = brief + "  " + share(node);
        if (measure.of(whole) <= width) {
            return whole;
        }
        return (measure.of(brief) <= width) ? brief : node.frame().method();
    }

    private Color color(CallTree node) {
        if (node.frame() == null) {
            return tint(ColorScheme.Key.TERMINAL_BRIGHT_BLACK, 0.35);
        }
        var name = node.frame().className();
        if (!search.isEmpty() && (name + "." + node.frame().method()).toLowerCase(Locale.ROOT).contains(search)) {
            return tint(ColorScheme.Key.TERMINAL_MAGENTA, 0.7);
        }
        if (ours.test(name)) {
            return tint(ColorScheme.Key.TERMINAL_YELLOW, 0.6);
        }
        return Hotspots.isJdk(name) ? tint(ColorScheme.Key.TERMINAL_BRIGHT_BLACK, 0.35) : tint(ColorScheme.Key.TERMINAL_BLUE, 0.4);
    }

    /**
     * A colour laid thinly over the background, so that the text on it is read in light and dark alike.
     */
    private static Color tint(ColorScheme.Key key, double share) {
        var color = Theme.color(key);
        var under = UIManager.getColor("Panel.background");
        return new Color(
            mix(color.getRed(), under.getRed(), share),
            mix(color.getGreen(), under.getGreen(), share),
            mix(color.getBlue(), under.getBlue(), share)
        );
    }

    private static int mix(int over, int under, double share) {
        return (int) Math.round((over * share) + (under * (1 - share)));
    }

    @Override
    public Dimension getPreferredScrollableViewportSize() {
        return new Dimension(800, 400);
    }

    @Override
    public int getScrollableUnitIncrement(Rectangle visible, int orientation, int direction) {
        return rowHeight();
    }

    @Override
    public int getScrollableBlockIncrement(Rectangle visible, int orientation, int direction) {
        return visible.height - rowHeight();
    }

    @Override
    public boolean getScrollableTracksViewportWidth() {
        return true;
    }

    @Override
    public boolean getScrollableTracksViewportHeight() {
        return (getParent() instanceof JViewport viewport) && (viewport.getHeight() > getPreferredSize().height);
    }
}
