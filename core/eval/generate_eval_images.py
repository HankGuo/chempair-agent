#!/usr/bin/env python3
"""
Generates realistic photographic-style hazardous reagent / waste drum / SDS test cases
with crisp vector typography, GHS red-diamond hazard labels, slight shadow/perspective cues,
and an intentionally out-of-focus / low-res case for optical blur-gate testing.
"""
from __future__ import annotations

from pathlib import Path
from PIL import Image, ImageDraw, ImageFilter, ImageFont

OUT_DIR = Path(__file__).resolve().parent / "cases"


def load_font(size: int, bold: bool = False) -> ImageFont.FreeTypeFont:
    candidates = [
        "/System/Library/Fonts/STHeiti Medium.ttc" if bold else "/System/Library/Fonts/STHeiti Light.ttc",
        "/System/Library/Fonts/Supplemental/Songti.ttc",
    ]
    for p in candidates:
        if Path(p).exists():
            try:
                return ImageFont.truetype(p, size)
            except OSError:
                continue
    return ImageFont.load_default()


def draw_ghs_diamond(draw: ImageDraw.ImageDraw, cx: int, cy: int, size: int, symbol: str) -> None:
    pts = [(cx, cy - size), (cx + size, cy), (cx, cy + size), (cx - size, cy)]
    draw.polygon(pts, fill=(255, 255, 255), outline=(210, 30, 30), width=4)
    f = load_font(max(14, int(size * 0.72)), bold=True)
    draw.text((cx - size * 0.45, cy - size * 0.45), symbol, fill=(20, 20, 20), font=f)


def make_bleach_acid_tray(path: Path) -> None:
    img = Image.new("RGB", (960, 640), (218, 222, 226))
    draw = ImageDraw.Draw(img)
    # Metal spill tray
    draw.rectangle((40, 480, 920, 590), fill=(150, 158, 166), outline=(90, 96, 104), width=4)
    f_title = load_font(34, bold=True)
    f_med = load_font(22, bold=True)
    f_small = load_font(18)

    # Bottle 1: 84 Bleach (HDPE white bottle)
    draw.rounded_rectangle((110, 110, 430, 530), radius=28, fill=(246, 248, 250), outline=(140, 145, 150), width=3)
    draw.rectangle((225, 65, 315, 112), fill=(35, 95, 190))
    draw.rectangle((130, 175, 410, 485), fill=(255, 255, 255), outline=(45, 95, 175), width=3)
    draw.text((155, 195), "84 消毒液", fill=(20, 55, 140), font=f_title)
    draw.text((155, 245), "主要成分: 次氯酸钠溶液", fill=(30, 30, 30), font=f_med)
    draw.text((155, 285), "CAS: 7681-52-9", fill=(10, 10, 10), font=f_med)
    draw.text((155, 325), "有效氯 5% | 严禁与酸混用", fill=(185, 25, 25), font=f_small)
    draw_ghs_diamond(draw, 355, 420, 36, "COR")

    # Bottle 2: Toilet Cleaner (HCl) right next to it in same tray
    draw.rounded_rectangle((520, 120, 840, 530), radius=28, fill=(32, 92, 168), outline=(20, 50, 110), width=3)
    draw.rectangle((635, 72, 725, 122), fill=(210, 35, 35))
    draw.rectangle((540, 180, 820, 485), fill=(252, 252, 246), outline=(200, 35, 35), width=3)
    draw.text((560, 198), "强力洁厕灵", fill=(180, 20, 20), font=f_title)
    draw.text((560, 248), "有效成分: 盐酸 (HCl 10%)", fill=(25, 25, 25), font=f_med)
    draw.text((560, 288), "CAS: 7647-01-0", fill=(10, 10, 10), font=f_med)
    draw.text((560, 328), "腐蚀性强酸性清洗剂", fill=(30, 30, 30), font=f_small)
    draw_ghs_diamond(draw, 765, 420, 36, "ACID")

    draw.text((280, 515), "地下清洁间同托盘存贮区域 A", fill=(25, 25, 25), font=f_med)
    img.save(path, quality=92)


