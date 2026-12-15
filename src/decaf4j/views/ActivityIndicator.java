package decaf4j.views;

import com.formdev.flatlaf.FlatClientProperties;
import com.google.common.escape.Escaper;
import com.google.common.html.HtmlEscapers;
import java.awt.BasicStroke;
import java.awt.BorderLayout;
import java.awt.Color;
import java.awt.Dimension;
import java.awt.Graphics;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.geom.Line2D;
import java.util.List;
import javax.swing.BorderFactory;
import javax.swing.JComponent;
import javax.swing.JLabel;
import javax.swing.JPanel;
import javax.swing.Timer;

/**
 * The status bar's sign that work is going on in the background: a spinning wheel and what is running, the newest
 * ("Importing the sbt build"), with how many more there are; the tooltip lists them all. Work that ends within
 * {@link #SHOW_DELAY_MS} is never shown, so quick work does not make it flicker. It is used on the event dispatch thread.
 */
final class ActivityIndicator extends JPanel {

    private static final Escaper HTML = HtmlEscapers.htmlEscaper();

    static final int SHOW_DELAY_MS = 300;
    private static final int SPOKES = 12;
    private static final int STEP_MS = 80;

    private final Spinner spinner = new Spinner();
    private final JLabel label = new JLabel();
    private final Timer showTimer = new Timer(SHOW_DELAY_MS, _ -> appear());
    private final Timer spinTimer = new Timer(STEP_MS, _ -> turn());
    private List<String> running = List.of();

    /**
     * The spoke drawn brightest, which moves round as the wheel turns.
     */
    private int step;

    ActivityIndicator() {
        // A border layout centres the wheel and the text in the status bar's height, as the labels beside them are.
        super(new BorderLayout(6, 0));
        setOpaque(false);
        showTimer.setRepeats(false);
        label.putClientProperty(FlatClientProperties.STYLE_CLASS, "medium");
        add(spinner, BorderLayout.WEST);
        add(label, BorderLayout.CENTER);
        setVisible(false);
    }

    /**
     * The work running now, oldest first; none hides the indicator at once.
     */
    void setRunning(List<String> labels) {
        running = List.copyOf(labels);
        if (running.isEmpty()) {
            showTimer.stop();
            spinTimer.stop();
            setVisible(false);
            return;
        }
        var more = running.size() - 1;
        label.setText((more == 0) ? running.getLast() : running.getLast() + " (+" + more + " more)");
        var lines = running.stream().map(HTML::escape).toList();
        var text = "<html>" + String.join("<br>", lines) + "</html>";
        setToolTipText(text);
        spinner.setToolTipText(text);
        label.setToolTipText(text);
        if (!isVisible() && !showTimer.isRunning()) {
            showTimer.start();
        }
    }

    List<String> running() {
        return running;
    }

    /**
     * Gives the indicator a background and a frame of the editor's colours, to stand over an editor's text in a corner.
     */
    void asBadge(Color background, Color frame) {
        setOpaque(true);
        setBackground(background);
        setBorder(BorderFactory.createCompoundBorder(BorderFactory.createLineBorder(frame), BorderFactory.createEmptyBorder(3, 8, 3, 8)));
    }

    /**
     * Whether the wheel is shown and turning.
     */
    boolean isSpinning() {
        return isVisible() && spinTimer.isRunning();
    }

    String text() {
        return label.getText();
    }

    private void appear() {
        if (!running.isEmpty()) {
            setVisible(true);
            spinTimer.start();
        }
    }

    private void turn() {
        step = (step + 1) % SPOKES;
        spinner.repaint();
    }

    /**
     * The wheel: spokes round a circle, the one at {@link #step} drawn solid and those behind it fading.
     */
    private final class Spinner extends JComponent {

        @Override
        public Dimension getPreferredSize() {
            var size = label.getFontMetrics(label.getFont()).getHeight();
            return new Dimension(size, size);
        }

        @Override
        protected void paintComponent(Graphics graphics) {
            var g = (Graphics2D) graphics.create();
            try {
                g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
                var size = Math.min(getWidth(), getHeight());
                var radius = size / 2.0;
                g.translate(getWidth() / 2.0, getHeight() / 2.0);
                g.setStroke(new BasicStroke(Math.max(1.5f, size / 9f), BasicStroke.CAP_ROUND, BasicStroke.JOIN_ROUND));
                var color = label.getForeground();
                for (var spoke = 0; spoke < SPOKES; spoke++) {
                    var behind = (step - spoke + SPOKES) % SPOKES;
                    var alpha = Math.max(40, 255 - (behind * 255 / SPOKES));
                    g.setColor(new Color(color.getRed(), color.getGreen(), color.getBlue(), alpha));
                    var angle = (2 * Math.PI * spoke) / SPOKES;
                    var cos = Math.cos(angle);
                    var sin = Math.sin(angle);
                    var inner = radius * 0.45;
                    var outer = radius * 0.85;
                    g.draw(new Line2D.Double(inner * cos, inner * sin, outer * cos, outer * sin));
                }
            } finally {
                g.dispose();
            }
        }
    }
}
