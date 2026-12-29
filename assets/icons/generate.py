"""
Generates decaf4j's interface icons: SVGs in resources/decaf4j/icons/, which the app loads (views.Icons).

The icons are decaf4j's own, drawn here from scratch. Their style:

  * a 16 x 16 box, drawn within 1.5 .. 14.5 so a 1.3 px stroke stays inside;
  * outlines in a 1.3 px stroke with round caps and joins, and shapes filled with a soft tint of their colour;
  * one colour for a meaning: green runs, commits and pushes, red stops, breakpoints and fixes for errors, amber
    pauses and suggestions (the light bulb), blue steps,
    navigates and pulls, decaf4j's orange is debugging and Java, amber folders, teal databases, purple branches,
    schemas and routines, and grey for everything else;
  * a type is a rounded square with its letter drawn as strokes, never text, so no font is needed.

Each icon has a light version, NAME.svg, and a dark one, NAME_dark.svg, which FlatLaf takes in a dark look.

    python3 assets/icons/generate.py
    python3 assets/icons/generate.py --sheet out.html     (also writes a page showing every icon, light and dark)
"""
import math
import pathlib
import sys

HERE = pathlib.Path(__file__).resolve().parent
OUT = HERE.parent.parent / "resources" / "decaf4j" / "icons"

STROKE = 1.3

# Colour: (light, dark).
COLORS = {
    "ink": ("#5E6470", "#AFB4BD"),
    "green": ("#23964A", "#5BC27E"),
    "red": ("#D6453D", "#F07A72"),
    "amber": ("#C7861A", "#E2B04E"),
    "blue": ("#2C74DB", "#6EA6F6"),
    "orange": ("#E2691F", "#F2944F"),
    "teal": ("#14908C", "#4FC2BD"),
    "purple": ("#8754D2", "#B597EF"),
}
TINT = {"light": 0.16, "dark": 0.22}


class Pen:
    """Draws one icon in one look: its methods return SVG elements in that look's colours."""

    def __init__(self, look):
        self.look = look

    def color(self, name):
        return COLORS[name][0 if self.look == "light" else 1]

    def tint(self, name):
        return f'fill="{self.color(name)}" fill-opacity="{TINT[self.look]}"'

    def line(self, color, d, width=STROKE):
        return (f'<path d="{d}" fill="none" stroke="{self.color(color)}" stroke-width="{width}" '
                f'stroke-linecap="round" stroke-linejoin="round"/>')

    def shape(self, color, d, width=STROKE, tinted=True):
        fill = self.tint(color) if tinted else 'fill="none"'
        return (f'<path d="{d}" {fill} stroke="{self.color(color)}" stroke-width="{width}" '
                f'stroke-linecap="round" stroke-linejoin="round"/>')

    def solid(self, color, d):
        return f'<path d="{d}" fill="{self.color(color)}"/>'

    def dot(self, color, x, y, r):
        return f'<circle cx="{x}" cy="{y}" r="{r}" fill="{self.color(color)}"/>'


def f(number):
    text = f"{number:.2f}".rstrip("0").rstrip(".")
    return "0" if text == "-0" else text


def rect(x, y, w, h, r):
    """A rounded rectangle as a path."""
    return (f"M{f(x + r)} {f(y)} H{f(x + w - r)} Q{f(x + w)} {f(y)} {f(x + w)} {f(y + r)} V{f(y + h - r)} "
            f"Q{f(x + w)} {f(y + h)} {f(x + w - r)} {f(y + h)} H{f(x + r)} Q{f(x)} {f(y + h)} {f(x)} {f(y + h - r)} "
            f"V{f(y + r)} Q{f(x)} {f(y)} {f(x + r)} {f(y)} Z")


def arc(cx, cy, r, start, end):
    """A circular arc from one angle to another, in degrees, clockwise on screen (0 is east, 90 south)."""
    x0, y0 = cx + r * math.cos(math.radians(start)), cy + r * math.sin(math.radians(start))
    x1, y1 = cx + r * math.cos(math.radians(end)), cy + r * math.sin(math.radians(end))
    large = 1 if (end - start) % 360 > 180 else 0
    return f"M{f(x0)} {f(y0)} A{f(r)} {f(r)} 0 {large} 1 {f(x1)} {f(y1)}"


