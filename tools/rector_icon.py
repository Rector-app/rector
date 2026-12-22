#!/usr/bin/env python3
"""Rector icon: a white R (four straight strokes, sharp corners) with an orange dot (like Magister's "M.") on the blue tile.
Usage: rector_icon.py <png>...   (launcher icons and splash, edited in place)
  *_background.png  plain blue
  *_foreground.png  the mark, transparent around it (adaptive icon, also its monochrome)
  splash.png        the mark on blue, the size the original mark had
  other appicon*    the legacy icon: the original's shape (rounded square / circle) in blue, with the mark"""
import os, sys
from PIL import Image, ImageDraw

BLUE = (31, 151, 249, 255)
ORANGE = (255, 138, 0, 255)
WHITE = (255, 255, 255, 255)
SS = 4


# The R: four straight strokes with sharp (mitred) corners, in units of the cap height h, y down,
# x = 0 on the stem's centre line, y = 0 at the stem's top, baseline y = 1.
#   1 the stem, 2 from its top out to the point, 3 from the point back to the stem, 4 the leg.
# Everything is cut flat at the baseline; the top of the stem stays a sharp point.
STROKE = 0.20
TOP, POINT, JOIN = (0.0, 0.0), (0.54, 0.27), (0.0, 0.54)
LEG = ((0.2, 0.45), (0.7, 1.0))
DOT, GAP = 0.26, 0.12                                          # dot diameter, gap to the leg (of h)


def _unit(dx, dy):
    n = (dx * dx + dy * dy) ** 0.5
    return dx / n, dy / n


def _quad(p, q, w):
    dx, dy = _unit(q[0] - p[0], q[1] - p[1])
    nx, ny = -dy * w / 2, dx * w / 2
    return [(p[0] + nx, p[1] + ny), (q[0] + nx, q[1] + ny), (q[0] - nx, q[1] - ny), (p[0] - nx, p[1] - ny)]


def _miter(p, q, r, w):
    """The wedge that makes the outer corner at q sharp."""
    d1, d2 = _unit(q[0] - p[0], q[1] - p[1]), _unit(r[0] - q[0], r[1] - q[1])
    n1, n2 = (-d1[1], d1[0]), (-d2[1], d2[0])
    s = -1 if n1[0] * d2[0] + n1[1] * d2[1] > 0 else 1            # the outer side
    a = (q[0] + s * n1[0] * w / 2, q[1] + s * n1[1] * w / 2)
    b = (q[0] + s * n2[0] * w / 2, q[1] + s * n2[1] * w / 2)
    den = d1[0] * d2[1] - d1[1] * d2[0]
    t = ((b[0] - a[0]) * d2[1] - (b[1] - a[1]) * d2[0]) / den
    return [q, a, (a[0] + t * d1[0], a[1] + t * d1[1]), b]


def _clip(poly, a, b):
    """Keep the part of poly on the clockwise side of the directed line a -> b (y down)."""
    side = lambda p: (b[0] - a[0]) * (p[1] - a[1]) - (b[1] - a[1]) * (p[0] - a[0])
    out = []
    for i, p in enumerate(poly):
        q = poly[(i + 1) % len(poly)]
        sp, sq = side(p), side(q)
        if sp >= 0:
            out.append(p)
        if (sp < 0) != (sq < 0) and sp != sq:
            t = sp / (sp - sq)
            out.append((p[0] + t * (q[0] - p[0]), p[1] + t * (q[1] - p[1])))
    return out


