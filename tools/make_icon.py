# -*- coding: utf-8 -*-
"""生成 ATAK 邮件插件图标：打开的信封 + @。

输出两套，各五个密度：
  ic_atakemail.png          应用图标：白底 + 深色图形
  ic_atakemail_toolbar.png  工具栏图标：透明底 + 白色图形，@ 为镂空
"""
import os
from PIL import Image, ImageDraw, ImageFont, ImageChops

ROOT = r"D:\Doubao\projects\ATAK-Email-Plugin\app\src\main\res"
DENSITIES = {
    "drawable-mdpi": 48,
    "drawable-hdpi": 72,
    "drawable-xhdpi": 96,
    "drawable-xxhdpi": 144,
    "drawable-xxxhdpi": 192,
}
SS = 6  # 超采样倍数

INK = (31, 31, 31)
WHITE = (255, 255, 255)
# 落点背板青色（与插件强调色一致）。
CYAN = (37, 217, 217)
# 落点背板蓝色（备用对比）。
BLUE = (66, 165, 245)

FONT_CANDIDATES = [
    r"C:\Windows\Fonts\arialbd.ttf",
    r"C:\Windows\Fonts\ARIALBD.TTF",
    r"C:\Windows\Fonts\ariblk.ttf",
    r"C:\Windows\Fonts\msyhbd.ttc",
]


def pick_font(size):
    for p in FONT_CANDIDATES:
        if os.path.exists(p):
            try:
                return ImageFont.truetype(p, size)
            except Exception:
                continue
    return ImageFont.load_default()


def draw_glyph(size, fg, bg, hollow_at=False):
    """在 size×size 画布上绘制信封+@。

    fg: 图形颜色（信封与 @）
    bg: 底色（None 表示透明）
    hollow_at: True 时 @ 从 alpha 中挖掉后返回单色图
    """
    S = size * SS
    img = Image.new("RGBA", (S, S), (0, 0, 0, 0))
    d = ImageDraw.Draw(img)

    u = S / 192.0  # 以 192 为设计基准

    def R(*v):
        return [x * u for x in v]

    # 纸片
    d.rounded_rectangle(R(52, 26, 140, 128), radius=6 * u, fill=WHITE + (255,))

    # 信封主体
    d.rounded_rectangle(R(26, 78, 166, 168), radius=10 * u, fill=fg + (255,))

    # 挖出 V 形开口（用白色，与纸片融合）
    d.polygon([tuple(R(26, 78)), tuple(R(96, 126)), tuple(R(166, 78))], fill=WHITE + (255,))

    # @ 字形
    font = pick_font(int(56 * u))
    d.text((96 * u, 62 * u), "@", font=font, fill=fg + (255,), anchor="mm")

    if hollow_at:
        # 把 @ 从 alpha 里挖掉，形成镂空
        mask = Image.new("L", (S, S), 0)
        md = ImageDraw.Draw(mask)
        md.text((96 * u, 62 * u), "@", font=font, fill=255, anchor="mm")
        # 二值化，避免抗锯齿边缘在镂空处留下白色描边
        mask = mask.point(lambda v: 255 if v >= 140 else 0)
        a = ImageChops.subtract(img.getchannel("A"), mask)
        img.putalpha(a)
        # 统一成白色
        solid = Image.new("RGBA", (S, S), WHITE + (0,))
        solid.putalpha(a)
        img = solid

    return img.resize((size, size), Image.LANCZOS)


def make_app_icon(size):
    S = size * SS
    base = Image.new("RGBA", (S, S), (0, 0, 0, 0))
    d = ImageDraw.Draw(base)
    # 白色圆角底
    d.rounded_rectangle([0, 0, S - 1, S - 1], radius=int(S * 0.20), fill=WHITE + (255,))
    glyph = draw_glyph(size, INK, WHITE, hollow_at=False)
    # 把 glyph 叠到中心（glyph 本身按 192 基准满幅，直接等比叠放）
    g = glyph.resize((int(S * 0.78), int(S * 0.78)), Image.LANCZOS)
    off = ((S - g.width) // 2, (S - g.height) // 2)
    base.alpha_composite(g, dest=off)
    return base.resize((size, size), Image.LANCZOS)


def make_marker(size, bg, fg, back_ratio=0.86, glyph_ratio=0.78):
    """地图落点专用图标。bg=None 表示透明无底；否则为圆角背板颜色。

    back_ratio: 背板占画布边长比例（<1 时四周留透明边，底板比图形小一圈）。
    glyph_ratio: 信封图形占画布边长比例。
    """
    S = size * SS
    base = Image.new("RGBA", (S, S), (0, 0, 0, 0))
    if bg is not None:
        d = ImageDraw.Draw(base)
        bw = int(S * back_ratio)
        x0 = (S - bw) // 2
        y0 = (S - bw) // 2
        d.rounded_rectangle([x0, y0, x0 + bw - 1, y0 + bw - 1], radius=int(bw * 0.24), fill=bg + (255,))
    glyph = draw_glyph(size, fg, None, hollow_at=False)
    g = glyph.resize((int(S * glyph_ratio), int(S * glyph_ratio)), Image.LANCZOS)
    off = ((S - g.width) // 2, (S - g.height) // 2)
    base.alpha_composite(g, dest=off)
    return base.resize((size, size), Image.LANCZOS)


def main():
    for folder, size in DENSITIES.items():
        out = os.path.join(ROOT, folder)
        os.makedirs(out, exist_ok=True)

        app_icon = make_app_icon(size)
        app_icon.save(os.path.join(out, "ic_atakemail.png"))

        # 地图落点对比图：透明无底 / 青色背板 / 蓝色背板（背板内缩一圈）。
        make_marker(size, None, INK).save(os.path.join(out, "ic_marker_clear.png"))
        make_marker(size, CYAN, INK).save(os.path.join(out, "ic_marker_cyan.png"))
        make_marker(size, BLUE, INK).save(os.path.join(out, "ic_marker_blue.png"))

        bar = draw_glyph(size, WHITE, None, hollow_at=True)
        bar.save(os.path.join(out, "ic_atakemail_toolbar.png"))

        print(folder, size, "ok")


if __name__ == "__main__":
    main()