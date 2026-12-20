"""Genera l'icona Android di EasySignal dal logo A (docs/brand/logo.svg).

Produce:
  android/app/src/main/res/drawable/ic_launcher_{background,foreground,monochrome}.xml
  android/app/src/main/res/mipmap-anydpi-v26/ic_launcher{,_round}.xml
  android/app/src/main/res/mipmap-*/ic_launcher{,_round}.png   (per Android < 8)
  docs/brand/play-store-icon-512.png
  docs/brand/icon-preview/*.png                                 (livelli per l'anteprima)

Uso:  python tools/icon/gen_android_icon.py   (dalla radice del repository)
La geometria è la stessa di logo.svg: se cambi il logo, aggiorna le costanti qui sotto.
"""
from __future__ import annotations

import math
from pathlib import Path

from PIL import Image, ImageDraw

ROOT = Path(__file__).resolve().parents[2]
RES = ROOT / "android" / "app" / "src" / "main" / "res"
BRAND = ROOT / "docs" / "brand"

# ---- geometria del logo (unità di logo.svg, viewBox 512) ----
BG_TOP, BG_BOTTOM = "#16324F", "#0B1726"
AP = (300.0, 212.0)                      # access point (cerchio bianco)
AP_R = 30.0
ARCS = [(60.0, "#34D399"), (112.0, "#FACC15"), (164.0, "#FB923C")]  # raggio, colore
ARC_W = 30.0
BEZIER = [(86.0, 436.0), (130.0, 340.0), (200.0, 350.0), (284.0, 230.0)]
STEP_GAP = 46.0                           # distanza tra i passi
STEP_R = 13.0
WHITE = "#FFFFFF"

# ---- icona adattiva: tela 108 dp, zona sicura cerchio di raggio 33 dp ----
CENTER = (275.0, 245.0)                   # centro visivo del disegno (unità logo)
MAX_R = 282.0                             # distanza del punto più lontano dal centro
SCALE = 33.0 / MAX_R                      # tutto il disegno entra nella zona sicura


def bezier_point(t: float) -> tuple[float, float]:
    (x0, y0), (x1, y1), (x2, y2), (x3, y3) = BEZIER
    u = 1 - t
    x = u**3 * x0 + 3 * u * u * t * x1 + 3 * u * t * t * x2 + t**3 * x3
    y = u**3 * y0 + 3 * u * u * t * y1 + 3 * u * t * t * y2 + t**3 * y3
    return x, y


def step_dots() -> list[tuple[float, float]]:
    """Punti a distanza costante lungo la curva (come stroke-dasharray="0 46")."""
    samples = [bezier_point(i / 2000) for i in range(2001)]
    dots, travelled, next_at = [samples[0]], 0.0, STEP_GAP
    for (ax, ay), (bx, by) in zip(samples, samples[1:]):
        seg = math.hypot(bx - ax, by - ay)
        while travelled + seg >= next_at:
            f = (next_at - travelled) / seg
            dots.append((ax + (bx - ax) * f, ay + (by - ay) * f))
            next_at += STEP_GAP
        travelled += seg
    return dots


DOTS = step_dots()


# ------------------------------------------------------------ vettoriali XML
def to_dp(x: float, y: float) -> tuple[float, float]:
    return 54 + (x - CENTER[0]) * SCALE, 54 + (y - CENTER[1]) * SCALE


def f(v: float) -> str:
    return f"{v:.2f}".rstrip("0").rstrip(".")


def circle_path(cx: float, cy: float, r: float) -> str:
    return (f"M{f(cx - r)},{f(cy)} a{f(r)},{f(r)} 0 1,0 {f(2 * r)},0 "
            f"a{f(r)},{f(r)} 0 1,0 {f(-2 * r)},0 Z")


