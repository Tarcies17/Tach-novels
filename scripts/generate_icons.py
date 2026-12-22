"""Generate crisp 192x192 app icons for all 5 Tachimanga light novel extensions."""
import os
import struct
import zlib
import math

try:
    from PIL import Image, ImageDraw, ImageFont
    HAS_PIL = True
except ImportError:
    HAS_PIL = False

ICONS = [
    ("src/zh/bilinovel/res/mipmap-xxxhdpi/ic_launcher.png", (0xFB, 0x72, 0x99), (0xE8, 0x45, 0x77), "哔哩", "NOVEL"),
    ("src/zh/lightnovel/res/mipmap-xxxhdpi/ic_launcher.png",(0x0E, 0xA5, 0xE9), (0x02, 0x84, 0xC7), "轻国", "LN.FUN"),
    ("src/zh/lnovel/res/mipmap-xxxhdpi/ic_launcher.png",    (0x10, 0xB9, 0x81), (0x05, 0x96, 0x69), "轻百科", "LNOVEL"),
    ("src/zh/wenku8/res/mipmap-xxxhdpi/ic_launcher.png",    (0x3B, 0x82, 0xF6), (0x1D, 0x4E, 0xD8), "文库", "WENKU8"),
    ("src/zh/esjzone/res/mipmap-xxxhdpi/ic_launcher.png",   (0x10, 0xB9, 0x81), (0x04, 0x78, 0x57), "ESJ", "ZONE"),
    ("src/zh/hikarinagi/res/mipmap-xxxhdpi/ic_launcher.png",(0x8B, 0x5C, 0xF6), (0x5B, 0x21, 0xB6), "光凪", "HIKARI"),
    ("src/zh/biliwenku/res/mipmap-xxxhdpi/ic_launcher.png", (0xEC, 0x48, 0x99), (0xDB, 0x27, 0x77), "哔哩文库", "BILIWK"),
    ("src/zh/wowenku/res/mipmap-xxxhdpi/ic_launcher.png",   (0x25, 0x63, 0xEB), (0x1E, 0x40, 0xAF), "神凑", "WOWENKU"),
    ("src/zh/sfacg/res/mipmap-xxxhdpi/ic_launcher.png",     (0xF9, 0x73, 0x16), (0xC2, 0x41, 0x0C), "菠萝包", "SFACG"),
    ("src/zh/piaotia/res/mipmap-xxxhdpi/ic_launcher.png",   (0x06, 0xB6, 0xD4), (0x0E, 0x74, 0x90), "飘天", "PIAOTIA"),
    ("src/zh/quanben/res/mipmap-xxxhdpi/ic_launcher.png",   (0x14, 0xB8, 0xA6), (0x0F, 0x76, 0x6E), "全本", "QUANBEN"),
    ("src/zh/faloo/res/mipmap-xxxhdpi/ic_launcher.png",     (0xEF, 0x44, 0x44), (0xB9, 0x1C, 0x1C), "飞卢", "FALOO"),
    ("src/ja/syosetu/res/mipmap-xxxhdpi/ic_launcher.png",   (0xF5, 0x9E, 0x0B), (0xB4, 0x53, 0x09), "なろう", "SYOSETU"),
    ("src/ja/kakuyomu/res/mipmap-xxxhdpi/ic_launcher.png",  (0x0E, 0xA5, 0xE9), (0x03, 0x69, 0xA1), "カクヨム", "KAKUYOMU"),
    ("src/ja/alphapolis/res/mipmap-xxxhdpi/ic_launcher.png",(0x63, 0x66, 0xF1), (0x43, 0x38, 0xCA), "アルファ", "ALPHA"),
    ("src/ja/noveldays/res/mipmap-xxxhdpi/ic_launcher.png", (0xEC, 0x48, 0x99), (0xBE, 0x18, 0x5D), "DAYS", "NOVEL"),
]

def write_png_rgba(path, w, h, rgba):
    os.makedirs(os.path.dirname(path), exist_ok=True)
    raw = bytearray()
    for y in range(h):
        raw.append(0)
        row_start = y * w * 4
        raw.extend(rgba[row_start:row_start + w * 4])
    def chunk(tag, data):
        return struct.pack(">I", len(data)) + tag + data + struct.pack(">I", zlib.crc32(tag + data) & 0xFFFFFFFF)
    ihdr = struct.pack(">IIBBBBB", w, h, 8, 6, 0, 0, 0)
    png = b"\x89PNG\r\n\x1a\n" + chunk(b"IHDR", ihdr) + chunk(b"IDAT", zlib.compress(bytes(raw), 6)) + chunk(b"IEND", b"")
    with open(path, "wb") as f:
        f.write(png)

