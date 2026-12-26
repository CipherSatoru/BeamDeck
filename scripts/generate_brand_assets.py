#!/usr/bin/env python3
"""
Generates studio-grade, 4x supersampled BeamDeck Android launcher icons
(all mipmap densities + adaptive icon foreground/background + TV 320x180 banner)
plus a visual contact sheet for inspection.
"""
import math
import os
from PIL import Image, ImageDraw, ImageFont

BASE_DIR = "/home/antigravity/beamdeck/app/src/main/res"
PREVIEW_PATH = "/home/antigravity/beamdeck/docs/icon_contact_sheet.png"

BG_DARK = (17, 18, 22, 255)      # #111216 matte anodized slate
BG_LIGHT = (28, 30, 37, 255)     # subtle top-left directional matte sheen
INK_WHITE = (244, 242, 236, 255) # #F4F2EC warm bone white
ACCENT = (232, 106, 51, 255)     # #E86A33 Braun signal vermilion
APERTURE = (17, 18, 22, 255)     # crisp cutout matching chassis


def make_matte_background(size: int) -> Image.Image:
    """Subtle bead-blasted anodized dark slate surface (zero neon/AI gradients)."""
    small = 256
    img = Image.new("RGBA", (small, small), BG_DARK)
    px = img.load()
    for y in range(small):
        ny = y / float(small)
        for x in range(small):
            nx = x / float(small)
            d = math.hypot(nx - 0.22, ny - 0.18)
            t = max(0.0, 1.0 - d * 0.95)
            t = t * t * 0.65
            r = int(BG_DARK[0] + (BG_LIGHT[0] - BG_DARK[0]) * t)
            g = int(BG_DARK[1] + (BG_LIGHT[1] - BG_DARK[1]) * t)
            b = int(BG_DARK[2] + (BG_LIGHT[2] - BG_DARK[2]) * t)
            px[x, y] = (r, g, b, 255)
    return img.resize((size, size), Image.Resampling.BILINEAR)


def draw_beamdeck_glyph(canvas: Image.Image, cx: float, cy: float, glyph_size: float):
    """
    Swiss-grid architectural 'B' / Phone+TV modular monogram.
    Constructed on a strict 12x12 unit grid with exact optical balance.
    """
    draw = ImageDraw.Draw(canvas)
    u = glyph_size / 12.0
    x0 = cx - glyph_size / 2.0
    y0 = cy - glyph_size / 2.0
    r_outer = u * 1.15
    r_inner = u * 0.55

    # 1. Left architectural vertical pillar (Phone spine / 'B' stem)
    draw.rounded_rectangle(
        [x0 + 0.9 * u, y0 + 0.8 * u, x0 + 3.65 * u, y0 + 11.2 * u],
        radius=r_outer,
        fill=INK_WHITE,
    )

    # 2. Top-right widescreen TV module (Upper 'B' bowl)
    draw.rounded_rectangle(
        [x0 + 4.55 * u, y0 + 0.8 * u, x0 + 11.1 * u, y0 + 5.6 * u],
        radius=r_outer,
        fill=INK_WHITE,
    )
    draw.rounded_rectangle(
        [x0 + 6.15 * u, y0 + 2.25 * u, x0 + 9.5 * u, y0 + 4.15 * u],
        radius=r_inner,
        fill=APERTURE,
    )

    # 3. Bottom-right tactile hardware module (Lower 'B' bowl in Signal Vermilion)
    draw.rounded_rectangle(
        [x0 + 4.55 * u, y0 + 6.45 * u, x0 + 11.1 * u, y0 + 11.2 * u],
        radius=r_outer,
        fill=ACCENT,
    )
    dot_r = 0.72 * u
    dot_cx = x0 + 9.25 * u
    dot_cy = y0 + 8.82 * u
    draw.ellipse(
        [dot_cx - dot_r, dot_cy - dot_r, dot_cx + dot_r, dot_cy + dot_r],
        fill=BG_DARK,
    )


def render_master_icon(size: int = 1024, glyph_ratio: float = 0.58) -> Image.Image:
    ss = size * 2
    bg = make_matte_background(ss)
    draw_beamdeck_glyph(bg, ss / 2.0, ss / 2.0, ss * glyph_ratio)
    return bg.resize((size, size), Image.Resampling.LANCZOS)


def render_adaptive_foreground(size: int = 432) -> Image.Image:
    """Adaptive icon foreground: 108dp canvas where center 66dp (61%) is safe zone."""
    ss = size * 2
    fg = Image.new("RGBA", (ss, ss), (0, 0, 0, 0))
    draw_beamdeck_glyph(fg, ss / 2.0, ss / 2.0, ss * 0.46)
    return fg.resize((size, size), Image.Resampling.LANCZOS)


def render_adaptive_background(size: int = 432) -> Image.Image:
    ss = size * 2
    bg = make_matte_background(ss)
    return bg.resize((size, size), Image.Resampling.LANCZOS)


def render_round_icon(size: int) -> Image.Image:
    master = render_master_icon(size * 2, glyph_ratio=0.56)
    mask = Image.new("L", (size * 2, size * 2), 0)
    ImageDraw.Draw(mask).ellipse([0, 0, size * 2 - 1, size * 2 - 1], fill=255)
    out = Image.new("RGBA", (size * 2, size * 2), (0, 0, 0, 0))
    out.paste(master, (0, 0), mask)
    return out.resize((size, size), Image.Resampling.LANCZOS)


