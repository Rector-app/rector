#!/usr/bin/env python3
"""Rector art for the patcher.
Usage:
  rector_art.py mark <out.png>        the bundle's master mark (art/mark.png): 1024x1024, transparent,
                                      white R + orange dot, R cap height 0.42 (engine Art.MARK_CAP)
  rector_art.py launcher <res dir>    the patcher app's launcher icon (mipmap-*/ic_launcher*)
  rector_art.py preview <out.png>     the launcher icon at phone sizes, in common mask shapes
  rector_art.py colours <mod/res>     Rector's icon in the preset colours (mm_icon_*.xml; Theme.PRESETS, AppIcon)
The patched app's own icon comes from the mark (engine Art; tools/rector_icon.py on the PC build).
The patcher's icon is related but distinct: a white tile with a blue "install" arrow (an arrow down
onto a line) instead of the R, and the same orange dot."""
import importlib.util, math, os, sys
import numpy as np
from PIL import Image, ImageDraw

# rector_icon.py is the reference drawing of the mark (loaded by path: python -I skips the script dir)
_spec = importlib.util.spec_from_file_location("rector_icon", os.path.join(os.path.dirname(os.path.abspath(__file__)), "rector_icon.py"))
rector_icon = importlib.util.module_from_spec(_spec)
_spec.loader.exec_module(rector_icon)

MARK_SIZE, MARK_CAP = 1024, 0.42
BLUE = np.array(rector_icon.BLUE[:3], float) / 255
ORANGE = np.array(rector_icon.ORANGE[:3], float) / 255
WHITE = np.ones(3)
TILE = "#FFFFFF"            # adaptive icon background (values/ic_launcher_colors.xml)
TILE_EDGE = (214, 224, 235)  # thin outline of the legacy tiles, so a white tile shows on white

# Launcher layout, in units of the 108-unit adaptive icon canvas (the 66-unit circle in the middle is
# always visible): a blue "install" arrow over a line, with Rector's orange dot after it, centred.
ICON_H = 36.0               # height of the arrow + line (reaches about as far out as the app's R)
UNIT_PX = 10                # master resolution: 1080 px for the 108-unit canvas
DENSITIES = {"mdpi": 1, "hdpi": 1.5, "xhdpi": 2, "xxhdpi": 3, "xxxhdpi": 4}


def write_mark(out):
    m = rector_icon.mark(MARK_SIZE, MARK_CAP)
    assert m.size == (MARK_SIZE, MARK_SIZE) and m.mode == "RGBA"
    m.save(out, optimize=True)


def coverage(size, draw):
    """Anti-aliased shape coverage (0..1) at size x size: drawn 4x larger, then area-averaged."""
    ss = 4
    im = Image.new("L", (size * ss, size * ss), 0)
    draw(ImageDraw.Draw(im), size * ss / 108.0)       # draw() gets pixels per unit
    return np.asarray(im.resize((size, size), Image.BOX), float) / 255


def install_mark():
    """The arrow's polygons and the dot (centre, radius), in units of its height, centred on the
    whole group. Same stroke and sharp corners as the R (rector_icon.py): a shaft, an open head
    whose point stops just above the line, and the line."""
    w, aw = rector_icon.STROKE, 0.84                   # stroke, width of the arrow + line
    mid, tip, half = aw / 2, 0.58, 0.30                # the head's point and half width
    q, m = rector_icon._quad, rector_icon._miter
    left, right = (mid - half, tip - half), (mid + half, tip - half)
    polys = [q((mid, 0.0), (mid, tip - 0.02), w),      # shaft (its foot hides in the head)
             q(left, (mid, tip), w), q((mid, tip), right, w), m(left, (mid, tip), right, w),
             [(0.02, 1 - w), (aw - 0.02, 1 - w), (aw - 0.02, 1.0), (0.02, 1.0)]]
    dot_d = rector_icon.DOT
    dot = (aw + rector_icon.GAP + dot_d / 2, 1 - dot_d / 2)
    cx, cy = (0.02 + dot[0] + dot_d / 2) / 2, 0.5
    polys = [[(x - cx, y - cy) for x, y in poly] for poly in polys]
    return polys, (dot[0] - cx, dot[1] - cy), dot_d / 2


def layers():
    """Master foreground (premultiplied RGB + alpha) and monochrome alpha, 108 * UNIT_PX square."""
    n = 108 * UNIT_PX
    polys, (dx, dy), r = install_mark()
    h = ICON_H

    def arrow(d, s):
        for poly in polys:
            d.polygon([((54 + x * h) * s, (54 + y * h) * s) for x, y in poly], fill=255)

    def dot(d, s):
        x, y, rr = 54 + dx * h, 54 + dy * h, r * h
        d.ellipse(((x - rr) * s, (y - rr) * s, (x + rr) * s, (y + rr) * s), fill=255)

    a_arrow, a_dot = coverage(n, arrow), coverage(n, dot)
    color = a_arrow[..., None] * BLUE + a_dot[..., None] * ORANGE
    alpha = a_arrow + a_dot
    return color, alpha, alpha