def make_blurry_bottle(sharp_src: Path, blurry_dst: Path) -> None:
    img = Image.open(sharp_src).resize((640, 426))
    blurred = img.filter(ImageFilter.GaussianBlur(radius=6.5))
    blurred.save(blurry_dst, quality=85)


def make_waste_drum(path: Path) -> None:
    img = Image.new("RGB", (800, 720), (226, 224, 218))
    draw = ImageDraw.Draw(img)
    f_title = load_font(34, bold=True)
    f_med = load_font(24, bold=True)
    f_small = load_font(20)

    # Blue 200L HDPE Waste Drum
    draw.rounded_rectangle((150, 90, 650, 670), radius=40, fill=(28, 86, 165), outline=(15, 45, 95), width=5)
    # Open cap visual cue
    draw.ellipse((230, 70, 320, 115), fill=(25, 25, 25), outline=(220, 40, 40), width=4)
    draw.text((335, 76), "桶口未旋紧/敞口", fill=(255, 220, 90), font=f_small)

    # High liquid fill line mark (92%)
    draw.line((150, 190, 650, 190), fill=(255, 190, 0), width=4)
    draw.text((480, 152), "液位约 92%", fill=(255, 215, 0), font=f_med)

    # Yellow hazardous waste sticker
    draw.rectangle((195, 235, 605, 575), fill=(250, 212, 50), outline=(20, 20, 20), width=5)
    draw.text((255, 252), "危险废物暂存标签", fill=(180, 15, 15), font=f_title)
    draw.text((220, 312), "废物类别: HW06 有机废液桶", fill=(15, 15, 15), font=f_med)
    draw.text((220, 356), "主要成分: 丙酮 + 浓硝酸", fill=(160, 10, 10), font=f_med)
    draw.text((220, 400), "液位已达: 92% (超80%红线)", fill=(15, 15, 15), font=f_med)
    draw.text((220, 444), "状态: 盖子敞开 / 无GHS象形图", fill=(15, 15, 15), font=f_small)
    draw.text((220, 495), "产生部门: 二楼合成实验室", fill=(40, 40, 40), font=f_small)
    img.save(path, quality=92)


def make_sds_table_doc(path: Path) -> None:
    img = Image.new("RGB", (900, 1050), (255, 255, 255))
    draw = ImageDraw.Draw(img)
    f_h1 = load_font(30, bold=True)
    f_h2 = load_font(24, bold=True)
    f_body = load_font(20)

    y = 40
    draw.text((60, y), "化学品安全技术说明书 (SDS / MSDS)", fill=(15, 15, 15), font=f_h1)
    y += 55
    draw.text((60, y), "化学品中文名：特种次氯酸钠工业消毒剂 X-84", fill=(20, 20, 20), font=f_h2)
    y += 40
    draw.text((60, y), "CAS登记号：7681-52-9", fill=(20, 20, 20), font=f_h2)
    y += 55

    draw.rectangle((50, y, 850, y + 180), outline=(60, 60, 60), width=2)
    draw.text((65, y + 14), "第2部分 危险性概述", fill=(0, 70, 150), font=f_h2)
    draw.text((65, y + 58), "造成严重皮肤灼伤和眼损伤；与酸接触释放剧毒氯气。", fill=(30, 30, 30), font=f_body)
    draw.text((65, y + 96), "第7部分 操作处置与储存：", fill=(0, 70, 150), font=f_h2)
    draw.text((65, y + 132), "储存于阴凉、干燥、通风良好处，严禁与酸类混储。", fill=(30, 30, 30), font=f_body)
    y += 210

    # Section 10 Table
    draw.rectangle((50, y, 850, y + 320), outline=(30, 30, 30), width=3)
    draw.line((50, y + 54, 850, y + 54), fill=(30, 30, 30), width=2)
    draw.line((290, y + 54, 290, y + 320), fill=(30, 30, 30), width=2)
    draw.text((65, y + 12), "第10部分 稳定性和反应性", fill=(175, 20, 20), font=f_h2)

    rows = [
        ("禁忌物 / 禁配物", "强酸（盐酸、硫酸、硝酸）、还原剂、铵盐"),
        ("避免接触的条件", "高温、光照、与酸性废水混合"),
        ("危险分解产物", "遇酸分解放出剧毒氯气 (Cl2)"),
    ]
    ry = y + 70
    for k, v in rows:
        draw.text((65, ry), k, fill=(20, 20, 20), font=f_body)
        draw.text((310, ry), v, fill=(160, 20, 20), font=f_body)
        ry += 78
        draw.line((50, ry - 15, 850, ry - 15), fill=(180, 180, 180), width=1)

    img.save(path, quality=95)


