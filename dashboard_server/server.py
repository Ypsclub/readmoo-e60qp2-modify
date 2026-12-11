#!/usr/bin/env python3
"""
Readmoo E60QP2 (1072x1448, 300ppi) E-Ink Dashboard Server.
Renders crisp high-contrast 16-level grayscale PNG dashboards with:
  - Clock & Traditional Chinese date/weekday
  - Live weather & 3-day forecast via Open-Meteo (no API key needed)
  - Upcoming calendar events from optional ICS URLs + configurable todos
  - Optional Home Assistant entity states via REST API
"""

from __future__ import annotations

import datetime as dt
import http.server
import io
import json
import os
import re
import socketserver
import threading
import time
import urllib.error
import urllib.parse
import urllib.request
from pathlib import Path
from typing import Any

from PIL import Image, ImageDraw, ImageFont

WIDTH = 1072
HEIGHT = 1448
BASE_DIR = Path(__file__).resolve().parent
CONFIG_PATH = BASE_DIR / "config.json"

FONT_BOLD_CANDIDATES = [
    "/usr/share/fonts/opentype/noto/NotoSansCJK-Bold.ttc",
    "/usr/share/fonts/opentype/noto/NotoSansCJK-Black.ttc",
    "/usr/share/fonts/truetype/droid/DroidSansFallbackFull.ttf",
]
FONT_REG_CANDIDATES = [
    "/usr/share/fonts/opentype/noto/NotoSansCJK-Medium.ttc",
    "/usr/share/fonts/opentype/noto/NotoSansCJK-Regular.ttc",
    "/usr/share/fonts/opentype/noto/NotoSansCJK-Bold.ttc",
    "/usr/share/fonts/truetype/droid/DroidSansFallbackFull.ttf",
]

WEEKDAYS_ZH = ["星期一", "星期二", "星期三", "星期四", "星期五", "星期六", "星期日"]

WMO_DESC = {
    0: "晴朗",
    1: "大致晴朗",
    2: "局部多雲",
    3: "陰天",
    45: "起霧",
    48: "濃霧",
    51: "毛毛雨",
    53: "小雨",
    55: "細雨",
    61: "小雨",
    63: "中雨",
    65: "大雨",
    80: "短暫陣雨",
    81: "陣雨",
    82: "強陣雨",
    95: "雷陣雨",
    96: "雷雨冰雹",
    99: "強雷雨",
}

_cache_lock = threading.Lock()
_weather_cache: dict[str, Any] = {"ts": 0.0, "data": None}
_ics_cache: dict[str, Any] = {"ts": 0.0, "events": []}
_ha_cache: dict[str, Any] = {"ts": 0.0, "items": []}


def load_config() -> dict[str, Any]:
    with CONFIG_PATH.open("r", encoding="utf-8") as f:
        return json.load(f)


def find_font(candidates: list[str], size: int) -> ImageFont.FreeTypeFont | ImageFont.ImageFont:
    for path in candidates:
        if os.path.exists(path):
            try:
                return ImageFont.truetype(path, size=size, index=1 if path.endswith(".ttc") else 0)
            except Exception:
                try:
                    return ImageFont.truetype(path, size=size)
                except Exception:
                    continue
    return ImageFont.load_default()


def fetch_json(url: str, headers: dict[str, str] | None = None, timeout: float = 6.0) -> Any:
    req = urllib.request.Request(url, headers=headers or {"User-Agent": "E60QP2-Dashboard/1.0"})
    with urllib.request.urlopen(req, timeout=timeout) as resp:
        return json.loads(resp.read().decode("utf-8"))


def get_weather(cfg: dict[str, Any]) -> dict[str, Any] | None:
    ttl = float(cfg.get("weather_cache_minutes", 15)) * 60.0
    now = time.time()
    with _cache_lock:
        if _weather_cache["data"] is not None and (now - _weather_cache["ts"]) < ttl:
            return _weather_cache["data"]

    lat = cfg.get("latitude", 25.0330)
    lon = cfg.get("longitude", 121.5654)
    url = (
        "https://api.open-meteo.com/v1/forecast"
        f"?latitude={lat}&longitude={lon}"
        "&current=temperature_2m,relative_humidity_2m,apparent_temperature,weather_code,wind_speed_10m"
        "&daily=weather_code,temperature_2m_max,temperature_2m_min,precipitation_probability_max"
        "&timezone=Asia%2FTaipei&forecast_days=4"
    )
    try:
        data = fetch_json(url, timeout=6.0)
        with _cache_lock:
            _weather_cache["ts"] = now
            _weather_cache["data"] = data
        return data
    except Exception:
        with _cache_lock:
            return _weather_cache["data"]