def foreground_xml(mono: bool) -> str:
    def col(c: str) -> str:
        return "#FFFFFFFF" if mono else "#FF" + c.lstrip("#").upper()

    parts = []
    for r, c in ARCS:
        x0, y0 = to_dp(AP[0], AP[1] - r)
        x1, y1 = to_dp(AP[0] + r, AP[1])
        rr = r * SCALE
        parts.append(
            f'    <path android:pathData="M{f(x0)},{f(y0)} A{f(rr)},{f(rr)} 0 0,1 {f(x1)},{f(y1)}"\n'
            f'        android:strokeColor="{col(c)}" android:strokeWidth="{f(ARC_W * SCALE)}"\n'
            f'        android:strokeLineCap="round" android:fillColor="#00000000"/>')
    dots = " ".join(circle_path(*to_dp(x, y), STEP_R * SCALE) for x, y in DOTS)
    parts.append(f'    <path android:fillColor="{col(WHITE)}" android:pathData="{dots}"/>')
    parts.append(f'    <path android:fillColor="{col(WHITE)}" '
                 f'android:pathData="{circle_path(*to_dp(*AP), AP_R * SCALE)}"/>')
    body = "\n".join(parts)
    return ('<?xml version="1.0" encoding="utf-8"?>\n'
            f'<!-- Generato da tools/icon/gen_android_icon.py: non modificare a mano. -->\n'
            '<vector xmlns:android="http://schemas.android.com/apk/res/android"\n'
            '    android:width="108dp" android:height="108dp"\n'
            '    android:viewportWidth="108" android:viewportHeight="108">\n'
            f"{body}\n</vector>\n")


BACKGROUND_XML = f'''<?xml version="1.0" encoding="utf-8"?>
<!-- Generato da tools/icon/gen_android_icon.py: non modificare a mano. -->
<vector xmlns:android="http://schemas.android.com/apk/res/android"
    xmlns:aapt="http://schemas.android.com/aapt"
    android:width="108dp" android:height="108dp"
    android:viewportWidth="108" android:viewportHeight="108">
    <path android:pathData="M0,0h108v108h-108z">
        <aapt:attr name="android:fillColor">
            <gradient android:type="linear"
                android:startX="0" android:startY="0" android:endX="108" android:endY="108"
                android:startColor="#FF{BG_TOP[1:]}" android:endColor="#FF{BG_BOTTOM[1:]}"/>
        </aapt:attr>
    </path>
</vector>
'''

ADAPTIVE_XML = '''<?xml version="1.0" encoding="utf-8"?>
<adaptive-icon xmlns:android="http://schemas.android.com/apk/res/android">
    <background android:drawable="@drawable/ic_launcher_background"/>
    <foreground android:drawable="@drawable/ic_launcher_foreground"/>
    <monochrome android:drawable="@drawable/ic_launcher_monochrome"/>
</adaptive-icon>
'''


# ------------------------------------------------------------ PNG (Pillow)
SS = 4  # supersampling