def shapes():
    """The R's polygons and the dot (centre, radius), in units of h, centred on the whole mark."""
    w = STROKE
    bottom = (0.0, 1.5)
    polys = [_quad(bottom, TOP, w), _quad(TOP, POINT, w), _quad(POINT, JOIN, w),
             _miter(bottom, TOP, POINT, w), _miter(TOP, POINT, JOIN, w)]
    (x0, y0), (x1, y1) = LEG
    k = (x1 - x0) / (y1 - y0)
    leg = _quad((x0 - k * 0.08, y0 - 0.08), (x0 + k * (1.5 - y0), 1.5), w)
    polys.append(_clip(leg, JOIN, POINT))                        # the leg starts inside stroke 3
    polys = [_clip(p, (1, 1), (0, 1)) for p in polys]           # flat at the baseline
    pts = [p for poly in polys for p in poly]
    right = max(x for x, y in pts if y > 0.99)                  # the leg's foot
    dot = (right + GAP + DOT / 2, 1 - DOT / 2)
    left, top = min(x for x, y in pts), min(y for x, y in pts)
    cx, cy = (left + dot[0] + DOT / 2) / 2, (top + 1) / 2
    polys = [[(x - cx, y - cy) for x, y in poly] for poly in polys]
    return polys, (dot[0] - cx, dot[1] - cy), DOT / 2


def mark(size, h_frac):
    """The mark on a transparent square canvas: the R's stem is h_frac of the size high."""
    S = size * SS
    im = Image.new("RGBA", (S, S), (0, 0, 0, 0))
    d = ImageDraw.Draw(im)
    h = S * h_frac
    polys, (dx, dy), r = shapes()
    for poly in polys:
        d.polygon([(S / 2 + x * h, S / 2 + y * h) for x, y in poly], fill=WHITE)
    d.ellipse((S / 2 + (dx - r) * h, S / 2 + (dy - r) * h, S / 2 + (dx + r) * h, S / 2 + (dy + r) * h), fill=ORANGE)
    return im.resize((size, size), Image.LANCZOS)


def vector_paths(h, cx, cy):
    """Android vector pathData for the R and the dot, h = stem height, mark centred at (cx, cy)."""
    polys, (dx, dy), r = shapes()
    # one path, nonZero fill: every piece wound the same way, so overlaps merge (no holes, no seams)
    area = lambda q: sum(q[i][0] * q[i - 1][1] - q[i - 1][0] * q[i][1] for i in range(len(q)))
    polys = [q if area(q) > 0 else q[::-1] for q in polys]
    f = lambda v: f"{v:.2f}".rstrip("0").rstrip(".")
    r_path = " ".join("M" + " L".join(f"{f(cx + x * h)},{f(cy + y * h)}" for x, y in poly) + "Z" for poly in polys)
    x, y, rr = cx + dx * h, cy + dy * h, r * h
    dot_path = f"M{f(x - rr)},{f(y)}a{f(rr)},{f(rr)} 0,1 1,{f(2 * rr)},0a{f(rr)},{f(rr)} 0,1 1,{f(-2 * rr)},0Z"
    return r_path, dot_path


def process(path):
    name = os.path.basename(path)
    im = Image.open(path).convert("RGBA")
    W, H = im.size
    if name.endswith("_background.png"):
        Image.new("RGBA", (W, H), BLUE).save(path)
    elif name.endswith("_foreground.png"):
        m = mark(min(W, H), 0.31)                              # inside the adaptive icon safe zone
        out = Image.new("RGBA", (W, H), (0, 0, 0, 0))
        out.paste(m, ((W - m.width) // 2, (H - m.height) // 2), m)
        out.save(path)
    elif name == "splash.png":
        out = Image.new("RGBA", (W, H), BLUE)
        m = mark(min(W, H), 0.42)
        out.paste(m, ((W - m.width) // 2, (H - m.height) // 2), m)
        out.save(path)
    else:
        # legacy icon: keep the original's shape (alpha), blue inside, the mark on top
        alpha = im.split()[3]
        out = Image.new("RGBA", (W, H), BLUE)
        out.putalpha(alpha)
        m = mark(min(W, H), 0.40)
        out.alpha_composite(m, ((W - m.width) // 2, (H - m.height) // 2))
        out.save(path)
    return "ok"


if __name__ == "__main__":
    for p in sys.argv[1:]:
        print(p, process(p))
