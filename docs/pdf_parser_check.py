# -*- coding: utf-8 -*-
"""
PDF 课表解析方案验证脚本（本地 PC 用，验证"坐标重建表格"方案可行性）
依赖：pymupdf (fitz)
用法：python pdf_parser_check.py
思路：与 Android 端 pdfbox 方案一致 —— 提取字符坐标 → 按星期列头定列、按节次行定行
      → 重建单元格文本 → 按规则解析课程。
"""
import re
import fitz

PDF = r"C:\Users\15258\Desktop\何锦雯(2026-2027-1)课表 Copy.pdf"

WEEKDAY_MAP = {"一": 1, "二": 2, "三": 3, "四": 4, "五": 5, "六": 6, "日": 7, "天": 7}


def build_grid(words):
    """words: (x0,y0,x1,y1,text,block,line,wno)。返回 (列中心x列表, 行y列表, 单元格矩阵)。"""
    # 1. 星期列头 → 列中心
    headers = []
    for w in words:
        t = w[4].strip()
        if re.fullmatch(r"(星期|周|礼拜)[一二三四五六日天]", t):
            headers.append(w)
    if not headers:
        return None, None, None
    headers.sort(key=lambda w: w[0])
    col_centers = [(w[0] + w[2]) / 2 for w in headers]

    # 2. 最左列的节次数字 → 行中心
    left_x = headers[0][0] - 1
    rows = []
    for w in words:
        t = w[4].strip()
        if w[2] < left_x and t.isdigit() and 1 <= int(t) <= 13:
            rows.append(((w[1] + w[3]) / 2, int(t)))
    if not rows:
        return None, None, None
    rows.sort()
    row_ys = [y for y, _ in rows]

    # 3. 行/列边界（相邻中心取中点，首末向外扩展 8pt）
    col_edges = [col_centers[0] - 40]
    for i in range(len(col_centers) - 1):
        col_edges.append((col_centers[i] + col_centers[i + 1]) / 2)
    col_edges.append(col_centers[-1] + 40)

    row_edges = [row_ys[0] - 12]
    for i in range(len(row_ys) - 1):
        row_edges.append((row_ys[i] + row_ys[i + 1]) / 2)
    row_edges.append(row_ys[-1] + 12)

    # 4. 单元格文本：字符按 (行y, x) 聚类
    cells = []
    for r in range(len(row_ys)):
        cells.append([])
        for c in range(7):
            cells[r].append([])
    for w in words:
        cx, cy = (w[0] + w[2]) / 2, (w[1] + w[3]) / 2
        t = w[4].strip()
        if not t:
            continue
        ri = next((i for i in range(len(row_edges) - 1)
                   if row_edges[i] <= cy < row_edges[i + 1]), None)
        ci = next((i for i in range(len(col_edges) - 1)
                   if col_edges[i] <= cx < col_edges[i + 1]), None)
        if ri is None or ci is None or ci == 0:
            continue
        cells[ri][ci - 1].append((cy, w[0], t))

    grid = []
    for r in range(len(rows)):
        grid.append([])
        for c in range(7):
            items = cells[r][c]
            items.sort(key=lambda it: (it[0], it[1]))
            # 同 y 行内合并、异 y 换行
            lines, cur, last_y = [], [], None
            for y, x, t in items:
                if last_y is not None and abs(y - last_y) > 2.5:
                    lines.append(" ".join(cur))
                    cur = []
                cur.append(t)
                last_y = y
            if cur:
                lines.append(" ".join(cur))
            grid[r].append("\n".join(lines).strip())
    return col_centers, rows, grid


