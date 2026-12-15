"""
Writes glyphs.json: the outlines of the letters of "decaf4j" in Roboto Mono Bold, which generate.py draws the wordmark
from, so that drawing it needs no font. Roboto Mono is under the Apache License 2.0, as decaf4j is; its font file is
read from the FlatLaf font jar that decaf4j already uses (lib/, which build.sh fills).

    python3 assets/logo/extract_glyphs.py        (needs fontTools: pip install fonttools)
"""
import io
import json
import pathlib
import zipfile

from fontTools.pens.svgPathPen import SVGPathPen
from fontTools.pens.transformPen import TransformPen
from fontTools.ttLib import TTFont

HERE = pathlib.Path(__file__).resolve().parent
JAR = HERE.parent.parent / "lib" / "flatlaf-fonts-roboto-mono-3.000.jar"
ENTRY = "com/formdev/flatlaf/fonts/roboto_mono/RobotoMono-Bold.ttf"
LETTERS = "decaf4j"


def main():
    with zipfile.ZipFile(JAR) as jar:
        font = TTFont(io.BytesIO(jar.read(ENTRY)))
    glyph_set = font.getGlyphSet()
    names = font.getBestCmap()
    glyphs = {}
    for letter in LETTERS:
        name = names[ord(letter)]
        pen = SVGPathPen(glyph_set)
        # Fonts have y going up; SVG has it going down.
        glyph_set[name].draw(TransformPen(pen, (1, 0, 0, -1, 0, 0)))
        glyphs[letter] = {"adv": glyph_set[name].width, "d": pen.getCommands()}
    data = {
        "font": "Roboto Mono Bold",
        "license": "Apache License 2.0 (from FlatLaf's flatlaf-fonts-roboto-mono 3.000 jar)",
        "upm": font["head"].unitsPerEm,
        "glyphs": glyphs,
    }
    (HERE / "glyphs.json").write_text(json.dumps(data, indent=1) + "\n")
    print(f"wrote {len(glyphs)} glyphs of {data['font']} to {HERE / 'glyphs.json'}")


if __name__ == "__main__":
    main()
