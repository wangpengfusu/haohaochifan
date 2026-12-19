#!/usr/bin/env python3
"""Check shared palette tokens and Luli artwork across clients (stdlib only)."""

from __future__ import annotations

import re
import sys
from pathlib import Path
from xml.etree import ElementTree as ET

ROOT = Path(__file__).resolve().parent.parent

PALETTE = ROOT / "android/app/src/main/java/app/chompass/ui/theme/BrandPalette.kt"
PWA_CSS = ROOT / "web/app/css/main.css"
PWA = ROOT / "web/app"
RES = ROOT / "android/app/src/main/res"
SITE_CSS = ROOT / "website/assets/css/main.css"
SITE_MARK = ROOT / "website/layouts/partials/mark.html"

failures: list[str] = []


def read(path: Path) -> str:
    if not path.exists():
        failures.append(f"missing file: {path.relative_to(ROOT)}")
        return ""
    return path.read_text(encoding="utf-8")


def hex6(value: str) -> str:
    value = value.strip().lstrip("#").upper()
    if not re.fullmatch(r"[0-9A-F]{6}", value):
        raise ValueError(f"not a 6-digit hex colour: {value!r}")
    return value


def kotlin_val(source: str, name: str) -> str | None:
    match = re.search(rf"val {re.escape(name)} = Color\(0xFF([0-9A-Fa-f]{{6}})\)", source)
    return hex6(match.group(1)) if match else None


def css_blocks(source: str, selector: str) -> list[str]:
    """Bodies of every rule whose selector matches exactly (brace-balanced)."""
    bodies: list[str] = []
    needle = f"{selector} {{"
    start = 0
    while True:
        at = source.find(needle, start)
        if at == -1:
            return bodies
        depth = 0
        i = at + len(needle) - 1
        while i < len(source):
            if source[i] == "{":
                depth += 1
            elif source[i] == "}":
                depth -= 1
                if depth == 0:
                    bodies.append(source[at + len(needle):i])
                    start = i + 1
                    break
            i += 1
        else:
            return bodies


def css_value(body: str, prop: str) -> str | None:
    value = re.search(rf"--{re.escape(prop)}:\s*([^;]+);", body)
    return value.group(1).strip() if value else None


def css_root_value(source: str, selector: str, prop: str) -> str | None:
    blocks = css_blocks(source, selector)
    return css_value(blocks[0], prop) if blocks else None


def css_accent_value(source: str, accent: str, prop: str) -> str | None:
    return css_root_value(source, f':root[data-accent="{accent}"]', prop)


def expect(label: str, actual: str | None, expected: str) -> None:
    if actual is None:
        failures.append(f"{label}: not found")
    elif hex6(actual) != hex6(expected):
        failures.append(f"{label}: {actual} != {expected}")


def check_icons() -> None:
    for page in ("index.html", "demo.html", "companion-review.html"):
        if 'href="./icons/luli-favicon.png"' not in read(PWA / page):
            failures.append(f"{page}: expected the Luli favicon")
    if "img/logo.png" not in read(SITE_MARK):
        failures.append("Website header must use the Luli logo")

    for app_file, other in (
        ("icons/luli.png", RES / "drawable-nodpi/luli_mascot.png"),
        ("icons/luli-favicon.png", ROOT / "website/static/img/favicon.png"),
        ("favicon.ico", ROOT / "website/static/favicon.ico"),
        ("icons/icon-512.png", ROOT / "metadata/en-US/images/icon.png"),
    ):
        app_asset = PWA / app_file
        if not app_asset.is_file() or not other.is_file() or app_asset.read_bytes() != other.read_bytes():
            failures.append(f"{app_file}: missing or different from {other.relative_to(ROOT)}")

    drawable = "{http://schemas.android.com/apk/res/android}drawable"
    for icon in (RES / "mipmap-anydpi-v26").glob("ic_launcher*.xml"):
        adaptive = ET.parse(icon)
        for layer, name in (("foreground", "luli_splash"), ("monochrome", "ic_launcher_monochrome")):
            node = adaptive.find(layer)
            if node is None or node.get(drawable) != f"@drawable/{name}":
                failures.append(f"{icon.name}: expected {name} on {layer}")


def main() -> int:
    palette_src = read(PALETTE)
    pwa_css = read(PWA_CSS)
    site_css = read(SITE_CSS)
    check_icons()

    palette = {
        name: value
        for name in (
            "Peach200",
            "Peach300",
            "Peach400",
            "Peach700",
            "PeachAccent",
            "Fig300",
            "Fig500",
            "Fig600",
            "Fig900",
            "Ink",
            "Cream",
            "Blush",
            "Plum",
        )
        if (value := kotlin_val(palette_src, name))
    }

    required = {
        "Peach200",
        "Peach300",
        "Peach400",
        "Peach700",
        "PeachAccent",
        "Fig300",
        "Fig500",
        "Fig600",
        "Fig900",
        "Ink",
        "Cream",
        "Blush",
        "Plum",
    }
    missing = required - palette.keys()
    for name in sorted(missing):
        failures.append(f"BrandPalette.{name}: missing from {PALETTE.relative_to(ROOT)}")

    # --- PWA accent roles ---------------------------------------------------
    if palette:
        expect(
            "PWA --teal (plum fill)",
            css_accent_value(pwa_css, "plum", "teal"),
            palette["Fig300"],
        )
        expect(
            "PWA --teal-deep (plum)",
            css_accent_value(pwa_css, "plum", "teal-deep"),
            palette["Fig600"],
        )
        expect(
            "PWA --accent-light (plum)",
            css_accent_value(pwa_css, "plum", "accent-light"),
            palette["Fig500"],
        )
        expect(
            "PWA --accent-light (peach)",
            css_accent_value(pwa_css, "peach", "accent-light"),
            palette["PeachAccent"],
        )
        expect(
            "PWA --teal (peach fill)",
            css_accent_value(pwa_css, "peach", "teal"),
            palette["Peach400"],
        )
        # The light theme is duplicated (media query + explicit attribute); pin both.
        light_blocks = css_blocks(pwa_css, ':root:not([data-theme="dark"])') + css_blocks(
            pwa_css, ':root[data-theme="light"]'
        )
        if len(light_blocks) != 2:
            failures.append(f"PWA light theme: expected 2 light blocks, found {len(light_blocks)}")
        for index, body in enumerate(light_blocks, start=1):
            expect(
                f"PWA light block {index} --brand-peach",
                css_value(body, "brand-peach"),
                palette["Peach700"],
            )
            expect(f"PWA light block {index} --focus", css_value(body, "focus"), "316B52")
    # --- site --------------------------------------------------------------
    if palette:
        expect("site --brand-peach", css_root_value(site_css, ":root", "brand-peach"), palette["Peach300"])
        expect("site --teal", css_root_value(site_css, ":root", "teal"), palette["Fig300"])
    if failures:
        print("Brand token check FAILED:", file=sys.stderr)
        for failure in failures:
            print(f"  - {failure}", file=sys.stderr)
        return 1
    print("Brand tokens OK (Kotlin / PWA / site)")
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
