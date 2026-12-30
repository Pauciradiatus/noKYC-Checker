#!/usr/bin/env python3
"""Erzeugt das App-Symbol (Verbotsschild mit KYC) als Android-Vektor und als SVG. Braucht fonttools und Roboto Condensed Black (wdth 75, wght 900)."""
import math, sys
from fontTools.ttLib import TTFont
from fontTools.pens.svgPathPen import SVGPathPen
from fontTools.pens.transformPen import TransformPen
from fontTools.pens.boundsPen import BoundsPen

font = TTFont(sys.argv[1])
glyphs, cmap = font.getGlyphSet(), font.getBestCmap()
C, R, RING, WIDTH, BAR, GAP = 54, 34, 6, 44, 4.4, 0.5
tight = 40  # Buchstabenabstand in Fonteinheiten

x, placed = 0, []
for ch in "KYC":
    g = glyphs[cmap[ord(ch)]]
    placed.append((g, x)); x += g.width + tight
bounds = []
for g, off in placed:
    b = BoundsPen(glyphs); g.draw(TransformPen(b, (1, 0, 0, 1, off, 0))); bounds.append(b.bounds)
x0, x1 = min(b[0] for b in bounds), max(b[2] for b in bounds)
y0, y1 = min(b[1] for b in bounds), max(b[3] for b in bounds)
s = WIDTH / (x1 - x0)
pen = SVGPathPen(glyphs, ntos=lambda v: f"{v:.2f}".rstrip("0").rstrip("."))
for g, off in placed:
    g.draw(TransformPen(pen, (s, 0, 0, -s, C + (off - (x0 + x1) / 2) * s, C + (y0 + y1) / 2 * s)))
text = pen.getCommands()

mid = R - RING / 2
d = mid * math.sqrt(0.5)
bar = f"M{C-d:.2f},{C-d:.2f}L{C+d:.2f},{C+d:.2f}"
ring = f"M{C-mid:.2f},{C}a{mid:.2f},{mid:.2f} 0,1 0,{2*mid:.2f} 0a{mid:.2f},{mid:.2f} 0,1 0,{-2*mid:.2f} 0Z"
RED, BLACK, WHITE = "C1121C", "000000", "FFFFFF"

def vector(name, paths):
    body = "".join(f"    <path {p} />\n" for p in paths)
    open(f"app/src/main/res/drawable/{name}.xml", "w").write(
        '<?xml version="1.0" encoding="utf-8"?>\n<!-- Erzeugt von scripts/make-icon.py -->\n'
        '<vector xmlns:android="http://schemas.android.com/apk/res/android" android:width="108dp" android:height="108dp" '
        f'android:viewportWidth="108" android:viewportHeight="108">\n{body}</vector>\n')

fill = lambda c, p: f'android:fillColor="#FF{c}" android:pathData="{p}"'
line = lambda c, w, p: f'android:strokeColor="#FF{c}" android:strokeWidth="{w:.2f}" android:pathData="{p}"'
vector("ic_fg", [fill(BLACK, text), line(WHITE, BAR + 2 * GAP, bar), line(RED, BAR, bar), line(RED, RING, ring)])
vector("ic_mono", [fill(BLACK, text), line(BLACK, BAR, bar), line(BLACK, RING, ring)])

def svg(path, box, bg):
    open(path, "w").write(f'<svg xmlns="http://www.w3.org/2000/svg" viewBox="{box}" width="1024" height="1024">{bg}'
        f'<path d="{text}"/><path d="{bar}" stroke="#{WHITE}" stroke-width="{BAR+2*GAP}"/>'
        f'<path d="{bar}" stroke="#{RED}" stroke-width="{BAR}"/><path d="{ring}" fill="none" stroke="#{RED}" stroke-width="{RING}"/></svg>\n')
svg("docs/icon.svg", "18 18 72 72", f'<circle cx="54" cy="54" r="{mid}" fill="#{WHITE}"/>')
svg("build/icon-masked.svg", "18 18 72 72", f'<rect x="18" y="18" width="72" height="72" rx="17" fill="#{WHITE}"/>')