def gradient(size: int) -> Image.Image:
    g = Image.linear_gradient("L").rotate(-45, expand=True)
    w, h = g.size
    g = g.crop((w // 4, h // 4, w - w // 4, h - h // 4)).resize((size, size))
    return Image.composite(Image.new("RGB", (size, size), BG_BOTTOM),
                           Image.new("RGB", (size, size), BG_TOP), g)


def draw_logo(img: Image.Image, k: float, ox: float, oy: float, mono: str | None = None) -> None:
    """Disegna onde, passi e AP con la trasformazione  px = x*k + ox."""
    d = ImageDraw.Draw(img)
    P = lambda x, y: (x * k + ox, y * k + oy)  # noqa: E731

    def disc(x: float, y: float, r: float, c: str) -> None:
        cx, cy = P(x, y)
        d.ellipse([cx - r * k, cy - r * k, cx + r * k, cy + r * k], fill=c)

    for r, c in ARCS:
        c = mono or c
        cx, cy = P(*AP)
        outer = (r + ARC_W / 2) * k
        d.arc([cx - outer, cy - outer, cx + outer, cy + outer], 270, 360, fill=c, width=round(ARC_W * k))
        disc(AP[0], AP[1] - r, ARC_W / 2, c)  # estremità arrotondate
        disc(AP[0] + r, AP[1], ARC_W / 2, c)
    for x, y in DOTS:
        disc(x, y, STEP_R, mono or WHITE)
    disc(*AP, AP_R, mono or WHITE)


def adaptive_layers(px: int) -> tuple[Image.Image, Image.Image, Image.Image]:
    """Livelli 108 dp (sfondo, primo piano, monocromatico) a px pixel."""
    big = px * SS
    k = SCALE * big / 108
    ox, oy = big / 2 - CENTER[0] * k, big / 2 - CENTER[1] * k
    bg = gradient(big)
    fg = Image.new("RGBA", (big, big), (0, 0, 0, 0))
    draw_logo(fg, k, ox, oy)
    mono = Image.new("RGBA", (big, big), (0, 0, 0, 0))
    draw_logo(mono, k, ox, oy, mono="#FFFFFF")
    down = lambda im: im.resize((px, px), Image.LANCZOS)  # noqa: E731
    return down(bg), down(fg), down(mono)


def legacy_square(px: int) -> Image.Image:
    big = px * SS
    inset = big / 24
    side = big - 2 * inset
    img = Image.new("RGBA", (big, big), (0, 0, 0, 0))
    mask = Image.new("L", (big, big), 0)
    ImageDraw.Draw(mask).rounded_rectangle([inset, inset, big - inset, big - inset],
                                           radius=side * 116 / 512, fill=255)
    img.paste(gradient(big), (0, 0), mask)
    k = side / 512
    draw_logo(img, k, inset, inset)
    return img.resize((px, px), Image.LANCZOS)


def legacy_round(px: int) -> Image.Image:
    # cerchio che mostra i 72 dp centrali della tela adattiva (come fa il launcher)
    layer_px = round(px * 108 / 72 * 1.0)
    bg, fg, _ = adaptive_layers(layer_px)
    full = bg.convert("RGBA")
    full.alpha_composite(fg)
    off = (layer_px - px) // 2
    crop = full.crop((off, off, off + px, off + px))
    big = px * SS
    mask = Image.new("L", (big, big), 0)
    ImageDraw.Draw(mask).ellipse([SS, SS, big - SS, big - SS], fill=255)
    out = Image.new("RGBA", (px, px), (0, 0, 0, 0))
    out.paste(crop, (0, 0), mask.resize((px, px), Image.LANCZOS))
    return out


def main() -> None:
    (RES / "drawable").mkdir(parents=True, exist_ok=True)
    (RES / "mipmap-anydpi-v26").mkdir(parents=True, exist_ok=True)
    (RES / "drawable" / "ic_launcher_background.xml").write_text(BACKGROUND_XML, encoding="utf-8")
    (RES / "drawable" / "ic_launcher_foreground.xml").write_text(foreground_xml(False), encoding="utf-8")
    (RES / "drawable" / "ic_launcher_monochrome.xml").write_text(foreground_xml(True), encoding="utf-8")
    for name in ("ic_launcher.xml", "ic_launcher_round.xml"):
        (RES / "mipmap-anydpi-v26" / name).write_text(ADAPTIVE_XML, encoding="utf-8")

    for density, px in {"mdpi": 48, "hdpi": 72, "xhdpi": 96, "xxhdpi": 144, "xxxhdpi": 192}.items():
        folder = RES / f"mipmap-{density}"
        folder.mkdir(parents=True, exist_ok=True)
        legacy_square(px).save(folder / "ic_launcher.png", optimize=True)
        legacy_round(px).save(folder / "ic_launcher_round.png", optimize=True)

    # Play Store: 512x512 a tutto campo, senza angoli (li arrotonda Google)
    bg, fg, _ = adaptive_layers(int(512 * 108 / 72))
    full = bg.convert("RGBA")
    full.alpha_composite(fg)
    off = (full.width - 512) // 2
    full.crop((off, off, off + 512, off + 512)).convert("RGB").save(BRAND / "play-store-icon-512.png", optimize=True)

    # livelli per l'anteprima HTML
    prev = BRAND / "icon-preview"
    prev.mkdir(exist_ok=True)
    bg, fg, mono = adaptive_layers(324)
    bg.save(prev / "background.png", optimize=True)
    fg.save(prev / "foreground.png", optimize=True)
    mono.save(prev / "monochrome.png", optimize=True)
    print("ok:", len(DOTS), "passi; scala", round(SCALE, 4))


if __name__ == "__main__":
    main()
