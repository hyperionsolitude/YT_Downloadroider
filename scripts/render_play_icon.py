#!/usr/bin/env python3
"""Renders the app's adaptive launcher icon to a 512x512 PNG for the Play listing.

Pure stdlib: parses the vector drawable XML, rasterizes the paths with 4x
supersampling and writes an RGBA PNG. Run from the repo root:

    python3 scripts/render_play_icon.py
"""

import math
import re
import struct
import xml.etree.ElementTree as ET
import zlib
from pathlib import Path

ANDROID = "{http://schemas.android.com/apk/res/android}"
ROOT = Path(__file__).resolve().parent.parent
FOREGROUND = ROOT / "app/src/main/res/drawable/ic_launcher_foreground.xml"
COLORS = ROOT / "app/src/main/res/values/colors.xml"
OUT = ROOT / "docs/play/assets/play-icon-512.png"
FEATURE_OUT = ROOT / "docs/play/assets/play-feature-graphic-1024x500.png"
SIZE = 512
SS = 4  # supersampling factor

TOKEN = re.compile(r"([MmLlCcAaZz])|(-?\d*\.?\d+(?:[eE][-+]?\d+)?)")


def tokens(path):
    for m in TOKEN.finditer(path):
        yield m.group(0)


def parse_path(d):
    """Returns a list of subpaths (lists of (x, y) points) for M/L/C/A/Z."""
    items = list(tokens(d))
    i = 0
    pts = []
    subpaths = []
    cur = (0.0, 0.0)
    start = (0.0, 0.0)
    cmd = None

    def num():
        nonlocal i
        v = float(items[i])
        i += 1
        return v

    def flush():
        if len(pts) > 1:
            subpaths.append(list(pts))
        pts.clear()

    while i < len(items):
        tok = items[i]
        if tok.isalpha():
            cmd = tok
            i += 1
        if cmd in ("M", "m"):
            x, y = num(), num()
            if cmd == "m":
                x, y = cur[0] + x, cur[1] + y
            flush()
            cur = (x, y)
            start = cur
            pts.append(cur)
            cmd = "L" if cmd == "M" else "l"
        elif cmd in ("L", "l"):
            x, y = num(), num()
            if cmd == "l":
                x, y = cur[0] + x, cur[1] + y
            cur = (x, y)
            pts.append(cur)
        elif cmd in ("C", "c"):
            pts_in = [num() for _ in range(6)]
            if cmd == "c":
                pts_in = [pts_in[k] + (cur[0] if k % 2 == 0 else cur[1]) for k in range(6)]
            p0 = cur
            p1, p2, p3 = (pts_in[0], pts_in[1]), (pts_in[2], pts_in[3]), (pts_in[4], pts_in[5])
            steps = 24
            for s in range(1, steps + 1):
                t = s / steps
                mt = 1 - t
                x = mt**3 * p0[0] + 3 * mt**2 * t * p1[0] + 3 * mt * t**2 * p2[0] + t**3 * p3[0]
                y = mt**3 * p0[1] + 3 * mt**2 * t * p1[1] + 3 * mt * t**2 * p2[1] + t**3 * p3[1]
                pts.append((x, y))
            cur = p3
        elif cmd in ("A", "a"):
            rx, ry, rot = num(), num(), num()
            large, sweep = int(num()), int(num())
            x, y = num(), num()
            if cmd == "a":
                x, y = cur[0] + x, cur[1] + y
            arc(pts, cur, rx, ry, rot, large, sweep, (x, y))
            cur = (x, y)
        elif cmd in ("Z", "z"):
            if pts:
                pts.append(start)
                flush()
            cur = start
            cmd = None
        else:
            i += 1
    flush()
    return subpaths


def arc(pts, p0, rx, ry, phi_deg, large, sweep, p1):
    """SVG endpoint -> center parameterization, sampled into pts."""
    if rx == 0 or ry == 0:
        pts.append(p1)
        return
    phi = math.radians(phi_deg)
    cosphi, sinphi = math.cos(phi), math.sin(phi)
    dx, dy = (p0[0] - p1[0]) / 2, (p0[1] - p1[1]) / 2
    x1 = cosphi * dx + sinphi * dy
    y1 = -sinphi * dx + cosphi * dy
    rx, ry = abs(rx), abs(ry)
    lam = x1 * x1 / (rx * rx) + y1 * y1 / (ry * ry)
    if lam > 1:
        s = math.sqrt(lam)
        rx, ry = rx * s, ry * s
    sign = -1 if large == sweep else 1
    coef = sign * math.sqrt(max(0.0, (rx * rx * ry * ry - rx * rx * y1 * y1 - ry * ry * x1 * x1) /
                                (rx * rx * y1 * y1 + ry * ry * x1 * x1)))
    cx1 = coef * rx * y1 / ry
    cy1 = -coef * ry * x1 / rx
    cx = cosphi * cx1 - sinphi * cy1 + (p0[0] + p1[0]) / 2
    cy = sinphi * cx1 + cosphi * cy1 + (p0[1] + p1[1]) / 2

    def angle(ux, uy, vx, vy):
        dot = ux * vx + uy * vy
        norm = math.hypot(ux, uy) * math.hypot(vx, vy)
        a = math.acos(max(-1.0, min(1.0, dot / norm))) if norm else 0.0
        return -a if ux * vy - uy * vx < 0 else a

    theta1 = angle(1, 0, (x1 - cx1) / rx, (y1 - cy1) / ry)
    theta2 = angle((x1 - cx1) / rx, (y1 - cy1) / ry, (-x1 - cx1) / rx, (-y1 - cy1) / ry)
    if not sweep and theta2 > 0:
        theta2 -= 2 * math.pi
    elif sweep and theta2 < 0:
        theta2 += 2 * math.pi

    steps = max(8, int(abs(theta2) / (math.pi / 36)))
    for s in range(1, steps + 1):
        t = theta1 + (theta2) * s / steps
        x = cosphi * rx * math.cos(t) - sinphi * ry * math.sin(t) + cx
        y = sinphi * rx * math.cos(t) + cosphi * ry * math.sin(t) + cy
        pts.append((x, y))


