"""
Generates the decaf4j logo: SVGs in this folder, and the PNGs the app loads in resources/decaf4j/.

The mark is a mug of decaf: the orange band is the diner convention for the decaf pot, and the steam is a heartbeat
that goes flat. The wordmark is Roboto Mono Bold (Apache License 2.0), stored as outlines in glyphs.json, which
extract_glyphs.py writes from decaf4j's own Roboto Mono font jar, so no font is needed here.

    python3 assets/logo/generate.py      (PNGs need google-chrome on the PATH; nothing else is required)
"""
import json
import pathlib
import shutil
import subprocess
import tempfile

HERE = pathlib.Path(__file__).resolve().parent
RESOURCES = HERE.parent.parent / "resources" / "decaf4j"
GLYPHS = json.loads((HERE / "glyphs.json").read_text())

ORANGE = "#E8742B"
PALETTES = {
    "dark": {"mug": "#F2E6D8", "steam": "#A79C92", "word": "#F2E6D8"},
    "light": {"mug": "#3A2A20", "steam": "#9C8F84", "word": "#3A2A20"},
}
TILE = "#2B2D30"

# The mark is drawn on a 512 box; this is its drawn extent (x0, y0, x1, y1).
MARK_BOUNDS = (110, 110, 428, 452)
ICON_SIZES = (16, 24, 32, 48, 64, 128, 256)
WELCOME_HEIGHT = 96


def mark(palette, steam_width=20):
    p = PALETTES[palette]
    return f"""
  <path d="M 348 292 C 420 292, 420 402, 340 402" fill="none" stroke="{p['mug']}" stroke-width="28" stroke-linecap="round"/>
  <path d="M 140 250 H 360 V 400 Q 360 452 308 452 H 192 Q 140 452 140 400 Z" fill="{p['mug']}"/>
  <rect x="140" y="268" width="220" height="30" fill="{ORANGE}"/>
  <path d="M 120 176 H 196 L 216 120 L 242 226 L 262 176 H 392" fill="none" stroke="{p['steam']}" stroke-width="{steam_width}" stroke-linecap="round" stroke-linejoin="round"/>"""


def wordmark(palette, size, x0, baseline):
    """The word decaf4j as outlines: 'decaf' in the palette's colour, '4j' in decaf orange. Returns paths and width."""
    scale = size / GLYPHS["upm"]
    parts, x = [], x0
    for ch in "decaf4j":
        glyph = GLYPHS["glyphs"][ch]
        colour = ORANGE if ch in "4j" else PALETTES[palette]["word"]
        parts.append(f'<path transform="translate({x:.1f} {baseline}) scale({scale:.4f})" d="{glyph["d"]}" fill="{colour}"/>')
        x += glyph["adv"] * scale
    return "\n  ".join(parts), x - x0


def svg(view_box, body):
    x, y, w, h = view_box
    return f'<svg xmlns="http://www.w3.org/2000/svg" viewBox="{x} {y} {w} {h}" width="{w}" height="{h}">{body}\n</svg>\n'


def mark_svg(palette):
    x0, y0, x1, y1 = MARK_BOUNDS
    pad = 16
    return svg((x0 - pad, y0 - pad, x1 - x0 + 2 * pad, y1 - y0 + 2 * pad), mark(palette))


def lockup_svg(palette):
    """Mark on the left, wordmark on the right, its baseline on the bottom of the mug."""
    word, width = wordmark(palette, size=206, x0=470, baseline=448)
    x0, y0 = MARK_BOUNDS[0] - 20, MARK_BOUNDS[1] - 20
    return svg((x0, y0, round(470 + width + 20 - x0), 500 - y0), mark(palette) + "\n  " + word)


def icon_svg():
    """App icon: the dark mark on a rounded tile, with thicker steam so it survives small sizes."""
    x0, y0, x1, y1 = MARK_BOUNDS
    scale = 372 / max(x1 - x0, y1 - y0)
    cx, cy = (x0 + x1) / 2, (y0 + y1) / 2
    body = f"""
  <rect x="16" y="16" width="480" height="480" rx="104" fill="{TILE}"/>
  <g transform="translate(256 256) scale({scale:.3f}) translate({-cx} {-cy})">{mark('dark', steam_width=30)}</g>"""
    return svg((0, 0, 512, 512), body)


def render_png(svg_file, png_file, width, height):
    page = f"""<!DOCTYPE html><html><head><style>html, body {{ margin: 0; background: transparent; }}
img {{ display: block; width: 100vw; height: 100vh; }}</style></head><body><img src="{svg_file.as_uri()}"></body></html>"""
    with tempfile.TemporaryDirectory() as folder:
        html = pathlib.Path(folder) / "page.html"
        html.write_text(page)
        subprocess.run(
            [
                "google-chrome",
                "--headless=new",
                "--disable-gpu",
                "--hide-scrollbars",
                "--default-background-color=00000000",
                f"--window-size={width},{height}",
                f"--screenshot={png_file}",
                html.as_uri(),
            ],
            check=True,
            capture_output=True,
        )


def main():
    files = {"icon.svg": icon_svg()}
    for palette in PALETTES:
        files[f"mark-{palette}.svg"] = mark_svg(palette)
        files[f"lockup-{palette}.svg"] = lockup_svg(palette)
    for name, content in files.items():
        (HERE / name).write_text(content)
    print(f"wrote {len(files)} SVGs to {HERE}")
    if shutil.which("google-chrome") is None:
        print("google-chrome not found: PNGs not rendered")
        return
    RESOURCES.mkdir(parents=True, exist_ok=True)
    for size in ICON_SIZES:
        render_png(HERE / "icon.svg", RESOURCES / f"icon-{size}.png", size, size)
    _, _, w, h = (float(v) for v in files["lockup-dark.svg"].split('viewBox="')[1].split('"')[0].split())
    for factor in (1, 2):
        height = WELCOME_HEIGHT * factor
        render_png(HERE / "lockup-dark.svg", RESOURCES / f"welcome@{factor}x.png", round(w * height / h), height)
    print(f"rendered {len(ICON_SIZES) + 2} PNGs to {RESOURCES}")


if __name__ == "__main__":
    main()
