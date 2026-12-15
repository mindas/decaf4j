package decaf4j.views;

import decaf4j.views.ColorScheme.Key;
import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Cursor;
import java.awt.Dimension;
import java.awt.Graphics2D;
import java.awt.Graphics;
import java.awt.Rectangle;
import java.awt.RenderingHints;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.awt.geom.Path2D;
import java.awt.geom.RoundRectangle2D;
import java.util.ArrayList;
import java.util.List;
import java.util.function.Supplier;
import javax.swing.Icon;
import javax.swing.JComponent;
import javax.swing.ToolTipManager;

/**
 * The strip between two diff panes. Each change is a band joining its lines on the left to its lines on the right,
 * curving as the panes scroll apart, and may carry small buttons at either end (to apply or ignore a change in a merge).
 */
final class DiffConnector extends JComponent {

    /**
     * A button at the left or right end of a band.
     */
    value record Button(boolean onLeft, Icon icon, String tooltip, Runnable action) {
    }

    /**
     * A change: lines {@code [leftStart, leftEnd)} on the left and {@code [rightStart, rightEnd)} on the right.
     */
    value record Band(int leftStart,
                      int leftEnd,
                      int rightStart,
                      int rightEnd,
                      Color fill,
                      Color edge,
                      boolean current,
                      List<Button> buttons) {
    }

    private value record Hit(Rectangle area, Button button) {
    }

    private static final int WIDTH = 66;
    private static final int BUTTON_SIZE = 16;

    /**
     * The size of a button's icon, drawn within the button.
     */
    private static final int ICON_SIZE = 12;
    private static final int BUTTON_GAP = 3;
    private static final double BUTTON_WEIGHT = 0.2;
    private static final double BUTTON_HOVER_WEIGHT = 0.32;

    private final DiffPane left;
    private final DiffPane right;
    private final Supplier<List<Band>> bands;
    private final List<Hit> hits = new ArrayList<>();
    private Hit hovered;

    DiffConnector(DiffPane left, DiffPane right, Supplier<List<Band>> bands) {
        this.left = left;
        this.right = right;
        this.bands = bands;
        setPreferredSize(new Dimension(WIDTH, 100));
        setMinimumSize(new Dimension(WIDTH, 0));
        setOpaque(true);
        left.viewport().addChangeListener(_ -> repaint());
        right.viewport().addChangeListener(_ -> repaint());
        ToolTipManager.sharedInstance().registerComponent(this);
        var mouse = new MouseAdapter() {
            @Override
            public void mouseMoved(MouseEvent event) {
                setHovered(hitAt(event));
            }

            @Override
            public void mouseExited(MouseEvent event) {
                setHovered(null);
            }

            @Override
            public void mouseClicked(MouseEvent event) {
                var hit = hitAt(event);
                if (hit != null) {
                    hit.button().action().run();
                }
            }
        };
        addMouseListener(mouse);
        addMouseMotionListener(mouse);
    }

    /**
     * Where the buttons showing an icon were last painted, top to bottom.
     */
    List<Rectangle> buttonAreas(Icon icon) {
        return hits.stream().filter(hit -> hit.button().icon() == icon).map(Hit::area).toList();
    }

    @Override
    public String getToolTipText(MouseEvent event) {
        var hit = hitAt(event);
        return (hit == null) ? null : hit.button().tooltip();
    }

    @Override
    protected void paintComponent(Graphics graphics) {
        var g = (Graphics2D) graphics.create();
        try {
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            g.setRenderingHint(RenderingHints.KEY_TEXT_ANTIALIASING, RenderingHints.VALUE_TEXT_ANTIALIAS_ON);
            g.setColor(Theme.color(Key.BACKGROUND));
            g.fillRect(0, 0, getWidth(), getHeight());
            hits.clear();
            var lineHeight = left.lineHeight();
            for (var band : bands.get()) {
                paintBand(g, band, lineHeight);
            }
        } finally {
            g.dispose();
        }
    }

    private void paintBand(Graphics2D g, Band band, int lineHeight) {
        var width = getWidth();
        var leftTop = left.visibleY(band.leftStart());
        var leftBottom = leftTop + ((band.leftEnd() - band.leftStart()) * lineHeight);
        var rightTop = right.visibleY(band.rightStart());
        var rightBottom = rightTop + ((band.rightEnd() - band.rightStart()) * lineHeight);
        if ((Math.max(leftBottom, rightBottom) < -BUTTON_SIZE) || (Math.min(leftTop, rightTop) > getHeight())) {
            return;
        }
        var middle = width / 2f;
        var top = new Path2D.Float();
        top.moveTo(0, leftTop);
        top.curveTo(middle, leftTop, middle, rightTop, width, rightTop);
        var bottom = new Path2D.Float();
        bottom.moveTo(width, rightBottom);
        bottom.curveTo(middle, rightBottom, middle, leftBottom, 0, leftBottom);
        var shape = new Path2D.Float(top);
        shape.append(bottom, true);
        shape.closePath();
        g.setColor(band.fill());
        g.fill(shape);
        g.setColor(band.current() ? Theme.color(Key.TEXT) : band.edge());
        g.setStroke(new BasicStroke(band.current() ? 2f : 1f));
        g.draw(top);
        g.draw(bottom);
        var leftIndex = 0;
        var rightIndex = 0;
        for (var button : band.buttons()) {
            int x;
            int y;
            if (button.onLeft()) {
                x = BUTTON_GAP + (leftIndex++ * (BUTTON_SIZE + BUTTON_GAP));
                y = leftTop + 2;
            } else {
                x = width - ((++rightIndex) * (BUTTON_SIZE + BUTTON_GAP));
                y = rightTop + 2;
            }
            var hit = new Hit(new Rectangle(x, y, BUTTON_SIZE, BUTTON_SIZE), button);
            hits.add(hit);
            paintButton(g, hit);
        }
    }

    private void paintButton(Graphics2D g, Hit hit) {
        var area = hit.area();
        var isHovered = (hovered != null) && hovered.area().equals(area) && (hovered.button() == hit.button());
        var text = Theme.color(Key.TEXT);
        var background = Theme.color(Key.BACKGROUND);
        g.setColor(ColorScheme.mix(text, background, isHovered ? BUTTON_HOVER_WEIGHT : BUTTON_WEIGHT));
        g.fill(new RoundRectangle2D.Float(area.x, area.y, area.width, area.height, 5, 5));
        var icon = Icons.sized(hit.button().icon(), ICON_SIZE);
        icon.paintIcon(this, g, area.x + ((area.width - icon.getIconWidth()) / 2), area.y + ((area.height - icon.getIconHeight()) / 2));
    }

    private Hit hitAt(MouseEvent event) {
        for (var hit : hits) {
            if (hit.area().contains(event.getPoint())) {
                return hit;
            }
        }
        return null;
    }

    private void setHovered(Hit hit) {
        if (hit != hovered) {
            hovered = hit;
            setCursor(Cursor.getPredefinedCursor((hit != null) ? Cursor.HAND_CURSOR : Cursor.DEFAULT_CURSOR));
            repaint();
        }
    }
}