def circle(cx, cy, r):
    """A full circle as a path, of two half arcs."""
    return (f"M{f(cx - r)} {f(cy)} A{f(r)} {f(r)} 0 1 1 {f(cx + r)} {f(cy)} "
            f"A{f(r)} {f(r)} 0 1 1 {f(cx - r)} {f(cy)} Z")


def head(x, y, angle, size=2.6):
    """An open arrowhead whose point is at (x, y), pointing at an angle in degrees (0 east, 90 south)."""
    points = []
    for side in (-1, 1):
        a = math.radians(angle + 180 + side * 42)
        points.append((x + size * math.cos(a), y + size * math.sin(a)))
    return f"M{f(points[0][0])} {f(points[0][1])} L{f(x)} {f(y)} L{f(points[1][0])} {f(points[1][1])}"


def circling(cx, cy, r, start, end):
    """An arc with an arrowhead at its end, pointing the way it turns."""
    x1, y1 = cx + r * math.cos(math.radians(end)), cy + r * math.sin(math.radians(end))
    return arc(cx, cy, r, start, end) + " " + head(x1, y1, end + 90 + 12, 3)


def gear(cx, cy, outer, inner, teeth=8):
    points = []
    step = 360 / teeth
    for i in range(teeth):
        base = i * step - 90
        for angle, radius in ((base - step * 0.22, outer), (base + step * 0.22, outer),
                              (base + step * 0.32, inner), (base + step * 0.68, inner)):
            a = math.radians(angle)
            points.append((cx + radius * math.cos(a), cy + radius * math.sin(a)))
    return "M" + " L".join(f"{f(x)} {f(y)}" for x, y in points) + " Z"


DOCUMENT = "M3.5 2.8 Q3.5 1.5 4.8 1.5 H9.5 L12.5 4.5 V13.2 Q12.5 14.5 11.2 14.5 H4.8 Q3.5 14.5 3.5 13.2 Z"
FOLD = "M9.5 1.5 V4.5 H12.5"


def document(p, *inside):
    return [p.shape("ink", DOCUMENT, 1.15), p.line("ink", FOLD, 1.15), *inside]


def badge(p, color, *letter):
    return [p.shape(color, rect(1.5, 1.5, 13, 13, 3.5)), *(p.line(color, d, 1.5) for d in letter)]


def cylinder(p, color, x, y, w, h, width=STROKE):
    rx, ry = w / 2, h * 0.17
    top = y + ry
    bottom = y + h - ry
    side = (f"M{f(x)} {f(top)} V{f(bottom)} A{f(rx)} {f(ry)} 0 0 0 {f(x + w)} {f(bottom)} V{f(top)}")
    lid = (f"M{f(x)} {f(top)} A{f(rx)} {f(ry)} 0 0 1 {f(x + w)} {f(top)} "
           f"A{f(rx)} {f(ry)} 0 0 1 {f(x)} {f(top)} Z")
    middle = f"M{f(x)} {f((top + bottom) / 2)} A{f(rx)} {f(ry)} 0 0 0 {f(x + w)} {f((top + bottom) / 2)}"
    return [p.shape(color, side, width), p.shape(color, lid, width), p.line(color, middle, width)]


def bulb(p, color):
    """A light bulb: its glass, a round top narrowing to a neck, and two lines for its base."""
    glass = arc(8, 6.3, 4.5, 130, 50) + " L10 11.2 H6 Z"
    return [p.shape(color, glass), p.line(color, "M6.2 12.9 H9.8 M7 14.4 H9")]


def key(p, color):
    return [p.shape(color, circle(5, 8, 3)), p.line(color, "M8 8 H14.3 M12 8 V10.6 M14.3 8 V10")]


