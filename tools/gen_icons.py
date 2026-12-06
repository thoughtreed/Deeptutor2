"""生成 Android 启动图标（品牌图形取自 DeepTutor 官方 color-logo.png，Apache-2.0）。"""
import os
from PIL import Image, ImageDraw

SRC = r"C:\Users\Administrator\dt\DeepTutor-main\web\public\brand\color-logo.png"
RES = r"C:\Users\Administrator\dt-android\app\src\main\res"

# 传统图标（API < 26）：白色圆角底 + 品牌图形
LEGACY = {"mdpi": 48, "hdpi": 72, "xhdpi": 96, "xxhdpi": 144, "xxxhdpi": 192}
# 自适应图标前景（API >= 26）：108dp 画布，图形放在 66dp 安全区内
ADAPTIVE = {"mdpi": 108, "hdpi": 162, "xhdpi": 216, "xxhdpi": 324, "xxxhdpi": 432}

WHITE = (255, 255, 255, 255)


def load_mark():
    im = Image.open(SRC).convert("RGBA")
    bbox = im.getbbox()
    if bbox:
        im = im.crop(bbox)
    return im


def rounded_bg(size, radius_ratio=0.22):
    img = Image.new("RGBA", (size, size), (0, 0, 0, 0))
    d = ImageDraw.Draw(img)
    r = int(size * radius_ratio)
    d.rounded_rectangle([0, 0, size - 1, size - 1], radius=r, fill=WHITE)
    return img


def circle_bg(size):
    img = Image.new("RGBA", (size, size), (0, 0, 0, 0))
    d = ImageDraw.Draw(img)
    d.ellipse([0, 0, size - 1, size - 1], fill=WHITE)
    return img


def paste_mark(canvas, mark, ratio):
    target = int(canvas.size[0] * ratio)
    w, h = mark.size
    scale = target / max(w, h)
    new = (max(1, int(w * scale)), max(1, int(h * scale)))
    m = mark.resize(new, Image.LANCZOS)
    x = (canvas.size[0] - new[0]) // 2
    y = (canvas.size[1] - new[1]) // 2
    canvas.alpha_composite(m, (x, y))
    return canvas


def main():
    mark = load_mark()
    for dpi, size in LEGACY.items():
        d = os.path.join(RES, f"mipmap-{dpi}")
        os.makedirs(d, exist_ok=True)
        paste_mark(rounded_bg(size), mark, 0.74).save(os.path.join(d, "ic_launcher.png"))
        paste_mark(circle_bg(size), mark, 0.66).save(os.path.join(d, "ic_launcher_round.png"))
    for dpi, size in ADAPTIVE.items():
        d = os.path.join(RES, f"mipmap-{dpi}")
        os.makedirs(d, exist_ok=True)
        fg = Image.new("RGBA", (size, size), (0, 0, 0, 0))
        paste_mark(fg, mark, 0.58).save(os.path.join(d, "ic_launcher_foreground.png"))
    # 文档/商店用的大图
    os.makedirs(r"C:\Users\Administrator\dt-android\store", exist_ok=True)
    paste_mark(rounded_bg(512), mark, 0.74).save(
        r"C:\Users\Administrator\dt-android\store\icon-512.png")
    print("icons generated")


if __name__ == "__main__":
    main()