def to_image(color, alpha):
    """Premultiplied float arrays -> RGBA image."""
    a = np.clip(alpha, 0, 1)
    rgb = np.where(a[..., None] > 0, color / np.maximum(a, 1e-6)[..., None], 0)
    out = np.dstack([np.clip(rgb, 0, 1), a])
    return Image.fromarray(np.round(out * 255).astype(np.uint8), "RGBA")


def legacy(fg, size, round_):
    """The legacy icon: the 72-unit viewport of the adaptive icon on a white tile with a thin edge,
    the tile 44/48 of the canvas (a rounded square or a circle, like the old Material keylines)."""
    k = 44 / 48                                        # tile size / canvas size
    half = 36 / k * UNIT_PX                            # canvas half-width in master pixels
    c = 54 * UNIT_PX
    content = fg.resize((size, size), Image.LANCZOS, box=(c - half, c - half, c + half, c + half))

    def tile(inset):
        def draw(d, s):                                # s: pixels per 1/108 of the canvas
            m = (2 / 48 * 108 + inset) * s
            box = (m, m, 108 * s - m, 108 * s - m)
            if round_:
                d.ellipse(box, fill=255)
            else:
                d.rounded_rectangle(box, radius=(9 / 48 * 108 - inset) * s, fill=255)
        return coverage(size, draw)

    outer = tile(0)
    inner = tile(108 / size)                           # 1 px inside: the edge is 1 px wide at any size
    edge = np.array(TILE_EDGE, float) / 255
    color = inner[..., None] * np.ones(3) + (outer - inner)[..., None] * edge
    out = to_image(color, outer)
    out.alpha_composite(content)
    return out


def write_launcher(res):
    color, fg_alpha, mono = layers()
    fg = to_image(color, fg_alpha)
    mono_im = to_image(np.dstack([mono] * 3), mono)
    for name, d in DENSITIES.items():
        folder = os.path.join(res, f"mipmap-{name}")
        os.makedirs(folder, exist_ok=True)
        n, l = round(108 * d), round(48 * d)
        fg.resize((n, n), Image.LANCZOS).save(os.path.join(folder, "ic_launcher_foreground.png"), optimize=True)
        mono_im.resize((n, n), Image.LANCZOS).save(os.path.join(folder, "ic_launcher_monochrome.png"), optimize=True)
        legacy(fg, l, False).save(os.path.join(folder, "ic_launcher.png"), optimize=True)
        legacy(fg, l, True).save(os.path.join(folder, "ic_launcher_round.png"), optimize=True)
    anydpi = os.path.join(res, "mipmap-anydpi-v26")
    os.makedirs(anydpi, exist_ok=True)
    xml = ('<?xml version="1.0" encoding="utf-8"?>\n'
           '<!-- Generated by tools/rector_art.py launcher -->\n'
           '<adaptive-icon xmlns:android="http://schemas.android.com/apk/res/android">\n'
           '    <background android:drawable="@color/ic_launcher_bg" />\n'
           '    <foreground android:drawable="@mipmap/ic_launcher_foreground" />\n'
           '    <monochrome android:drawable="@mipmap/ic_launcher_monochrome" />\n'
           '</adaptive-icon>\n')
    for f in ("ic_launcher.xml", "ic_launcher_round.xml"):
        with open(os.path.join(anydpi, f), "w") as o:
            o.write(xml)
    values = os.path.join(res, "values")
    os.makedirs(values, exist_ok=True)
    with open(os.path.join(values, "ic_launcher_colors.xml"), "w") as o:
        o.write('<?xml version="1.0" encoding="utf-8"?>\n'
                '<!-- Generated by tools/rector_art.py launcher -->\n'
                f'<resources>\n    <color name="ic_launcher_bg">{TILE}</color>\n</resources>\n')


# Theme.PRESETS / PRESET_NAMES (blue is the app's own icon)
PRESETS = [("blauw", "#1F97F9"), ("indigo", "#4F5BD5"), ("paars", "#8E44D9"), ("roze", "#D6427A"), ("rood", "#E0463C"), ("oranje", "#EF7A0B"),
           ("groen", "#2E9D57"), ("turquoise", "#0F9895"), ("grijs", "#5D6B7B")]
WHITE_DOT = {"rood", "oranje"}                         # an orange dot can't be seen on these