def make_icon_fallback(path, c1, c2):
    w = h = 192
    r = 38
    rgba = bytearray(w * h * 4)
    for y in range(h):
        t = y / (h - 1)
        cr = int(c1[0] + (c2[0] - c1[0]) * t)
        cg = int(c1[1] + (c2[1] - c1[1]) * t)
        cb = int(c1[2] + (c2[2] - c1[2]) * t)
        for x in range(w):
            # Rounded square SDF
            dx = max(abs(x - w / 2) - (w / 2 - r - 4), 0)
            dy = max(abs(y - h / 2) - (h / 2 - r - 4), 0)
            dist = math.hypot(dx, dy) - r
            a = int(max(0.0, min(1.0, 0.5 - dist)) * 255)
            o = (y * w + x) * 4
            # Draw crisp minimalist open-book emblem in center
            in_book = (44 <= x <= 148 and 52 <= y <= 140)
            spine = (94 <= x <= 98 and 52 <= y <= 140)
            border = in_book and (x < 52 or x > 140 or y < 60 or y > 132 or spine)
            lines = in_book and not border and (
                (y in range(74, 80) or y in range(92, 98) or y in range(110, 116))
                and ((58 <= x <= 86) or (106 <= x <= 134))
            )
            if border or lines:
                rgba[o:o+4] = bytes((255, 255, 255, a))
            else:
                rgba[o:o+4] = bytes((cr, cg, cb, a))
    write_png_rgba(path, w, h, rgba)

def make_icon_pil(path, c1, c2, title, sub):
    os.makedirs(os.path.dirname(path), exist_ok=True)
    w = h = 192
    img = Image.new("RGBA", (w, h), (0, 0, 0, 0))
    draw = ImageDraw.Draw(img)
    # Gradient background
    grad = Image.new("RGBA", (w, h))
    gpx = grad.load()
    for y in range(h):
        t = y / (h - 1)
        col = (
            int(c1[0] + (c2[0] - c1[0]) * t),
            int(c1[1] + (c2[1] - c1[1]) * t),
            int(c1[2] + (c2[2] - c1[2]) * t),
            255,
        )
        for x in range(w):
            gpx[x, y] = col
    mask = Image.new("L", (w, h), 0)
    mdraw = ImageDraw.Draw(mask)
    mdraw.rounded_rectangle([6, 6, w - 7, h - 7], radius=38, fill=255)
    img.paste(grad, (0, 0), mask)
    draw = ImageDraw.Draw(img)
    # Subtle inner border
    draw.rounded_rectangle([14, 14, w - 15, h - 15], radius=30, outline=(255, 255, 255, 70), width=3)

    font_path = None
    for cand in [r"C:\Windows\Fonts\msyhbd.ttc", r"C:\Windows\Fonts\Dengb.ttf", r"C:\Windows\Fonts\simhei.ttf"]:
        if os.path.exists(cand):
            font_path = cand
            break

    main_size = 54 if len(title) <= 2 else (44 if len(title) == 3 else 36)
    f_main = ImageFont.truetype(font_path, main_size) if font_path else ImageFont.load_default()
    f_sub = ImageFont.truetype(font_path, 20) if font_path else ImageFont.load_default()

    bb = draw.textbbox((0, 0), title, font=f_main)
    tw, th = bb[2] - bb[0], bb[3] - bb[1]
    draw.text(((w - tw) / 2 - bb[0], 46 - bb[1]), title, fill=(255, 255, 255, 255), font=f_main)

    # Small book bar accent
    draw.rounded_rectangle([54, 120, 138, 125], radius=2, fill=(255, 255, 255, 180))

    sb = draw.textbbox((0, 0), sub, font=f_sub)
    sw = sb[2] - sb[0]
    draw.text(((w - sw) / 2 - sb[0], 136 - sb[1]), sub, fill=(255, 255, 255, 225), font=f_sub)

    img.save(path, "PNG")

for rel, c1, c2, title, sub in ICONS:
    full = os.path.join(r"d:\anti", rel)
    if HAS_PIL:
        make_icon_pil(full, c1, c2, title, sub)
    else:
        make_icon_fallback(full, c1, c2)
    print("Generated", full, "(PIL=" + str(HAS_PIL) + ")")