def parse_ics_events(ics_text: str, today: dt.date) -> list[tuple[dt.datetime, str]]:
    unfolded = re.sub(r"\r?\n[ \t]", "", ics_text)
    events: list[tuple[dt.datetime, str]] = []
    for block in unfolded.split("BEGIN:VEVENT")[1:]:
        body = block.split("END:VEVENT", 1)[0]
        dtstart = ""
        summary = ""
        for line in body.splitlines():
            if line.startswith("DTSTART"):
                dtstart = line.split(":", 1)[-1].strip()
            elif line.startswith("SUMMARY"):
                summary = line.split(":", 1)[-1].strip()
        if not dtstart or not summary:
            continue
        parsed: dt.datetime | None = None
        for fmt in ("%Y%m%dT%H%M%SZ", "%Y%m%dT%H%M%S", "%Y%m%d"):
            try:
                parsed = dt.datetime.strptime(dtstart, fmt)
                if fmt.endswith("Z"):
                    parsed = parsed + dt.timedelta(hours=8)
                break
            except ValueError:
                continue
        if parsed and today <= parsed.date() <= (today + dt.timedelta(days=7)):
            events.append((parsed, summary))
    return events


def get_calendar_events(cfg: dict[str, Any]) -> list[str]:
    urls = cfg.get("calendar_ics_urls") or []
    if not urls:
        return []
    now = time.time()
    with _cache_lock:
        if _ics_cache["events"] and (now - _ics_cache["ts"]) < 600:
            return _ics_cache["events"]

    today = dt.date.today()
    collected: list[tuple[dt.datetime, str]] = []
    for url in urls:
        try:
            req = urllib.request.Request(url, headers={"User-Agent": "E60QP2-Dashboard/1.0"})
            with urllib.request.urlopen(req, timeout=6.0) as resp:
                text = resp.read().decode("utf-8", errors="replace")
            collected.extend(parse_ics_events(text, today))
        except Exception:
            continue
    collected.sort(key=lambda x: x[0])
    formatted: list[str] = []
    for when, summary in collected[:6]:
        if when.date() == today:
            prefix = f"今天 {when.strftime('%H:%M')}" if (when.hour or when.minute) else "今天 全天"
        else:
            prefix = when.strftime("%m/%d %H:%M") if (when.hour or when.minute) else when.strftime("%m/%d 全天")
        formatted.append(f"{prefix}  {summary}")

    with _cache_lock:
        _ics_cache["ts"] = now
        _ics_cache["events"] = formatted
    return formatted


def get_home_assistant(cfg: dict[str, Any]) -> list[tuple[str, str]]:
    ha = cfg.get("home_assistant") or {}
    if not ha.get("enabled") or not ha.get("url") or not ha.get("token"):
        return []
    now = time.time()
    with _cache_lock:
        if _ha_cache["items"] and (now - _ha_cache["ts"]) < 60:
            return _ha_cache["items"]

    base = ha["url"].rstrip("/")
    headers = {
        "Authorization": f"Bearer {ha['token']}",
        "Content-Type": "application/json",
    }
    items: list[tuple[str, str]] = []
    for ent in ha.get("entities", [])[:6]:
        eid = ent.get("entity_id", "")
        label = ent.get("label") or eid
        if not eid:
            continue
        try:
            st = fetch_json(f"{base}/api/states/{eid}", headers=headers, timeout=4.0)
            val = str(st.get("state", "N/A"))
            unit = st.get("attributes", {}).get("unit_of_measurement", "")
            items.append((label, f"{val}{unit}"))
        except Exception:
            items.append((label, "連線失敗"))

    with _cache_lock:
        _ha_cache["ts"] = now
        _ha_cache["items"] = items
    return items


