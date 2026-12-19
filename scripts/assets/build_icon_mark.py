#!/usr/bin/env python3
"""Build the site vectors from the approved 300 × 260 Luli drawing."""

from pathlib import Path
from xml.etree import ElementTree as ET

MARK = Path(__file__).with_name("chompass_icon_mark.svg")
STATIC = MARK.parents[2] / "website/static"
SVG = "http://www.w3.org/2000/svg"


def favicon(drawing: ET.Element) -> ET.Element:
    """Give the face the full width and keep the eyes visible at 16 px."""
    face = ET.fromstring(ET.tostring(drawing))
    face.remove(face.find("./{*}g[@id='body']"))
    face.set("stroke-width", "6")
    for eye in face.findall("./{*}g[@fill='#667354']/{*}ellipse"):
        eye.set("rx", "10")
        eye.set("ry", "13")
    face.set("transform", "translate(0 38)")
    return face


def main() -> None:
    ET.register_namespace("", SVG)
    drawing = ET.parse(MARK).getroot()[0]
    image = ET.tostring(drawing, encoding="unicode").strip()
    face = ET.tostring(favicon(drawing), encoding="unicode").strip()
    images = STATIC / "img"
    (images / "favicon.svg").write_text(
        f'<svg xmlns="{SVG}" viewBox="0 0 300 300">\n'
        '  <title>Luli</title>\n'
        '  <rect width="300" height="300" rx="65" fill="#39634f"/>\n'
        f'  {face}\n</svg>\n', encoding="utf-8"
    )
    # Keep the public URL used by older README links.
    (images / "ring.svg").write_bytes(MARK.read_bytes())
    (STATIC / "bimi/logo.svg").write_text(
        f'<svg xmlns="{SVG}" version="1.2" baseProfile="tiny-ps" viewBox="0 0 400 400">\n'
        '  <title>好好吃饭</title>\n'
        '  <rect width="400" height="400" fill="#f8faf6"/>\n'
        f'  <g transform="translate(50 70)">{image}</g>\n</svg>\n', encoding="utf-8"
    )
    (images / "banner.svg").write_text(
        f'<svg xmlns="{SVG}" viewBox="0 0 1200 400" role="img">\n'
        '  <title>好好吃饭</title>\n'
        '  <rect width="1200" height="400" fill="#170e16"/>\n'
        '  <text x="96" y="229" fill="#fff6ec" font-family="PingFang SC, Noto Sans CJK SC, sans-serif" '
        'font-size="80" font-weight="600">好好吃饭</text>\n'
        f'  <g transform="translate(810 70)">{image}</g>\n</svg>\n', encoding="utf-8"
    )


if __name__ == "__main__":
    main()