def fill_polygon(mask, points, width, height):
    """Scanline fill (even-odd) into a bytearray mask."""
    if len(points) < 3:
        return
    ys = [p[1] for p in points]
    y_min = max(0, int(math.floor(min(ys))))
    y_max = min(height - 1, int(math.ceil(max(ys))))
    n = len(points)
    for y in range(y_min, y_max + 1):
        sy = y + 0.5
        xs = []
        for k in range(n):
            x0, y0 = points[k]
            x1, y1 = points[(k + 1) % n]
            if (y0 <= sy < y1) or (y1 <= sy < y0):
                xs.append(x0 + (sy - y0) * (x1 - x0) / (y1 - y0))
        xs.sort()
        for a, b in zip(xs[0::2], xs[1::2]):
            x_start = max(0, int(math.ceil(a - 0.5)))
            x_end = min(width - 1, int(math.floor(b - 0.5)))
            for x in range(x_start, x_end + 1):
                mask[y * width + x] = 255


def write_png(path, width, height, rgba):
    raw = b"".join(b"\x00" + bytes(rgba[y * width * 4:(y + 1) * width * 4]) for y in range(height))

    def chunk(tag, data):
        return struct.pack(">I", len(data)) + tag + data + struct.pack(">I", zlib.crc32(tag + data) & 0xFFFFFFFF)

    png = (b"\x89PNG\r\n\x1a\n" +
           chunk(b"IHDR", struct.pack(">IIBBBBB", width, height, 8, 6, 0, 0, 0)) +
           chunk(b"IDAT", zlib.compress(raw, 9)) +
           chunk(b"IEND", b""))
    path.parent.mkdir(parents=True, exist_ok=True)
    path.write_bytes(png)


def load_icon():
    colors = ET.parse(COLORS).getroot()
    bg = "#E53935"
    for color in colors.iter("color"):
        if color.attrib.get("name") == "ic_launcher_background":
            bg = color.text.strip()
    r0, g0, b0 = (int(bg[i:i + 2], 16) for i in (1, 3, 5))

    tree = ET.parse(FOREGROUND).getroot()
    paths = []
    scale, pivot = 1.0, (54.0, 54.0)
    for group in tree.iter():
        if group.tag.endswith("group"):
            scale = float(group.attrib.get(ANDROID + "scaleX", scale))
            pivot = (float(group.attrib.get(ANDROID + "pivotX", pivot[0])),
                     float(group.attrib.get(ANDROID + "pivotY", pivot[1])))
        if group.tag.endswith("path"):
            paths.append(group.attrib[ANDROID + "pathData"])
    return (r0, g0, b0), paths, scale, pivot


def render_icon():
    (r0, g0, b0), paths, scale, pivot = load_icon()
    big = SIZE * SS
    scale_factor = big / 108.0
    mask = bytearray(big * big)
    for d in paths:
        for sub in parse_path(d):
            pts = [(((x - pivot[0]) * scale + pivot[0]) * scale_factor,
                    ((y - pivot[1]) * scale + pivot[1]) * scale_factor) for x, y in sub]
            fill_polygon(mask, pts, big, big)

    rgba = bytearray(SIZE * SIZE * 4)
    for y in range(SIZE):
        for x in range(SIZE):
            total = 0
            for dy in range(SS):
                row = (y * SS + dy) * big
                for dx in range(SS):
                    total += mask[row + x * SS + dx]
            alpha = total // (SS * SS)
            i = (y * SIZE + x) * 4
            if alpha:
                rgba[i:i + 4] = bytes((255, 255, 255, alpha))
            else:
                rgba[i:i + 4] = bytes((r0, g0, b0, 255))

    write_png(OUT, SIZE, SIZE, rgba)
    print(f"wrote {OUT}")


def render_feature():
    """1024x500 Play feature graphic: brand gradient with the note centred."""
    (r0, g0, b0), paths, scale, pivot = load_icon()
    width, height, ss = 1024, 500, 2
    big_w, big_h = width * ss, height * ss
    scale_factor = (big_w * 0.42) / 108.0
    cx, cy = big_w / 2, big_h / 2
    mask = bytearray(big_w * big_h)
    for d in paths:
        for sub in parse_path(d):
            pts = [
                (cx + ((x - pivot[0]) * scale + pivot[0] - 54) * scale_factor,
                 cy + ((y - pivot[1]) * scale + pivot[1] - 54) * scale_factor)
                for x, y in sub
            ]
            fill_polygon(mask, pts, big_w, big_h)

    rgba = bytearray(width * height * 4)
    top = (229, 57, 53)
    bottom = (140, 20, 20)
    for y in range(height):
        t = y / (height - 1)
        base = tuple(int(top[k] + (bottom[k] - top[k]) * t) for k in range(3))
        for x in range(width):
            total = 0
            for dy in range(ss):
                row = (y * ss + dy) * big_w
                for dx in range(ss):
                    total += mask[row + x * ss + dx]
            alpha = total // (ss * ss)
            i = (y * width + x) * 4
            if alpha:
                rgba[i:i + 4] = bytes((255, 255, 255, alpha))
            else:
                rgba[i:i + 4] = bytes((*base, 255))

    write_png(FEATURE_OUT, width, height, rgba)
    print(f"wrote {FEATURE_OUT}")


def main():
    render_icon()
    render_feature()


if __name__ == "__main__":
    main()