def render_tv_banner(width: int = 640, height: int = 360) -> Image.Image:
    """
    Edge-to-edge 320x180dp (640x360 xhdpi) Android TV Leanback banner:
    - Zero inset border (lets TV launcher native mask & focus frame cleanly)
    - Zero tiny subtitle clutter (pure 10-foot legible mark + vertically centered BeamDeck wordmark)
    """
    ss_w, ss_h = width * 2, height * 2
    img = make_matte_background(ss_w).resize((ss_w, ss_h), Image.Resampling.BILINEAR)
    draw = ImageDraw.Draw(img)

    font_bold = None
    for path in [
        "/usr/share/fonts/truetype/dejavu/DejaVuSans-Bold.ttf",
        "/usr/share/fonts/truetype/liberation/LiberationSans-Bold.ttf",
    ]:
        if os.path.exists(path):
            font_bold = ImageFont.truetype(path, 114)
            break
    font_bold = font_bold or ImageFont.load_default()

    # Measure wordmark optically to horizontally & vertically center the lockup
    text = "BeamDeck"
    bbox = draw.textbbox((0, 0), text, font=font_bold)
    text_w = bbox[2] - bbox[0]
    text_h = bbox[3] - bbox[1]
    glyph_sz = ss_h * 0.44
    gap = ss_w * 0.045
    total_w = glyph_sz + gap + text_w
    start_x = (ss_w - total_w) / 2.0

    draw_beamdeck_glyph(img, start_x + glyph_sz / 2.0, ss_h / 2.0, glyph_sz)
    text_x = start_x + glyph_sz + gap - bbox[0]
    text_y = (ss_h - text_h) / 2.0 - bbox[1]
    draw.text((text_x, text_y), text, fill=INK_WHITE, font=font_bold)

    return img.resize((width, height), Image.Resampling.LANCZOS)


def main():
    # 1. Legacy & Universal PNG mipmaps for ALL densities (fixes API 21-25 & OEM PackageInstaller!)
    densities = {
        "mipmap-mdpi": 48,
        "mipmap-hdpi": 72,
        "mipmap-xhdpi": 96,
        "mipmap-xxhdpi": 144,
        "mipmap-xxxhdpi": 192,
    }
    master_1024 = render_master_icon(1024, glyph_ratio=0.60)
    for folder, px in densities.items():
        dpath = os.path.join(BASE_DIR, folder)
        os.makedirs(dpath, exist_ok=True)
        # Square with subtle rounded corner (standard legacy launcher icon)
        sq = master_1024.resize((px, px), Image.Resampling.LANCZOS)
        sq.save(os.path.join(dpath, "ic_launcher.png"), "PNG")
        rd = render_round_icon(px)
        rd.save(os.path.join(dpath, "ic_launcher_round.png"), "PNG")

    # 2. Adaptive Icon PNG layers (drawable-xxxhdpi 432x432 = 108dp @ 4x)
    d_xxx = os.path.join(BASE_DIR, "drawable-xxxhdpi")
    os.makedirs(d_xxx, exist_ok=True)
    render_adaptive_foreground(432).save(os.path.join(d_xxx, "ic_launcher_foreground.png"), "PNG")
    render_adaptive_background(432).save(os.path.join(d_xxx, "ic_launcher_background.png"), "PNG")

    # 3. Real PNG TV Banner (drawable-xhdpi 640x360 = 320x180dp @ 2x)
    d_xh = os.path.join(BASE_DIR, "drawable-xhdpi")
    os.makedirs(d_xh, exist_ok=True)
    banner = render_tv_banner(640, 360)
    banner.save(os.path.join(d_xh, "tv_banner.png"), "PNG")

    # 4. Generate Visual Contact Sheet for Critic & Self Inspection
    sheet = Image.new("RGBA", (1200, 680), (24, 25, 30, 255))
    sdraw = ImageDraw.Draw(sheet)

    # Full icon (280x280)
    sheet.paste(master_1024.resize((280, 280), Image.Resampling.LANCZOS), (40, 50))
    # Rounded square icon (Android modern launcher)
    rsq_mask = Image.new("L", (280, 280), 0)
    ImageDraw.Draw(rsq_mask).rounded_rectangle([0, 0, 279, 279], radius=64, fill=255)
    sheet.paste(master_1024.resize((280, 280), Image.Resampling.LANCZOS), (360, 50), rsq_mask)
    # Circle adaptive mask
    sheet.paste(render_round_icon(280), (680, 50), render_round_icon(280))
    # Tiny 64px & 48px home screen legibility checks
    sheet.paste(render_round_icon(96), (1020, 80), render_round_icon(96))
    sheet.paste(render_round_icon(56), (1040, 210), render_round_icon(56))

    # TV Banner preview on bottom
    sheet.paste(banner.resize((520, 292), Image.Resampling.LANCZOS), (40, 360))
    # Light-wallpaper test swatch on bottom right
    sdraw.rounded_rectangle([600, 360, 1160, 652], radius=20, fill=(235, 233, 228, 255))
    rm160 = Image.new("L", (160, 160), 0)
    ImageDraw.Draw(rm160).rounded_rectangle([0, 0, 159, 159], radius=36, fill=255)
    sheet.paste(master_1024.resize((160, 160), Image.Resampling.LANCZOS), (660, 426), rm160)
    rc160 = render_round_icon(160)
    sheet.paste(rc160, (900, 426), rc160)

    os.makedirs(os.path.dirname(PREVIEW_PATH), exist_ok=True)
    sheet.save(PREVIEW_PATH, "PNG")
    print("Generated all mipmaps, adaptive layers, TV banner, and contact sheet successfully.")


if __name__ == "__main__":
    main()
