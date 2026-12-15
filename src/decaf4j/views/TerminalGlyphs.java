package decaf4j.views;

import java.awt.BasicStroke;
import java.awt.Color;
import java.awt.Graphics2D;
import java.awt.RenderingHints;
import java.awt.geom.Line2D;
import java.awt.geom.Path2D;

/**
 * The characters a terminal draws itself rather than taking from the font: box drawing (U+2500–U+257F), block
 * elements (U+2580–U+259F) and the powerline triangles (U+E0B0–U+E0B3). Drawn, they fill their cells exactly, so the
 * lines of a program's frames and the bars of its meters meet from cell to cell, whatever the font and line height;
 * many fonts lack them, or draw them a little short.
 *
 * <p>Box drawing characters are read from their Unicode names ({@code BOX DRAWINGS DOWN LIGHT AND RIGHT HEAVY}): each
 * has an arm towards some of the four edges, light, heavy or double, and some are rounded corners or diagonals.
 */
final class TerminalGlyphs {

    private static final int NONE = 0;
    private static final int LIGHT = 1;
    private static final int HEAVY = 2;
    private static final int DOUBLE = 3;

    private static final int UP = 0;
    private static final int RIGHT = 2;
    private static final int DOWN = 4;
    private static final int LEFT = 6;

    private static final int ARC = 1 << 8;
    private static final int SLASH = 1 << 9;
    private static final int BACKSLASH = 1 << 10;

    /**
     * The shape of each box drawing character: the weight of its arm up, right, down and left, two bits each, and
     * whether it is a rounded corner or a diagonal.
     */
    private static final int[] BOXES = new int[0x80];

    static {
        for (var code = 0x2500; code < 0x2580; code++) {
            BOXES[code - 0x2500] = shapeOf(Character.getName(code));
        }
    }

    private TerminalGlyphs() {
    }

    /**
     * Whether {@code code} is drawn here.
     */
    static boolean draws(int code) {
        return ((code >= 0x2500) && (code < 0x25A0)) || ((code >= 0xE0B0) && (code <= 0xE0B3));
    }

    /**
     * Draws {@code code} in the cells from {@code x} (inclusive) to {@code right} (exclusive), {@code y} to
     * {@code y + height}, in {@code color}.
     */
    static void draw(Graphics2D g, int code, int x, int right, int y, int height, Color color) {
        g.setColor(color);
        var width = right - x;
        if (code >= 0xE0B0) {
            powerline(g, code, x, width, y, height);
        } else if (code >= 0x2580) {
            block(g, code, x, width, y, height, color);
        } else {
            box(g, BOXES[code - 0x2500], x, width, y, height);
        }
    }

    private static void box(Graphics2D g, int shape, int x, int width, int y, int height) {
        var light = Math.max(1, Math.round(height / 16f));
        var centerX = x + ((width - light) / 2);
        var centerY = y + ((height - light) / 2);
        if ((shape & (ARC | SLASH | BACKSLASH)) != 0) {
            var hints = g.getRenderingHints();
            g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
            g.setStroke(new BasicStroke(light, BasicStroke.CAP_BUTT, BasicStroke.JOIN_ROUND));
            var middleX = centerX + (light / 2f);
            var middleY = centerY + (light / 2f);
            if ((shape & ARC) != 0) {
                var path = new Path2D.Float();
                var fromX = arm(shape, LEFT) ? x : (x + width);
                var toY = arm(shape, UP) ? y : (y + height);
                path.moveTo(fromX, middleY);
                path.quadTo(middleX, middleY, middleX, toY);
                g.draw(path);
            }
            if ((shape & SLASH) != 0) {
                g.draw(new Line2D.Float(x + width, y, x, y + height));
            }
            if ((shape & BACKSLASH) != 0) {
                g.draw(new Line2D.Float(x, y, x + width, y + height));
            }
            g.setRenderingHints(hints);
            return;
        }
        for (var direction : new int[] {UP, RIGHT, DOWN, LEFT}) {
            var weight = (shape >> direction) & 3;
            if (weight == NONE) {
                continue;
            }
            var vertical = (direction == UP) || (direction == DOWN);
            var thickness = (weight == HEAVY) ? (light * 2) : light;
            var offsets = (weight == DOUBLE) ? new int[] {-light, light} : new int[] {0};
            for (var offset : offsets) {
                if (vertical) {
                    var left = centerX + offset - ((thickness - light) / 2);
                    var from = (direction == UP) ? y : (centerY - ((weight == DOUBLE) ? light : 0));
                    var to = (direction == UP) ? (centerY + thickness + ((weight == DOUBLE) ? light : 0)) : (y + height);
                    g.fillRect(left, from, thickness, to - from);
                } else {
                    var top = centerY + offset - ((thickness - light) / 2);
                    var from = (direction == LEFT) ? x : (centerX - ((weight == DOUBLE) ? light : 0));
                    var to = (direction == LEFT) ? (centerX + thickness + ((weight == DOUBLE) ? light : 0)) : (x + width);
                    g.fillRect(from, top, to - from, thickness);
                }
            }
        }
    }

    private static boolean arm(int shape, int direction) {
        return ((shape >> direction) & 3) != NONE;
    }