def draw_weather_icon(draw: ImageDraw.ImageDraw, cx: int, cy: int, code: int) -> None:
    if code in (0, 1):
        # Sun
        r = 26
        draw.ellipse((cx - r, cy - r, cx + r, cy + r), outline=0, width=5)
        for angle in range(0, 360, 45):
            import math
            rad = math.radians(angle)
            x1 = cx + int(math.cos(rad) * 35)
            y1 = cy + int(math.sin(rad) * 35)
            x2 = cx + int(math.cos(rad) * 46)
            y2 = cy + int(math.sin(rad) * 46)
            draw.line((x1, y1, x2, y2), fill=0, width=5)
    elif code in (2, 3, 45, 48):
        # Cloud
        draw.rounded_rectangle((cx - 42, cy - 8, cx + 42, cy + 26), radius=16, outline=0, width=5, fill=240)
        draw.ellipse((cx - 28, cy - 28, cx + 16, cy + 16), outline=0, width=5, fill=240)
        draw.rectangle((cx - 32, cy + 2, cx + 32, cy + 21), fill=240)
        draw.line((cx - 30, cy + 26, cx + 30, cy + 26), fill=0, width=5)
    else:
        # Cloud + rain drops
        draw.rounded_rectangle((cx - 42, cy - 20, cx + 42, cy + 12), radius=14, outline=0, width=5, fill=235)
        draw.ellipse((cx - 26, cy - 36, cx + 16, cy + 4), outline=0, width=5, fill=235)
        draw.rectangle((cx - 30, cy - 10, cx + 30, cy + 7), fill=235)
        draw.line((cx - 30, cy + 12, cx + 30, cy + 12), fill=0, width=5)
        for dx in (-22, 0, 22):
            draw.line((cx + dx, cy + 22, cx + dx - 6, cy + 38), fill=0, width=5)


def truncate_text(draw: ImageDraw.ImageDraw, text: str, font: Any, max_w: int) -> str:
    if draw.textlength(text, font=font) <= max_w:
        return text
    while len(text) > 1 and draw.textlength(text + "…", font=font) > max_w:
        text = text[:-1]
    return text + "…"