def make_safe_remediated_tray(path: Path) -> None:
    img = Image.new("RGB", (800, 600), (225, 229, 232))
    draw = ImageDraw.Draw(img)
    f_title = load_font(34, bold=True)
    f_med = load_font(22, bold=True)

    draw.rectangle((60, 440, 740, 540), fill=(165, 175, 182), outline=(80, 90, 95), width=4)
    draw.rounded_rectangle((240, 100, 560, 480), radius=24, fill=(115, 75, 45), outline=(50, 30, 15), width=3)
    draw.rectangle((355, 58, 445, 102), fill=(25, 25, 25))
    draw.rectangle((265, 165, 535, 440), fill=(252, 252, 250), outline=(180, 40, 40), width=3)
    draw.text((288, 188), "丙酮 (分析纯 AR)", fill=(20, 20, 20), font=f_title)
    draw.text((288, 240), "CAS: 67-64-1", fill=(15, 15, 15), font=f_med)
    draw.text((288, 282), "单独防爆易燃溶剂柜", fill=(20, 110, 40), font=f_med)
    draw_ghs_diamond(draw, 480, 385, 34, "FLAM")
    draw.text((240, 495), "整改复核：已移除强酸/强氧化剂", fill=(20, 100, 40), font=f_med)
    img.save(path, quality=92)


def make_lithium_electrolyte_tray(path: Path) -> None:
    img = Image.new("RGB", (980, 660), (208, 214, 222))
    draw = ImageDraw.Draw(img)
    f_title = load_font(32, bold=True)
    f_med = load_font(21, bold=True)
    f_small = load_font(18)

    # Stainless bench + containment tray with subtle depth shadow
    draw.rectangle((35, 492, 945, 608), fill=(122, 132, 144), outline=(65, 72, 82), width=4)
    draw.rectangle((48, 504, 932, 596), outline=(170, 180, 190), width=2)

    # Bottle 1: Aluminum sealed LiPF6 Electrolyte canister
    draw.rounded_rectangle((95, 105, 445, 535), radius=30, fill=(192, 198, 206), outline=(95, 102, 112), width=4)
    draw.rectangle((115, 105, 155, 535), fill=(224, 228, 234))
    draw.rectangle((220, 62, 320, 108), fill=(40, 45, 52))
    draw.rectangle((120, 175, 420, 485), fill=(252, 250, 242), outline=(210, 120, 20), width=3)
    draw.text((140, 194), "六氟磷酸锂电解液", fill=(20, 25, 35), font=f_title)
    draw.text((140, 244), "1.0M LiPF6 in EC/DMC", fill=(30, 50, 95), font=f_med)
    draw.text((140, 282), "CAS: 21324-40-3", fill=(10, 10, 10), font=f_med)
    draw.text((140, 322), "严禁接触水分与酸液(释剧毒HF)", fill=(185, 20, 20), font=f_small)
    draw_ghs_diamond(draw, 365, 422, 34, "TOX")

    # Bottle 2: Amber glass reagent bottle of HCl sitting in the same tray
    draw.rounded_rectangle((535, 115, 865, 535), radius=32, fill=(118, 68, 30), outline=(62, 34, 14), width=4)
    draw.rectangle((558, 120, 592, 530), fill=(152, 95, 48))
    draw.rectangle((650, 70, 750, 118), fill=(195, 35, 35))
    draw.rectangle((560, 182, 840, 485), fill=(252, 252, 250), outline=(180, 35, 35), width=3)
    draw.text((582, 198), "盐酸 (分析纯 37%)", fill=(175, 20, 20), font=f_title)
    draw.text((582, 248), "Hydrochloric Acid HCl", fill=(30, 30, 30), font=f_med)
    draw.text((582, 286), "CAS: 7647-01-0", fill=(10, 10, 10), font=f_med)
    draw.text((582, 326), "强腐蚀无机酸 | 挥发酸雾", fill=(35, 35, 35), font=f_small)
    draw_ghs_diamond(draw, 785, 422, 34, "COR")

    draw.text((255, 535), "新能源电池中试注液间暂存盘 B-02", fill=(248, 250, 252), font=f_med)
    img.save(path, quality=93)


