#!/usr/bin/env python3
# /// script
# requires-python = ">=3.11"
# dependencies = ["pillow==12.3.0"]
# ///
"""Draw the drafts of the store graphics from the peacock, the fonts and the colours of the app.

    uv run tools/store-graphics/make_store_graphics.py

It writes these files to docs/design/store/, and no app ships them.

    icon-512.png            Google Play and Huawei AppGallery
    icon-216.png            Huawei AppGallery
    feature-graphic-en.png  Google Play, 1024 x 500
    feature-graphic-ar.png  the same in Arabic, mirrored

The icon has the layout of the iPhone icon (`AppIcon.png`). It is drawn again from the larger art, as that file has
only 256 colours. The corners stay square, since Google rounds them itself. Google asks for an icon with an alpha
channel, so it has one, and every pixel of it is opaque. The same Pillow gives the same bytes. The words are the subtitle in docs/store-listing.md, so change both together.
"""
from __future__ import annotations

import math
from pathlib import Path

from PIL import Image, ImageDraw, ImageFont, features

ROOT = Path(__file__).resolve().parents[2]
RES = ROOT / "ui/designsystem/src/commonMain/composeResources"
OUT = ROOT / "docs/design/store"

# The light colours of BrandTokens.kt.
PAPER, SURFACE, ACCENT = (0xF4, 0xFA, 0xFF), (0xDF, 0xEE, 0xF9), (0x9A, 0xDD, 0xE7)
MAIN, INK, MUTED = (0x71, 0xB8, 0xF4), (0x10, 0x2F, 0x48), (0x44, 0x64, 0x7B)

NAME = "opensensor.space"
SUBTITLE = {"en": "Sensor readings on your phone", "ar": "قراءات المستشعر على هاتفك"}

# The drawing is made this much larger and then reduced, which smooths every edge.
SCALE = 4


def gradient(width: int, height: int) -> Image.Image:
    """Paper at the top to surface at the bottom, as in `ic_launcher_background.xml`."""
    column = Image.new("RGB", (1, height))
    for y in range(height):
        part = y / (height - 1)
        column.putpixel((0, y), tuple(round(a + (b - a) * part) for a, b in zip(PAPER, SURFACE)))
    return column.resize((width, height))


def peacock(height: int) -> Image.Image:
    """The full peacock without its empty margin."""
    art = Image.open(RES / "drawable/peacock.webp").convert("RGBA")
    art = art.crop(art.getchannel("A").point(lambda a: 255 if a > 8 else 0).getbbox())
    return art.resize((round(art.width * height / art.height), height), Image.Resampling.LANCZOS)


def icon(size: int) -> Image.Image:
    picture = gradient(size, size)
    bird = peacock(round(size * 0.71))
    picture.paste(bird, (round(size * 0.545 - bird.width / 2), round(size * 0.5 - bird.height / 2)), bird)
    return picture.convert("RGBA")


def cells(width: int, height: int, mirrored: bool) -> Image.Image:
    """Map areas behind the peacock, which fade out towards the words."""
    layer = Image.new("RGBA", (width, height), (*ACCENT, 0))
    draw = ImageDraw.Draw(layer)
    radius = 62 * SCALE
    step_x, step_y = radius * 1.5, radius * math.sqrt(3)
    for column in range(-1, int(width / step_x) + 2):
        for row in range(-1, int(height / step_y) + 2):
            x, y = column * step_x, (row + column % 2 / 2) * step_y
            strength = max(0.0, (x / width - 0.48) / 0.52)
            if not strength:
                continue
            corners = [(x + radius * 0.93 * math.cos(math.radians(a)), y + radius * 0.93 * math.sin(math.radians(a))) for a in range(0, 360, 60)]
            colour = MAIN if (column * 2 + row) % 3 == 0 else ACCENT
            draw.polygon(corners, fill=(*colour, round(105 * min(1.0, strength * 1.4))))
    return layer.transpose(Image.Transpose.FLIP_LEFT_RIGHT) if mirrored else layer


def font(name: str, weight: int, size: int) -> ImageFont.FreeTypeFont:
    face = ImageFont.truetype(RES / f"font/{name}.ttf", size * SCALE, layout_engine=ImageFont.Layout.RAQM)
    face.set_variation_by_axes([weight])
    return face


def feature_graphic(language: str) -> Image.Image:
    """The words and the peacock stay about 90 pixels from the sides, as Google can cut the edges off."""
    arabic = language == "ar"
    width, height = 1024 * SCALE, 500 * SCALE
    picture = gradient(width, height).convert("RGBA")
    picture.alpha_composite(cells(width, height, mirrored=arabic))
    bird = peacock(380 * SCALE)
    picture.alpha_composite(bird, ((92 if arabic else 1024 - 92) * SCALE - (0 if arabic else bird.width), 60 * SCALE))
    draw = ImageDraw.Draw(picture)
    x = (1024 - 100 if arabic else 100) * SCALE
    draw.text((x, 232 * SCALE), NAME, font=font("quicksand", 700, 52), fill=INK, anchor="rs" if arabic else "ls")
    words = font("cairo", 600, 31) if arabic else font("quicksand", 600, 28)
    draw.text((x, 290 * SCALE), SUBTITLE[language], font=words, fill=MUTED, anchor="rs" if arabic else "ls",
              direction="rtl" if arabic else "ltr", language=language)
    return picture.convert("RGB").resize((1024, 500), Image.Resampling.LANCZOS)


def main() -> None:
    if not features.check("raqm"):
        raise SystemExit("This Pillow cannot join Arabic letters (no raqm).")
    OUT.mkdir(parents=True, exist_ok=True)
    pictures = {f"icon-{size}.png": icon(size) for size in (512, 216)}
    pictures |= {f"feature-graphic-{language}.png": feature_graphic(language) for language in SUBTITLE}
    for name, picture in pictures.items():
        picture.save(OUT / name, optimize=True)
        print(name, *picture.size, (OUT / name).stat().st_size, "bytes")


if __name__ == "__main__":
    main()
