package decaf4j.views;

import decaf4j.flight.FlightRecording;
import decaf4j.flight.Span;
import java.awt.Color;
import java.awt.Cursor;
import java.awt.Dimension;
import java.awt.Graphics;
import java.awt.event.MouseAdapter;
import java.awt.event.MouseEvent;
import java.time.Instant;
import java.time.LocalTime;
import java.time.ZoneId;
import java.time.temporal.ChronoUnit;
import java.util.List;
import java.util.Locale;
import java.util.function.Consumer;
import javax.swing.JComponent;
import javax.swing.ToolTipManager;
import javax.swing.UIManager;

/**
 * A recording over time: the processors' use, the memory in use, and the pauses for garbage collection. Dragging over it
 * chooses a part of the time; a click chooses all of it again.
 */
final class FlightTimeline extends JComponent {

    private static final int LANE = 44;
    private static final int GAP = 6;
    private static final int LABELS = 100;
    private static final int LANES = 3;

    /**
     * A drag shorter than this is a click.
     */
    private static final int LEAST_DRAG = 4;

    private final Consumer<Span> chosen;
    private FlightRecording recording;

    /**
     * The part of the time chosen, or null for all.
     */
    private Span part;
    private int pressedAt;
    private int draggedTo = -1;

    FlightTimeline(Consumer<Span> chosen) {
        this.chosen = chosen;
        setPreferredSize(new Dimension(600, (LANES * (LANE + GAP)) + 24));
        setCursor(Cursor.getPredefinedCursor(Cursor.CROSSHAIR_CURSOR));
        ToolTipManager.sharedInstance().registerComponent(this);
        var mouse = new MouseAdapter() {
            @Override
            public void mousePressed(MouseEvent event) {
                pressedAt = event.getX();
            }

            @Override
            public void mouseDragged(MouseEvent event) {
                draggedTo = event.getX();
                repaint();
            }

            @Override
            public void mouseReleased(MouseEvent event) {
                draggedTo = -1;
                if (recording == null) {
                    return;
                }
                var from = Math.min(pressedAt, event.getX());
                var to = Math.max(pressedAt, event.getX());
                choose((to - from < LEAST_DRAG) ? null : new Span(timeAt(from), timeAt(to)));
            }
        };
        addMouseListener(mouse);
        addMouseMotionListener(mouse);
    }

    void show(FlightRecording newRecording) {
        recording = newRecording;
        repaint();
    }

    /**
     * Chooses a part of the time, or all with null, and tells of it.
     */
    void choose(Span newPart) {
        if ((newPart == null) && (part == null)) {
            repaint();
            return;
        }
        part = newPart;
        repaint();
        chosen.accept(part);
    }

    Span part() {
        return part;
    }

    private int width() {
        return Math.max(1, getWidth() - LABELS - 10);
    }

    private long timeAt(int x) {
        var span = recording.span();
        return span.from() + (long) ((double) Math.clamp(x - LABELS, 0, width()) / width() * span.millis());
    }

    private int xOf(long time) {
        var span = recording.span();
        return LABELS + (int) Math.round((double) (time - span.from()) / Math.max(1, span.millis()) * width());
    }

    private static String clock(long time) {
        return LocalTime.ofInstant(Instant.ofEpochMilli(time), ZoneId.systemDefault()).truncatedTo(ChronoUnit.SECONDS).toString();
    }

    @Override
    public String getToolTipText(MouseEvent event) {
        if ((recording == null) || (event.getX() < LABELS)) {
            return "Drag over a part of the time to see what happened in it";
        }
        var time = timeAt(event.getX());
        var text = new StringBuilder(clock(time));
        nearest(recording.loads(), FlightRecording.Load::time, time, load -> text.append(
            String.format(Locale.ROOT, ", processors %.0f %% (all %.0f %%)", 100 * load.program(), 100 * load.machine())
        ));
        nearest(recording.heaps(), FlightRecording.Heap::time, time, heap -> text.append(", memory ").append(Sizes.bytes(heap.bytes())));
        nearest(recording.collections(), FlightRecording.Collection::time, time, pause -> text.append(
            String.format(Locale.ROOT, ", last collection %.0f ms (%s)", pause.pauseMillis(), pause.cause())
        ));
        return text.toString();
    }

    private interface TimeOf<T> {

        long at(T each);
    }

    /**
     * Gives {@code use} the last of what is in order of time that was at {@code time} or before it.
     */
    private static <T> void nearest(List<T> all, TimeOf<T> timeOf, long time, Consumer<T> use) {
        T found = null;
        for (var each : all) {
            if (timeOf.at(each) > time) {
                break;
            }
            found = each;
        }
        if (found != null) {
            use.accept(found);
        }
    }