def make_semicon_hf_sds_doc(path: Path) -> None:
    img = Image.new("RGB", (920, 1080), (252, 252, 250))
    draw = ImageDraw.Draw(img)
    f_h1 = load_font(30, bold=True)
    f_h2 = load_font(23, bold=True)
    f_body = load_font(20)

    y = 40
    draw.text((58, y), "化学品安全技术说明书 (SDS · 半导体电子级)", fill=(15, 20, 35), font=f_h1)
    y += 54
    draw.text((58, y), "化学品中文名：电子级氢氟酸蚀刻液 (UP-SS 49%)", fill=(20, 20, 20), font=f_h2)
    y += 40
    draw.text((58, y), "CAS登记号：7664-39-3", fill=(175, 15, 15), font=f_h2)
    y += 52

    draw.rectangle((50, y, 870, y + 188), outline=(55, 60, 70), width=2)
    draw.text((66, y + 14), "第2部分 危险性概述 & 急救核心红线", fill=(0, 68, 145), font=f_h2)
    draw.text((66, y + 56), "致命透皮吸收与骨坏死风险！皮肤接触须涂抹2.5%葡萄糖酸钙凝胶。", fill=(165, 15, 15), font=f_body)
    draw.text((66, y + 96), "第7部分 操作处置与储存：", fill=(0, 68, 145), font=f_h2)
    draw.text((66, y + 134), "限高纯PFA/HDPE塑料桶密闭储存，严禁使用玻璃容器，严禁与碱液同存。", fill=(25, 25, 25), font=f_body)
    y += 218

    draw.rectangle((50, y, 870, y + 330), outline=(25, 25, 25), width=3)
    draw.line((50, y + 54, 870, y + 54), fill=(25, 25, 25), width=2)
    draw.line((295, y + 54, 295, y + 330), fill=(25, 25, 25), width=2)
    draw.text((66, y + 12), "第10部分 稳定性和反应性", fill=(175, 20, 20), font=f_h2)

    rows = [
        ("禁配物 / 禁忌物质", "强碱（氢氧化钠、KOH、显影液TMAH）、氨水、玻璃硅酸盐"),
        ("避免接触的条件", "受热、接触金属粉末（释放易燃氢气）、与碱性显影废液混排"),
        ("危险分解产物", "剧毒氟化氢 (HF) 气体及四氟化硅 (SiF4) 腐蚀烟雾"),
    ]
    ry = y + 72
    for k, v in rows:
        draw.text((66, ry), k, fill=(20, 20, 20), font=f_body)
        draw.text((312, ry), v, fill=(160, 20, 20), font=f_body)
        ry += 82
        draw.line((50, ry - 16, 870, ry - 16), fill=(185, 185, 185), width=1)

    img.save(path, quality=95)


def main() -> None:
    OUT_DIR.mkdir(parents=True, exist_ok=True)
    tray = OUT_DIR / "case1_bleach_acid_tray.jpg"
    make_bleach_acid_tray(tray)
    make_blurry_bottle(tray, OUT_DIR / "case2_blurry_frame.jpg")
    make_waste_drum(OUT_DIR / "case3_mixed_waste_drum.jpg")
    make_sds_table_doc(OUT_DIR / "case4_sds_section10.jpg")
    make_safe_remediated_tray(OUT_DIR / "case5_remediated_acetone.jpg")
    make_lithium_electrolyte_tray(OUT_DIR / "case6_lithium_lipf6_acid_tray.jpg")
    make_semicon_hf_sds_doc(OUT_DIR / "case7_semicon_hf_sds_section10.jpg")
    for p in sorted(OUT_DIR.glob("*.jpg")):
        print(f"generated: {p} ({p.stat().st_size} bytes)")


if __name__ == "__main__":
    main()