    private static void block(Graphics2D g, int code, int x, int width, int y, int height, Color color) {
        var halfWidth = width / 2;
        var halfHeight = height / 2;
        switch (code) {
            case 0x2580 -> g.fillRect(x, y, width, halfHeight);
            case 0x2581, 0x2582, 0x2583, 0x2584, 0x2585, 0x2586, 0x2587 -> {
                var eighths = Math.round(height * (code - 0x2580) / 8f);
                g.fillRect(x, y + height - eighths, width, eighths);
            }
            case 0x2588 -> g.fillRect(x, y, width, height);
            case 0x2589, 0x258A, 0x258B, 0x258C, 0x258D, 0x258E, 0x258F -> {
                g.fillRect(x, y, Math.round(width * (0x2590 - code) / 8f), height);
            }
            case 0x2590 -> g.fillRect(x + halfWidth, y, width - halfWidth, height);
            case 0x2591, 0x2592, 0x2593 -> {
                g.setColor(new Color(color.getRed(), color.getGreen(), color.getBlue(), 64 * (code - 0x2590)));
                g.fillRect(x, y, width, height);
            }
            case 0x2594 -> g.fillRect(x, y, width, Math.max(1, Math.round(height / 8f)));
            case 0x2595 -> {
                var eighth = Math.max(1, Math.round(width / 8f));
                g.fillRect(x + width - eighth, y, eighth, height);
            }
            default -> {
                // The quadrants, U+2596 to U+259F: which of upper left, upper right, lower left and lower right each fills.
                var quadrants = new int[] {0b0010, 0b0001, 0b1000, 0b1011, 0b1001, 0b1110, 0b1101, 0b0100, 0b0110, 0b0111};
                var fills = quadrants[code - 0x2596];
                if ((fills & 0b1000) != 0) {
                    g.fillRect(x, y, halfWidth, halfHeight);
                }
                if ((fills & 0b0100) != 0) {
                    g.fillRect(x + halfWidth, y, width - halfWidth, halfHeight);
                }
                if ((fills & 0b0010) != 0) {
                    g.fillRect(x, y + halfHeight, halfWidth, height - halfHeight);
                }
                if ((fills & 0b0001) != 0) {
                    g.fillRect(x + halfWidth, y + halfHeight, width - halfWidth, height - halfHeight);
                }
            }
        }
    }

    private static void powerline(Graphics2D g, int code, int x, int width, int y, int height) {
        var hints = g.getRenderingHints();
        g.setRenderingHint(RenderingHints.KEY_ANTIALIASING, RenderingHints.VALUE_ANTIALIAS_ON);
        var path = new Path2D.Float();
        var pointsRight = (code == 0xE0B0) || (code == 0xE0B1);
        var base = pointsRight ? x : (x + width);
        var tip = pointsRight ? (x + width) : x;
        path.moveTo(base, y);
        path.lineTo(tip, y + (height / 2f));
        path.lineTo(base, y + height);
        if ((code == 0xE0B0) || (code == 0xE0B2)) {
            path.closePath();
            g.fill(path);
        } else {
            g.setStroke(new BasicStroke(Math.max(1, Math.round(height / 16f))));
            g.draw(path);
        }
        g.setRenderingHints(hints);
    }

    /**
     * A box drawing character's shape, from its Unicode name: its words after {@code BOX DRAWINGS} are parts joined by
     * {@code AND}, each with directions and at most one weight, which also holds for the parts after it that have none
     * ({@code LIGHT DOWN AND RIGHT}, {@code DOWN LIGHT AND RIGHT HEAVY}, {@code UP HEAVY AND DOWN HORIZONTAL LIGHT}).
     */
    static int shapeOf(String name) {
        var prefix = "BOX DRAWINGS ";
        if ((name == null) || !name.startsWith(prefix)) {
            return 0;
        }
        var words = name.substring(prefix.length());
        if (words.contains("DIAGONAL")) {
            if (words.contains("CROSS")) {
                return SLASH | BACKSLASH;
            }
            return words.contains("UPPER RIGHT TO LOWER LEFT") ? SLASH : BACKSLASH;
        }
        // Dashed lines are drawn whole.
        words = words.replace("DOUBLE DASH", "").replace("TRIPLE DASH", "").replace("QUADRUPLE DASH", "");
        var shape = words.contains(" ARC ") ? ARC : 0;
        var carried = LIGHT;
        for (var part : words.split(" AND ")) {
            var weight = -1;
            var directions = 0;
            for (var word : part.split(" ")) {
                switch (word) {
                    case "LIGHT", "SINGLE" -> weight = LIGHT;
                    case "HEAVY" -> weight = HEAVY;
                    case "DOUBLE" -> weight = DOUBLE;
                    case "UP" -> directions |= 1 << UP;
                    case "DOWN" -> directions |= 1 << DOWN;
                    case "LEFT" -> directions |= 1 << LEFT;
                    case "RIGHT" -> directions |= 1 << RIGHT;
                    case "VERTICAL" -> directions |= (1 << UP) | (1 << DOWN);
                    case "HORIZONTAL" -> directions |= (1 << LEFT) | (1 << RIGHT);
                    default -> {
                        // ARC and the empty words dashes leave.
                    }
                }
            }
            if (weight < 0) {
                weight = carried;
            }
            carried = weight;
            for (var direction : new int[] {UP, RIGHT, DOWN, LEFT}) {
                if ((directions & (1 << direction)) != 0) {
                    shape |= weight << direction;
                }
            }
        }
        return shape;
    }
}