    @Override
    protected void paintComponent(Graphics graphics) {
        var g = graphics.create();
        try {
            g.setFont(UIManager.getFont("Label.font"));
            lane(g, 0, "Processors");
            lane(g, 1, "Memory");
            lane(g, 2, "GC pauses");
            if (recording != null) {
                paintLoads(g);
                paintHeap(g);
                paintPauses(g);
                paintTimes(g);
                paintPart(g);
            }
        } finally {
            g.dispose();
        }
    }

    private static int bottom(int lane) {
        return ((lane + 1) * (LANE + GAP));
    }

    private void lane(Graphics g, int lane, String name) {
        g.setColor(UIManager.getColor("Label.foreground"));
        g.drawString(name, 8, bottom(lane) - (LANE / 2) + 4);
        g.setColor(UIManager.getColor("Separator.foreground"));
        g.drawLine(LABELS, bottom(lane), LABELS + width(), bottom(lane));
    }

    private void paintLoads(Graphics g) {
        var loads = recording.loads();
        for (var i = 0; i < loads.size(); i++) {
            var load = loads.get(i);
            var x = xOf(load.time());
            var next = (i + 1 < loads.size()) ? xOf(loads.get(i + 1).time()) : LABELS + width();
            bar(g, 0, x, next, load.machine(), faint(ColorScheme.Key.TERMINAL_GREEN));
            bar(g, 0, x, next, load.program(), Theme.color(ColorScheme.Key.TERMINAL_GREEN));
        }
    }

    private void paintHeap(Graphics g) {
        var most = recording.heaps().stream()
            .mapToLong(FlightRecording.Heap::bytes)
            .max()
            .orElse(1);
        var heaps = recording.heaps();
        for (var i = 0; i < heaps.size(); i++) {
            var x = xOf(heaps.get(i).time());
            var next = (i + 1 < heaps.size()) ? xOf(heaps.get(i + 1).time()) : LABELS + width();
            bar(g, 1, x, next, (double) heaps.get(i).bytes() / Math.max(1, most), Theme.color(ColorScheme.Key.TERMINAL_BLUE));
        }
        if (!heaps.isEmpty()) {
            g.setColor(Theme.hint());
            g.drawString(Sizes.bytes(most), 8, bottom(1) - (LANE / 2) + 18);
        }
    }

    private void paintPauses(Graphics g) {
        var most = recording.collections().stream()
            .mapToDouble(FlightRecording.Collection::pauseMillis)
            .max()
            .orElse(1);
        for (var each : recording.collections()) {
            var x = xOf(each.time());
            bar(g, 2, x, x + 2, each.pauseMillis() / Math.max(0.001, most), Theme.color(ColorScheme.Key.TERMINAL_RED));
        }
        if (!recording.collections().isEmpty()) {
            g.setColor(Theme.hint());
            g.drawString(String.format(Locale.ROOT, "to %.0f ms", most), 8, bottom(2) - (LANE / 2) + 18);
        }
    }

    private static void bar(Graphics g, int lane, int from, int to, double share, Color color) {
        var height = (int) Math.round(Math.clamp(share, 0, 1) * (LANE - 2));
        g.setColor(color);
        g.fillRect(from, bottom(lane) - height, Math.max(1, to - from), height);
    }

    private static Color faint(ColorScheme.Key key) {
        var color = Theme.color(key);
        return new Color(color.getRed(), color.getGreen(), color.getBlue(), 70);
    }

    private void paintTimes(Graphics g) {
        g.setColor(Theme.hint());
        var y = bottom(LANES - 1) + 16;
        var metrics = g.getFontMetrics();
        for (var i = 0; i <= 4; i++) {
            var x = LABELS + (i * width() / 4);
            var text = clock(recording.span().from() + (i * recording.span().millis() / 4));
            g.drawString(text, Math.min(x, LABELS + width() - metrics.stringWidth(text)), y);
        }
    }

    private void paintPart(Graphics g) {
        int from;
        int to;
        if (draggedTo >= 0) {
            from = Math.max(LABELS, Math.min(pressedAt, draggedTo));
            to = Math.min(LABELS + width(), Math.max(pressedAt, draggedTo));
        } else if (part != null) {
            from = Math.max(LABELS, xOf(part.from()));
            to = Math.min(LABELS + width(), xOf(part.to()));
        } else {
            return;
        }
        var color = UIManager.getColor("Component.focusColor");
        var line = (color == null) ? Theme.lookLink() : color;
        g.setColor(new Color(line.getRed(), line.getGreen(), line.getBlue(), 60));
        g.fillRect(from, 0, Math.max(1, to - from), bottom(LANES - 1));
        g.setColor(line);
        g.drawRect(from, 0, Math.max(1, to - from), bottom(LANES - 1));
    }
}