ICONS = {
    # Running and debugging.
    "run": lambda p: [p.shape("green", "M4.6 2.9 L12.9 8 L4.6 13.1 Z")],
    "debug": lambda p: [
        p.shape("orange", "M8 5.2 Q11.6 5.2 11.6 9.6 Q11.6 14.2 8 14.2 Q4.4 14.2 4.4 9.6 Q4.4 5.2 8 5.2 Z"),
        p.shape("orange", arc(8, 5.2, 2.1, 180, 360) + " Z"),
        p.line("orange", "M8 7.4 V13.6 M4.4 8.6 L2.2 7.6 M4.4 10.8 H2 M4.8 12.9 L2.8 14.2 "
                         "M11.6 8.6 L13.8 7.6 M11.6 10.8 H14 M11.2 12.9 L13.2 14.2 M6.8 3.3 L5.6 1.8 M9.2 3.3 L10.4 1.8"),
    ],
    "stop": lambda p: [p.shape("red", rect(3.5, 3.5, 9, 9, 2))],
    "pause": lambda p: [p.shape("amber", rect(3.8, 3, 2.8, 10, 1)), p.shape("amber", rect(9.4, 3, 2.8, 10, 1))],
    "resume": lambda p: [p.line("green", "M3.2 3 V13"), p.shape("green", "M6.6 3 L13.6 8 L6.6 13 Z")],
    "rerun": lambda p: [p.line("green", circling(8, 8.4, 5.6, -20, 270)), p.solid("green", "M6.6 5.6 L10.4 8 L6.6 10.4 Z")],
    # Tests: how one stands, in the results and beside it in the editor.
    "testPassed": lambda p: [p.shape("green", circle(8, 8, 6)), p.line("green", "M5.3 8.2 L7.3 10.2 L10.9 6.2", 1.5)],
    "testFailed": lambda p: [p.shape("red", circle(8, 8, 6)), p.line("red", "M5.9 5.9 L10.1 10.1 M10.1 5.9 L5.9 10.1", 1.5)],
    "testSkipped": lambda p: [p.shape("ink", circle(8, 8, 6)), p.line("ink", "M5.4 8 H10.6", 1.5)],
    "testStopped": lambda p: [p.shape("amber", circle(8, 8, 6)), p.line("amber", "M8 4.8 V8.6", 1.5), p.dot("amber", 8, 11, 0.95)],
    "testWaiting": lambda p: [p.line("ink", circle(8, 8, 6), 1.1), p.dot("ink", 8, 8, 1)],
    "testRunning": lambda p: [p.line("blue", circling(8, 8, 5.6, -20, 270)), p.dot("blue", 8, 8, 1.5)],
    "runPassed": lambda p: [
        p.shape("green", "M2.4 2.4 L10 7 L2.4 11.6 Z"), p.line("green", "M8.2 11.6 L10.4 13.8 L14.4 9.4", 1.6),
    ],
    "runFailed": lambda p: [
        p.shape("red", "M2.4 2.4 L10 7 L2.4 11.6 Z"), p.line("red", "M9.6 9.8 L13.8 14 M13.8 9.8 L9.6 14", 1.6),
    ],
    "rerunFailed": lambda p: [
        p.line("green", arc(8, 8, 5.6, 60, 330) + " " + head(12.9, 5.3, 72, 3)),
        p.line("red", "M10.2 10.2 L14.2 14.2 M14.2 10.2 L10.2 14.2", 1.6), p.solid("green", "M6.4 5.2 L10.2 7.6 L6.4 10 Z"),
    ],
    "expandAll": lambda p: [p.line("ink", "M2.5 8 H13.5 M8 5.6 V1.8 " + head(8, 1.8, 270) + " M8 10.4 V14.2 " + head(8, 14.2, 90))],
    "collapseAll": lambda p: [p.line("ink", "M2.5 8 H13.5 M8 1.6 V5.6 " + head(8, 5.6, 90) + " M8 14.4 V10.4 " + head(8, 10.4, 270))],
    "clock": lambda p: [p.shape("blue", circle(8, 8, 6)), p.line("blue", "M8 4.6 V8 L10.4 9.6")],
    "stepOver": lambda p: [p.line("blue", arc(8, 9.4, 5, 180, 360) + " " + head(13, 9.6, 90)), p.dot("blue", 8, 13, 1.4)],
    "stepInto": lambda p: [p.line("blue", "M8 1.8 V9.6 " + head(8, 9.6, 90)), p.dot("blue", 8, 13.2, 1.4)],
    "stepOut": lambda p: [p.line("blue", "M8 10 V2.2 " + head(8, 2.2, -90)), p.dot("blue", 8, 13.2, 1.4)],

    # General actions.
    "settings": lambda p: [p.shape("ink", gear(8, 8, 6.4, 4.6), 1.15), p.shape("ink", circle(8, 8, 1.9), 1.15, False)],
    "refresh": lambda p: [p.line("ink", circling(8, 8.4, 5.6, -20, 270))],
    "close": lambda p: [p.line("ink", "M4.2 4.2 L11.8 11.8 M11.8 4.2 L4.2 11.8")],
    "add": lambda p: [p.line("ink", "M8 3 V13 M3 8 H13")],
    "remove": lambda p: [p.line("ink", "M3 8 H13")],
    "copy": lambda p: [
        p.shape("ink", rect(5.5, 5.5, 8.5, 8.5, 1.6)),
        p.line("ink", "M3.6 10.5 Q2 10.5 2 8.9 V3.6 Q2 2 3.6 2 H8.9 Q10.5 2 10.5 3.6"),
    ],
    "up": lambda p: [p.line("ink", "M3.5 10.2 L8 5.7 L12.5 10.2")],
    "down": lambda p: [p.line("ink", "M3.5 5.8 L8 10.3 L12.5 5.8")],
    "power": lambda p: [p.line("ink", arc(8, 8.8, 5.4, -50, 230) + " M8 1.8 V8")],
    "console": lambda p: [
        p.shape("ink", rect(1.5, 2.5, 13, 11, 2), 1.15),
        p.line("teal", "M4.5 6 L6.8 8 L4.5 10 M8.5 10.4 H11.5"),
    ],
    "terminal": lambda p: [
        p.shape("ink", rect(1.5, 2.5, 13, 11, 2), 1.15),
        p.line("ink", "M1.5 5.4 H14.5", 1.15),
        p.line("green", "M4.2 7.6 L6.3 9.4 L4.2 11.2 M7.9 11.2 H11.4"),
    ],
    # A terminal's program, by what it is doing.
    "agentIdle": lambda p: [p.shape("ink", circle(8, 8, 3.6))],
    "agentWorking": lambda p: [p.line("blue", circling(8, 8, 5.4, -30, 240)), p.dot("blue", 8, 8, 1.8)],
    "agentBlocked": lambda p: [p.shape("amber", circle(8, 8, 5.8)), p.line("amber", "M8 4.9 V8.7"), p.dot("amber", 8, 11, 0.9)],
    "agentDone": lambda p: [p.shape("green", circle(8, 8, 5.8)), p.line("green", "M5.4 8.2 L7.2 10 L10.7 6.2")],
    "agentExited": lambda p: [p.shape("ink", circle(8, 8, 5.8)), p.line("ink", "M5.6 8 H10.4")],
    "agentFailed": lambda p: [p.shape("red", circle(8, 8, 5.8)), p.line("red", "M6 6 L10 10 M10 6 L6 10")],
    "zoomIn": lambda p: [p.shape("ink", circle(7, 7, 4.8)), p.line("ink", "M10.5 10.5 L14 14 M5 7 H9 M7 5 V9")],
    "zoomOut": lambda p: [p.shape("ink", circle(7, 7, 4.8)), p.line("ink", "M10.5 10.5 L14 14 M5 7 H9")],

    # Menus: files, search, navigation, code.
    "search": lambda p: [p.shape("ink", circle(7, 7, 4.6)), p.line("ink", "M10.4 10.4 L14 14")],
    "replace": lambda p: [p.line("ink", "M2.5 5 H12.6 " + head(12.6, 5, 0, 2.4)), p.line("blue", "M13.5 11 H3.4 " + head(3.4, 11, 180, 2.4))],
    "save": lambda p: [p.line("ink", "M2.5 10 V12.4 Q2.5 13.5 3.6 13.5 H12.4 Q13.5 13.5 13.5 12.4 V10"),
                       p.line("blue", "M8 2.5 V9.8 " + head(8, 9.8, 90, 2.6))],
    "exit": lambda p: [p.line("ink", "M9.5 2.5 H3.6 Q2.5 2.5 2.5 3.6 V12.4 Q2.5 13.5 3.6 13.5 H9.5"),
                       p.line("ink", "M6.5 8 H13.8 " + head(13.8, 8, 0, 2.6))],
    "back": lambda p: [p.line("ink", "M13 8 H3.2 " + head(3.2, 8, 180, 3))],
    "forward": lambda p: [p.line("ink", "M3 8 H12.8 " + head(12.8, 8, 0, 3))],
    "reformat": lambda p: [p.line("ink", "M2.5 3.5 H13.5 M5.5 6.5 H13.5 M5.5 9.5 H11.5 M2.5 12.5 H9.5")],
    "intention": lambda p: bulb(p, "amber"),
    "quickFix": lambda p: bulb(p, "red"),
    "diff": lambda p: [
        p.shape("ink", rect(1.5, 2, 5.5, 12, 1.2), 1.15), p.shape("blue", rect(9, 2, 5.5, 12, 1.2), 1.15),
        p.line("ink", "M3 5.5 H5.5 M3 8 H5.5", 1.15), p.line("blue", "M10.5 5.5 H13 M10.5 8 H13 M10.5 10.5 H12", 1.15),
    ],
    "breakpoint": lambda p: [p.dot("red", 8, 8, 4.8)],

    # Git.
    "commit": lambda p: [p.line("green", "M1.5 8 H4.8 M11.2 8 H14.5"), p.shape("green", circle(8, 8, 3.2))],
    "push": lambda p: [p.line("green", "M8 11.5 V2.6 " + head(8, 2.6, -90, 3) + " M3 13.6 H13")],
    "pull": lambda p: [p.line("blue", "M8 2.4 V11 " + head(8, 11, 90, 3) + " M3 13.6 H13")],
    "fetch": lambda p: [p.line("blue", "M8 2 V9.4 " + head(8, 9.4, 90, 2.8)),
                        p.dot("blue", 4, 13.2, 1.1), p.dot("blue", 8, 13.2, 1.1), p.dot("blue", 12, 13.2, 1.1)],
    "branch": lambda p: [
        p.shape("purple", circle(4.5, 3.4, 1.7)), p.shape("purple", circle(4.5, 12.6, 1.7)),
        p.shape("purple", circle(11.5, 5.4, 1.7)),
        p.line("purple", "M4.5 5.1 V10.9 M11.5 7.1 Q11.5 10.2 4.5 10.9"),
    ],
    "merge": lambda p: [
        p.shape("purple", circle(4.5, 3.4, 1.7)), p.shape("purple", circle(11.5, 3.4, 1.7)),
        p.shape("purple", circle(8, 12.6, 1.7)),
        p.line("purple", "M4.5 5.1 Q4.5 8.6 8 10.9 M11.5 5.1 Q11.5 8.6 8 10.9"),
    ],
    "pullRequest": lambda p: [
        p.shape("purple", circle(4.5, 3.4, 1.7)), p.shape("purple", circle(4.5, 12.6, 1.7)),
        p.shape("purple", circle(11.5, 12.6, 1.7)),
        p.line("purple", "M4.5 5.1 V10.9 M11.5 10.9 V6.4 Q11.5 4.4 9.5 4.4 H7.4 " + head(7.4, 4.4, 180, 2.2)),
    ],
    "history": lambda p: [p.shape("ink", circle(8, 8, 5.9)), p.line("ink", "M8 4.6 V8 L10.5 9.5")],

    # The merge window's buttons.
    "revert": lambda p: [f'<g transform="matrix(-1 0 0 1 16 0)">{p.line("ink", circling(8, 8.4, 5.6, -20, 270))}</g>'],
    "applyRight": lambda p: [p.line("blue", "M3.5 4 L7.5 8 L3.5 12 M8.5 4 L12.5 8 L8.5 12")],
    "applyLeft": lambda p: [p.line("blue", "M12.5 4 L8.5 8 L12.5 12 M7.5 4 L3.5 8 L7.5 12")],

    # The project tree.
    "folder": lambda p: [p.shape("amber", "M1.5 4.2 Q1.5 2.8 2.9 2.8 H5.9 L7.5 4.4 H13.1 Q14.5 4.4 14.5 5.8 V11.8 "
                                          "Q14.5 13.2 13.1 13.2 H2.9 Q1.5 13.2 1.5 11.8 Z", 1.2)],
    # A worktree: a folder with a branch of its own.
    "worktree": lambda p: [
        p.shape("amber", "M1.5 4.2 Q1.5 2.8 2.9 2.8 H5.9 L7.5 4.4 H13.1 Q14.5 4.4 14.5 5.8 V11.8 "
                         "Q14.5 13.2 13.1 13.2 H2.9 Q1.5 13.2 1.5 11.8 Z", 1.2),
        p.dot("purple", 5.4, 7.2, 1.15), p.dot("purple", 5.4, 11, 1.15), p.dot("purple", 10.6, 7.2, 1.15),
        p.line("purple", "M5.4 7.2 V11 M10.6 7.2 Q10.6 10 5.4 10.4", 1.1),
    ],
    "package": lambda p: [
        p.shape("amber", "M8 1.8 L13.8 4.8 V11.2 L8 14.2 L2.2 11.2 V4.8 Z", 1.2),
        p.line("amber", "M2.2 4.8 L8 7.8 L13.8 4.8 M8 7.8 V14.2", 1.2),
    ],
    "library": lambda p: [
        p.shape("orange", rect(4.2, 1.6, 7.6, 2.6, 0.9), 1.2),
        p.shape("orange", rect(3, 4.2, 10, 10.2, 2.4), 1.2),
        p.line("orange", "M5.6 9.2 H10.4", 1.2),
    ],
    "libraries": lambda p: [
        p.shape("orange", rect(1.8, 3.2, 3.4, 11, 0.8), 1.15),
        p.shape("orange", rect(6.2, 3.2, 3.4, 11, 0.8), 1.15),
        p.shape("orange", "M10.4 4.6 L13 3.9 L15 13.4 L12.4 14.1 Z", 1.15),
    ],
    "class": lambda p: badge(p, "blue", arc(8, 8, 3.2, 45, 315)),
    "file": lambda p: document(p),
    "fileText": lambda p: document(p, p.line("ink", "M5.6 7.5 H10.4 M5.6 9.6 H10.4 M5.6 11.7 H8.6", 1.15)),
    "fileJava": lambda p: document(p, p.line("orange", "M9.6 6.4 V10.4 Q9.6 12.4 7.7 12.4 Q6.1 12.4 5.9 10.9", 1.5)),
    "fileCode": lambda p: document(p, p.line("blue", "M6.6 7.6 L4.9 9.6 L6.6 11.6 M9.4 7.6 L11.1 9.6 L9.4 11.6", 1.3)),
    "fileJson": lambda p: document(p, p.line("purple", "M6.7 7 Q5.7 7 5.7 8 V8.8 Q5.7 9.6 4.9 9.6 Q5.7 9.6 5.7 10.4 V11.2 "
                                                       "Q5.7 12.2 6.7 12.2 M9.3 7 Q10.3 7 10.3 8 V8.8 Q10.3 9.6 11.1 9.6 "
                                                       "Q10.3 9.6 10.3 10.4 V11.2 Q10.3 12.2 9.3 12.2", 1.15)),
    "fileBuild": lambda p: document(p, p.shape("blue", gear(8, 9.7, 3.4, 2.4, 6), 1.05),
                                    p.dot("blue", 8, 9.7, 0.8)),
    "fileImage": lambda p: document(p, p.line("teal", "M5.4 12 L7.4 9.2 L8.8 10.8 L9.8 9.8 L11 12 Z", 1.15),
                                    p.dot("teal", 9.9, 7, 0.9)),
    "fileSql": lambda p: document(p, *cylinder(p, "teal", 5.4, 6.6, 5.2, 6, 1.05)),
    "fileShell": lambda p: document(p, p.line("teal", "M5.4 7.6 L7.2 9.4 L5.4 11.2 M8.4 11.6 H10.6", 1.3)),

    # The database tool window.
    "dbConnection": lambda p: cylinder(p, "teal", 2.5, 1.8, 11, 12.4),
    "dbConnected": lambda p: [*cylinder(p, "teal", 1.8, 1.8, 10, 11.4), p.dot("green", 12.2, 12.2, 2.6)],
    "dbSchema": lambda p: [
        p.shape("purple", "M8 2 L14 5 L8 8 L2 5 Z"),
        p.line("purple", "M2 8 L8 11 L14 8 M2 11 L8 14 L14 11"),
    ],
    "dbTable": lambda p: [
        p.shape("blue", rect(1.5, 2.5, 13, 11, 1.6)),
        p.line("blue", "M1.5 6.2 H14.5 M1.5 9.9 H14.5 M6 6.2 V13.5"),
    ],
    "dbView": lambda p: [
        p.shape("purple", rect(1.5, 2.5, 13, 11, 1.6)),
        p.line("purple", "M1.5 6.2 H14.5 M4 9.9 H6.5 M9.5 9.9 H12"),
    ],
    "dbColumn": lambda p: [p.shape("blue", rect(5, 1.5, 6, 13, 1.4)), p.line("blue", "M5 5.2 H11")],
    "dbKey": lambda p: key(p, "amber"),
    "dbForeignKey": lambda p: key(p, "blue"),
    "dbIndex": lambda p: [p.line("teal", "M2.5 4 H9 M2.5 8 H7.6 M2.5 12 H6.2 M12.2 2.8 V12.8 " + head(12.2, 12.8, 90, 2.4))],
    "dbRoutine": lambda p: badge(p, "purple", "M10.4 3.9 Q8.4 3.6 8 5.6 L6.9 10.6 Q6.5 12.5 4.9 12.2", "M5.7 7.2 H9.9"),
}


