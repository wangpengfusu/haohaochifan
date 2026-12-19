#!/usr/bin/env python3
"""Generate Luli launcher, browser, PWA, store and website artwork."""

from __future__ import annotations

import shutil
import subprocess
import tempfile
from pathlib import Path
from xml.etree import ElementTree as ET

from PIL import Image, ImageChops, ImageColor, ImageDraw

from assets import build_icon_mark

ROOT = Path(__file__).resolve().parents[1]
RES = ROOT / "android" / "app" / "src" / "main" / "res"
PWA_ICONS = ROOT / "web" / "app" / "icons"
WEBSITE_IMG = ROOT / "website" / "static" / "img"
WEBSITE_STATIC = ROOT / "website" / "static"
METADATA_ICON = ROOT / "metadata" / "en-US" / "images" / "icon.png"


DENSITIES = {
    "mipmap-mdpi": 48,
    "mipmap-hdpi": 72,
    "mipmap-xhdpi": 96,
    "mipmap-xxhdpi": 144,
    "mipmap-xxxhdpi": 192,
}


ANDROID = "{http://schemas.android.com/apk/res/android}"
BACKGROUND = "#f8faf6"


def _resvg_command() -> list[str]:
    """Prefer a PATH resvg; otherwise invoke via nix shell."""
    found = shutil.which("resvg")
    if found:
        return [found]
    if shutil.which("nix"):
        return ["nix", "shell", "nixpkgs#resvg", "-c", "resvg"]
    raise SystemExit(
        "resvg not found. Install resvg, or ensure `nix` can run "
        "`nix shell nixpkgs#resvg -c resvg`."
    )


def rasterize_svg(svg_path: Path, width: int, height: int) -> Image.Image:
    """Render a mark SVG to an RGBA PIL image at the requested size."""
    if not svg_path.is_file():
        raise SystemExit(f"Mark SVG missing: {svg_path}")

    with tempfile.TemporaryDirectory(prefix="chompass-icon-") as tmp:
        out = Path(tmp) / "mark.png"
        cmd = [
            *_resvg_command(),
            "-w",
            str(width),
            "-h",
            str(height),
            str(svg_path),
            str(out),
        ]
        try:
            subprocess.run(cmd, check=True, capture_output=True, text=True)
        except subprocess.CalledProcessError as exc:
            detail = (exc.stderr or exc.stdout or "").strip()
            raise SystemExit(f"resvg failed ({exc.returncode}): {detail}") from exc
        with Image.open(out) as rendered:
            return rendered.convert("RGBA")


def make_squircle_mask(size: int, corner_ratio: float = 0.215) -> Image.Image:
    """Programmatic rounded-rect mask with supersampled soft edges."""
    scale = 4
    big = size * scale
    mask = Image.new("L", (big, big), 0)
    radius = max(1, int(round(big * corner_ratio)))
    ImageDraw.Draw(mask).rounded_rectangle((0, 0, big - 1, big - 1), radius=radius, fill=255)
    return mask.resize((size, size), Image.Resampling.LANCZOS)


def make_circle_mask(size: int) -> Image.Image:
    """True-circle mask with the same supersampled edge treatment as the squircle."""
    scale = 4
    big = size * scale
    mask = Image.new("L", (big, big), 0)
    ImageDraw.Draw(mask).ellipse((0, 0, big - 1, big - 1), fill=255)
    return mask.resize((size, size), Image.Resampling.LANCZOS)