def write_colours(res):
    """Adaptive icons: a plain background and the mark as a vector, as big as in the app's own icon (0.31)."""
    head = '<?xml version="1.0" encoding="utf-8"?>\n<!-- Generated by tools/rector_art.py colours -->\n'
    ns = 'xmlns:android="http://schemas.android.com/apk/res/android"'
    r_path, dot_path = rector_icon.vector_paths(108 * 0.31, 54, 54)

    def put(path, text):
        with open(os.path.join(res, path), "w") as o:
            o.write(head + text)

    for name, dot in (("mm_icon_fg", "#FF8A00"), ("mm_icon_fg_white", "#FFFFFF")):
        put(f"drawable/{name}.xml", f'<vector {ns} android:width="108dp" android:height="108dp" android:viewportWidth="108" android:viewportHeight="108">\n'
            f'    <path android:fillColor="#FFFFFF" android:pathData="{r_path}" />\n'
            f'    <path android:fillColor="{dot}" android:pathData="{dot_path}" />\n</vector>\n')
    for name, _ in PRESETS:
        fg = "mm_icon_fg_white" if name in WHITE_DOT else "mm_icon_fg"
        put(f"drawable-anydpi-v26/mm_icon_{name}.xml", f'<adaptive-icon {ns}>\n    <background android:drawable="@color/mm_icon_{name}" />\n'
            f'    <foreground android:drawable="@drawable/{fg}" />\n    <monochrome android:drawable="@drawable/mm_icon_fg_white" />\n</adaptive-icon>\n')
    put("values/mm_icon_colors.xml", "<resources>\n" + "".join(f'    <color name="mm_icon_{n}">{c}</color>\n' for n, c in PRESETS) + "</resources>\n")


def write_preview(out):
    """The icon as launchers show it: circle, squircle and rounded square masks, light and dark
    wallpaper, at 48, 72 and 144 px, plus a themed (monochrome) version and the legacy icons."""
    color, fg_alpha, mono = layers()
    fg = to_image(color, fg_alpha)
    mono_im = to_image(np.dstack([mono] * 3), mono)
    sizes = (48, 72, 144)
    shapes = ("circle", "squircle", "rounded")
    cell = 160
    sheet = Image.new("RGB", (cell * len(sizes) * 2, cell * (len(shapes) + 2)), (255, 255, 255))
    for col_bg, x0, wall in (((255, 255, 255), 0, (246, 246, 246)), ((0, 0, 0), len(sizes), (40, 44, 52))):
        for r, shape in enumerate(shapes + ("themed", "legacy")):
            for i, s in enumerate(sizes):
                box = Image.new("RGBA", (cell, cell), wall + (255,))
                n = round(s * 108 / 72)                # the visible 72 units are s px
                if shape == "legacy":
                    icon = legacy(fg, s, i % 2 == 1)
                else:
                    if shape == "themed":
                        layer = Image.new("RGBA", (n, n), (0x25, 0x3A, 0x55, 255))
                        tint = Image.new("RGBA", (n, n), (0xD3, 0xE4, 0xFF, 255))
                        tint.putalpha(mono_im.resize((n, n), Image.LANCZOS).split()[3])
                        layer.alpha_composite(tint)
                    else:
                        layer = Image.new("RGBA", (n, n), TILE)
                        layer.alpha_composite(fg.resize((n, n), Image.LANCZOS))
                    layer = layer.crop(((n - s) // 2, (n - s) // 2, (n - s) // 2 + s, (n - s) // 2 + s))
                    mask = Image.new("L", (s * 4, s * 4), 0)
                    d = ImageDraw.Draw(mask)
                    if shape == "circle" or shape == "themed":
                        d.ellipse((0, 0, s * 4 - 1, s * 4 - 1), fill=255)
                    elif shape == "squircle":
                        d.rounded_rectangle((0, 0, s * 4 - 1, s * 4 - 1), radius=s * 4 * 0.38, fill=255)
                    else:
                        d.rounded_rectangle((0, 0, s * 4 - 1, s * 4 - 1), radius=s * 4 * 0.18, fill=255)
                    layer.putalpha(mask.resize((s, s), Image.BOX))
                    icon = layer
                box.alpha_composite(icon, ((cell - s) // 2, (cell - s) // 2))
                sheet.paste(box.convert("RGB"), ((x0 + i) * cell, r * cell))
    sheet.save(out)


if __name__ == "__main__":
    if len(sys.argv) != 3 or sys.argv[1] not in ("mark", "launcher", "preview", "colours"):
        sys.exit(__doc__)
    {"mark": write_mark, "launcher": write_launcher, "preview": write_preview, "colours": write_colours}[sys.argv[1]](sys.argv[2])