def svg(name, look):
    body = "\n  ".join(ICONS[name](Pen(look)))
    return ('<svg xmlns="http://www.w3.org/2000/svg" width="16" height="16" viewBox="0 0 16 16">\n'
            f'  <!-- decaf4j icon "{name}", generated by assets/icons/generate.py -->\n  {body}\n</svg>\n')


def main():
    OUT.mkdir(parents=True, exist_ok=True)
    for old in OUT.glob("*.svg"):
        old.unlink()
    for name in ICONS:
        (OUT / f"{name}.svg").write_text(svg(name, "light"))
        (OUT / f"{name}_dark.svg").write_text(svg(name, "dark"))
    if "--sheet" in sys.argv:
        page = pathlib.Path(sys.argv[sys.argv.index("--sheet") + 1])
        cells = []
        for look, background in (("light", "#F7F8FA"), ("dark", "#2B2D30")):
            row = "".join(
                f'<figure><img src="{(OUT / (name + ("" if look == "light" else "_dark") + ".svg")).as_uri()}" width="16">'
                f'<img src="{(OUT / (name + ("" if look == "light" else "_dark") + ".svg")).as_uri()}" width="32">'
                f'<figcaption>{name}</figcaption></figure>'
                for name in ICONS)
            cells.append(f'<section style="background:{background};color:{"#333" if look == "light" else "#ccc"}">{row}</section>')
        page.write_text("<!DOCTYPE html><style>section{display:flex;flex-wrap:wrap;padding:12px}figure{width:90px;"
                        "margin:6px;text-align:center;font:11px sans-serif}img{margin:2px;vertical-align:middle}</style>"
                        + "".join(cells))
    print(f"{len(ICONS)} icons written to {OUT}")


if __name__ == "__main__":
    main()