def render_dashboard(battery: str | None = None) -> bytes:
    cfg = load_config()
    now = dt.datetime.now()
    weather = get_weather(cfg)
    cal_events = get_calendar_events(cfg)
    ha_items = get_home_assistant(cfg)

    img = Image.new("L", (WIDTH, HEIGHT), 255)
    draw = ImageDraw.Draw(img)

    f_top = find_font(FONT_BOLD_CANDIDATES, 27)
    f_clock = find_font(FONT_BOLD_CANDIDATES, 178)
    f_date = find_font(FONT_BOLD_CANDIDATES, 42)
    f_temp = find_font(FONT_BOLD_CANDIDATES, 96)
    f_sec_title = find_font(FONT_BOLD_CANDIDATES, 36)
    f_body = find_font(FONT_REG_CANDIDATES, 32)
    f_body_bold = find_font(FONT_BOLD_CANDIDATES, 32)
    f_small = find_font(FONT_REG_CANDIDATES, 26)
    f_footer = find_font(FONT_REG_CANDIDATES, 24)

    margin = 52

    # --- Top Status Bar ---
    roc_year = now.year - 1911
    left_status = f"{now.year} 年 {now.month} 月 {now.day} 日  {WEEKDAYS_ZH[now.weekday()]}（民國 {roc_year} 年）"
    draw.text((margin, 38), left_status, fill=0, font=f_top)

    bat_label = f"電量 {battery}%" if battery and battery.isdigit() else "E-Ink 看板"
    right_status = f"{bat_label}  |  更新 {now.strftime('%H:%M')}"
    rw = draw.textlength(right_status, font=f_top)
    draw.text((WIDTH - margin - rw, 38), right_status, fill=40, font=f_top)
    draw.line((margin, 94, WIDTH - margin, 94), fill=0, width=4)

    # --- Hero Clock ---
    time_str = now.strftime("%H:%M")
    tw = draw.textlength(time_str, font=f_clock)
    draw.text(((WIDTH - tw) / 2, 108), time_str, fill=0, font=f_clock)

    city = cfg.get("city_name", "台北")

    # --- Weather Card ---
    y_weather = 340
    draw.rounded_rectangle((margin, y_weather, WIDTH - margin, y_weather + 325), radius=20, outline=0, width=4)
    draw.text((margin + 32, y_weather + 22), f"{city}即時天氣", fill=0, font=f_sec_title)

    if weather and "current" in weather:
        cur = weather["current"]
        temp = cur.get("temperature_2m", "--")
        app_temp = cur.get("apparent_temperature", "--")
        rh = cur.get("relative_humidity_2m", "--")
        wind = cur.get("wind_speed_10m", "--")
        code = int(cur.get("weather_code", 0))
        desc = WMO_DESC.get(code, f"代碼 {code}")

        draw_weather_icon(draw, margin + 96, y_weather + 132, code)
        draw.text((margin + 170, y_weather + 74), f"{round(temp)}°C", fill=0, font=f_temp)
        draw.text((margin + 460, y_weather + 82), desc, fill=0, font=f_date)
        draw.text(
            (margin + 460, y_weather + 142),
            f"體感 {round(app_temp)}°C  ·  濕度 {rh}%  ·  風速 {wind} km/h",
            fill=50,
            font=f_small,
        )

        # 3-day forecast divider
        draw.line((margin + 28, y_weather + 210, WIDTH - margin - 28, y_weather + 210), fill=140, width=2)
        daily = weather.get("daily", {})
        dates = daily.get("time", [])
        tmax = daily.get("temperature_2m_max", [])
        tmin = daily.get("temperature_2m_min", [])
        pop = daily.get("precipitation_probability_max", [])
        codes = daily.get("weather_code", [])
        col_w = (WIDTH - 2 * margin - 56) // 3
        for idx in range(min(3, len(dates))):
            cx = margin + 28 + idx * col_w
            d_obj = dt.date.fromisoformat(dates[idx])
            d_label = "今天" if idx == 0 else ("明天" if idx == 1 else WEEKDAYS_ZH[d_obj.weekday()])
            d_desc = WMO_DESC.get(int(codes[idx]), "")
            draw.text((cx + 8, y_weather + 224), f"{d_label}  {d_desc}", fill=0, font=f_body_bold)
            pop_val = pop[idx] if idx < len(pop) and pop[idx] is not None else 0
            draw.text(
                (cx + 8, y_weather + 270),
                f"{round(tmin[idx])}° ~ {round(tmax[idx])}°C  降雨 {pop_val}%",
                fill=50,
                font=f_small,
            )
    else:
        draw.text((margin + 32, y_weather + 120), "無法取得天氣資料（請檢查主機網路連線）", fill=60, font=f_body)

    # --- Calendar & Todo Section ---
    y_plan = 695
    draw.rounded_rectangle((margin, y_plan, WIDTH - margin, y_plan + 380), radius=20, outline=0, width=4)
    title_plan = "近期行程與待辦" if cal_events else "今日待辦清單"
    draw.text((margin + 32, y_plan + 22), title_plan, fill=0, font=f_sec_title)
    draw.line((margin + 28, y_plan + 76, WIDTH - margin - 28, y_plan + 76), fill=140, width=2)

    lines: list[tuple[str, str]] = []
    for ev in cal_events[:4]:
        lines.append(("event", ev))
    for td in (cfg.get("todos") or [])[: max(1, 6 - len(lines))]:
        lines.append(("todo", str(td)))

    max_line_w = WIDTH - 2 * margin - 110
    cur_y = y_plan + 96
    for kind, text in lines[:5]:
        if kind == "event":
            draw.ellipse((margin + 40, cur_y + 13, margin + 56, cur_y + 29), fill=0)
        else:
            draw.rounded_rectangle((margin + 36, cur_y + 9, margin + 62, cur_y + 35), radius=4, outline=0, width=3)
        clean = truncate_text(draw, text, f_body, max_line_w)
        draw.text((margin + 82, cur_y), clean, fill=20, font=f_body)
        cur_y += 54

    # --- Home Assistant / Smart Home Section ---
    y_ha = 1105
    draw.rounded_rectangle((margin, y_ha, WIDTH - margin, y_ha + 255), radius=20, outline=0, width=4)
    draw.text((margin + 32, y_ha + 20), "智慧家庭 / 系統狀態", fill=0, font=f_sec_title)
    draw.line((margin + 28, y_ha + 72, WIDTH - margin - 28, y_ha + 72), fill=140, width=2)

    if ha_items:
        card_w = (WIDTH - 2 * margin - 80) // 2
        for i, (label, val) in enumerate(ha_items[:4]):
            col = i % 2
            row = i // 2
            bx = margin + 32 + col * (card_w + 16)
            by = y_ha + 90 + row * 74
            draw.rounded_rectangle((bx, by, bx + card_w, by + 62), radius=10, outline=80, width=2, fill=245)
            draw.text((bx + 18, by + 13), truncate_text(draw, label, f_body, card_w // 2), fill=30, font=f_body)
            vw = draw.textlength(val, font=f_body_bold)
            draw.text((bx + card_w - vw - 18, by + 13), val, fill=0, font=f_body_bold)
    else:
        draw.text((margin + 36, y_ha + 94), "Home Assistant 尚未啟用（可於 dashboard_server/config.json 設定）", fill=40, font=f_small)
        draw.text((margin + 36, y_ha + 140), "支援：任意 HA 感測器 / 燈光 / 冷氣狀態 + Google 行事曆 ICS 同步", fill=70, font=f_small)
        draw.text((margin + 36, y_ha + 186), "快捷操作：點一下螢幕即可切換 讀墨書櫃 / KOReader / Wi-Fi 設定", fill=70, font=f_small)

    # --- Footer ---
    footer = cfg.get("footer_note", "Readmoo E60QP2 E-Ink Dashboard")
    fw = draw.textlength(footer, font=f_footer)
    draw.text(((WIDTH - fw) / 2, HEIGHT - 58), footer, fill=90, font=f_footer)

    # Quantize gently to clean 16-level grayscale for E Ink Carta
    img_16 = img.point(lambda p: (p // 17) * 17)
    buf = io.BytesIO()
    img_16.save(buf, format="PNG", optimize=True)
    return buf.getvalue()


class DashboardHandler(http.server.BaseHTTPRequestHandler):
    def log_message(self, fmt: str, *args: Any) -> None:
        print(f"[{dt.datetime.now().strftime('%H:%M:%S')}] {self.address_string()} - {fmt % args}", flush=True)

    def do_GET(self) -> None:
        parsed = urllib.parse.urlparse(self.path)
        params = urllib.parse.parse_qs(parsed.query)
        if parsed.path in ("/", "/dashboard.png"):
            battery = params.get("battery", [None])[0]
            png = render_dashboard(battery=battery)
            self.send_response(200)
            self.send_header("Content-Type", "image/png")
            self.send_header("Content-Length", str(len(png)))
            self.send_header("Cache-Control", "no-store")
            self.end_headers()
            self.wfile.write(png)
        elif parsed.path == "/preview":
            html = (
                "<!doctype html><html><body style='background:#222;display:flex;justify-content:center;padding:20px'>"
                "<img src='/dashboard.png' style='height:92vh;border:6px solid #fff;box-shadow:0 8px 30px rgba(0,0,0,.5)'/>"
                "</body></html>"
            ).encode("utf-8")
            self.send_response(200)
            self.send_header("Content-Type", "text/html; charset=utf-8")
            self.send_header("Content-Length", str(len(html)))
            self.end_headers()
            self.wfile.write(html)
        elif parsed.path == "/health":
            payload = json.dumps({"ok": True, "time": dt.datetime.now().isoformat()}).encode("utf-8")
            self.send_response(200)
            self.send_header("Content-Type", "application/json")
            self.send_header("Content-Length", str(len(payload)))
            self.end_headers()
            self.wfile.write(payload)
        else:
            self.send_error(404)


class ReusableTCPServer(socketserver.ThreadingMixIn, socketserver.TCPServer):
    allow_reuse_address = True
    daemon_threads = True


def main() -> int:
    if len(os.sys.argv) >= 2 and os.sys.argv[1] == "--render-once":
        out_path = Path(os.sys.argv[2]) if len(os.sys.argv) >= 3 else BASE_DIR / "preview.png"
        out_path.write_bytes(render_dashboard(battery="88"))
        print(f"Rendered {out_path} ({out_path.stat().st_size} bytes)")
        return 0

    cfg = load_config()
    host = cfg.get("host", "0.0.0.0")
    port = int(cfg.get("port", 8099))
    print(f"E60QP2 E-Ink Dashboard Server listening on http://{host}:{port}/dashboard.png", flush=True)
    with ReusableTCPServer((host, port), DashboardHandler) as httpd:
        httpd.serve_forever()
    return 0


if __name__ == "__main__":
    raise SystemExit(main())