def parse_cell(text):
    """从单元格文本解析出一门课；识别不了返回 None。"""
    if not text:
        return None
    # 课程名：节次括号之前的文字
    slot_m = re.search(r"\((\d+)[-~至](\d+)节", text)
    if not slot_m:
        return None
    start, end = int(slot_m.group(1)), int(slot_m.group(2))
    name = text[:slot_m.start()].strip().split("\n")[0].strip()
    if not name or len(name) > 20:
        return None

    # 周次：所有"X周" / "X-Y周"段，取最小/最大
    weeks = []
    for m in re.finditer(r"(\d+)(?:-(\d+))?周", text):
        weeks.append(int(m.group(1)))
        if m.group(2):
            weeks.append(int(m.group(2)))
    start_week = min(weeks) if weeks else 1
    end_week = max(weeks) if weeks else 16

    # 单双周：含"、"视为混合 → 0；否则按单/双
    week_txt = text[slot_m.end():]
    if "、" in week_txt:
        odd_even = 0
    elif "双" in week_txt:
        odd_even = 2
    elif "单" in week_txt:
        odd_even = 1
    else:
        odd_even = 0

    loc_m = re.search(r"场地[:：]\s*([^/\n]+)", text)
    location = loc_m.group(1).strip() if loc_m else ""
    tea_m = re.search(r"教师[:：]\s*([^/\n]+)", text)
    teacher = tea_m.group(1).strip() if tea_m else ""
    return {
        "name": name, "weekday": None, "startSlot": start, "endSlot": end,
        "startWeek": start_week, "endWeek": end_week, "oddEven": odd_even,
        "location": location, "teacher": teacher,
    }


def to_visual(page, w):
    """把 word 的原始页面坐标应用旋转矩阵，转成视觉坐标（左上原点、y 向下）。
    pymupdf Matrix(a,b,c,d,e,f) 变换: x' = a*x + c*y + e, y' = b*x + d*y + f"""
    m = page.rotation_matrix
    a, b, c, d, e, f = m.a, m.b, m.c, m.d, m.e, m.f
    x0 = a * w[0] + c * w[1] + e
    y0 = b * w[0] + d * w[1] + f
    x1 = a * w[2] + c * w[3] + e
    y1 = b * w[2] + d * w[3] + f
    if x0 > x1:
        x0, x1 = x1, x0
    if y0 > y1:
        y0, y1 = y1, y0
    return (x0, y0, x1, y1, w[4])


def main():
    doc = fitz.open(PDF)
    print("页数:", doc.page_count, "各页旋转:", [p.rotation for p in doc])
    total = 0
    for pi, page in enumerate(doc):
        words = [to_visual(page, w) for w in page.get_text("words")]
        col_centers, rows, grid = build_grid(words)
        if grid is None:
            print(f"== 第{pi + 1}页: 未识别为课表（无星期列头/节次行）==")
            print("  文本预览:", repr(page.get_text()[:120]))
            continue
        print(f"\n==== 第{pi + 1}页 课表 ====")
        print("== 星期列头 x 中心:", [round(x, 1) for x in col_centers])
        print("== 节次行:", [(round(y, 1), n) for y, n in rows])
        print("== 表格重建（行×7列，每格单行显示，截断到50字符）==")
        for r, (_, n) in enumerate(rows):
            line = f"第{n}节 | " + " | ".join(g[:50].replace("\n", "⏎") for g in grid[r])
            print(line)

        print("\n== 解析结果 ==")
        for r, (_, n) in enumerate(rows):
            for c in range(7):
                parsed = parse_cell(grid[r][c])
                if parsed:
                    total += 1
                    parsed["weekday"] = c + 1
                    print(
                        f"周{parsed['weekday']} 第{parsed['startSlot']}-{parsed['endSlot']}节 "
                        f"第{parsed['startWeek']}-{parsed['endWeek']}周 "
                        f"{'单' if parsed['oddEven'] == 1 else '双' if parsed['oddEven'] == 2 else '每'} | "
                        f"{parsed['name']} | {parsed['location']} | {parsed['teacher']}"
                    )
    print(f"\n共识别 {total} 门课（含同课多次）")


if __name__ == "__main__":
    main()