def centered(art: Image.Image, size: int, ratio: float) -> Image.Image:
    layer = Image.new("RGBA", (size, size))
    width = round(size * ratio)
    height = round(width * art.height / art.width)
    scaled = art.resize((width, height), Image.Resampling.LANCZOS)
    layer.alpha_composite(scaled, ((size - width) // 2, (size - height) // 2))
    return layer


def tile(art: Image.Image, size: int, ratio: float, background: str) -> Image.Image:
    base = Image.new("RGBA", (size, size), background)
    base.alpha_composite(centered(art, size, ratio))
    return base


def launcher_background(resource: str, size: int) -> Image.Image:
    """Use the same background on legacy launchers as in the adaptive XML."""
    if resource == "@color/app_splash_background":
        colors = ET.parse(RES / "values/colors.xml")
        color = colors.find("./color[@name='app_splash_background']").text
        return Image.new("RGBA", (size, size), "#" + color[-6:])
    drawable = ET.parse(RES / (resource.removeprefix("@") + ".xml")).getroot()[0]
    if drawable.tag == "solid":
        return Image.new("RGBA", (size, size), drawable.attrib[ANDROID + "color"])
    if drawable.tag != "gradient" or drawable.attrib[ANDROID + "angle"] != "270":
        raise ValueError(f"Expected vertical gradient or solid: {resource}")
    start = ImageColor.getrgb(drawable.attrib[ANDROID + "startColor"])
    end = ImageColor.getrgb(drawable.attrib[ANDROID + "endColor"])
    gradient = Image.new("RGBA", (size, size))
    draw = ImageDraw.Draw(gradient)
    for y in range(size):
        color = tuple(round(a + (b - a) * y / (size - 1)) for a, b in zip(start, end))
        draw.line((0, y, size - 1, y), fill=color)
    return gradient


def write_android_icons(art: Image.Image) -> None:
    # 108 dp at 4x. Keep both ears inside the 66 dp adaptive safe circle.
    nodpi = RES / "drawable-nodpi"
    foreground = centered(art, 432, 0.58)
    foreground.save(nodpi / "luli_splash.png", optimize=True)
    # Themed launchers use alpha only. Cut out the eyes, star and mouth.
    light = art.convert("L").point(lambda luma: 255 if luma >= 213 else 0)
    mono = Image.new("RGBA", art.size, "white")
    mono.putalpha(ImageChops.multiply(light, art.getchannel("A")))
    centered(mono, 432, 0.58).save(nodpi / "ic_launcher_monochrome.png", optimize=True)

    for icon in sorted((RES / "mipmap-anydpi-v26").glob("ic_launcher*.xml")):
        adaptive = ET.parse(icon)
        background = adaptive.find("background").attrib[ANDROID + "drawable"]
        for folder, size in DENSITIES.items():
            base = launcher_background(background, size)
            base.alpha_composite(centered(art, size, 0.82))
            for suffix, mask in (("", make_squircle_mask(size)), ("_round", make_circle_mask(size))):
                base.putalpha(mask)
                base.save(RES / folder / f"{icon.stem}{suffix}.png", optimize=True)


def write_web_icons(art: Image.Image) -> None:
    for name, size in (("icon-192.png", 192), ("icon-512.png", 512), ("apple-touch-icon.png", 180)):
        icon = tile(art, size, 0.86, BACKGROUND)
        if name != "apple-touch-icon.png":
            icon.putalpha(make_squircle_mask(size))
        icon.save(PWA_ICONS / name, optimize=True)
    tile(art, 512, 0.76, BACKGROUND).save(PWA_ICONS / "icon-maskable-512.png", optimize=True)
    shutil.copyfile(PWA_ICONS / "icon-512.png", METADATA_ICON)
    centered(art, 512, 1).save(WEBSITE_IMG / "logo.png", optimize=True)
    master = tile(art, 1024, 0.86, BACKGROUND)
    master.putalpha(make_squircle_mask(1024))
    master.save(ROOT / "scripts/chompass_icon_master.png", optimize=True)

    tab = rasterize_svg(WEBSITE_IMG / "favicon.svg", 512, 512)
    favicon = tab.resize((64, 64), Image.Resampling.LANCZOS)
    favicon.save(WEBSITE_IMG / "favicon.png", optimize=True)
    shutil.copyfile(WEBSITE_IMG / "favicon.png", PWA_ICONS / "luli-favicon.png")
    tab.save(WEBSITE_STATIC / "favicon.ico", sizes=[(16, 16), (32, 32), (48, 48)])
    shutil.copyfile(WEBSITE_STATIC / "favicon.ico", PWA_ICONS.parent / "favicon.ico")


def main() -> None:
    build_icon_mark.main()
    art = rasterize_svg(build_icon_mark.MARK, 1200, 1040)
    write_android_icons(art)
    write_web_icons(art)
    print("Generated Luli icons for Android, PWA, website and store listing.")


if __name__ == "__main__":
    main()
