package com.readmoo.einkdash;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.DialogInterface;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.os.BatteryManager;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.text.InputType;
import android.view.View;
import android.view.WindowManager;
import android.widget.CheckBox;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.util.Calendar;
import java.util.Locale;
import java.util.TimeZone;

public class MainActivity extends Activity {
    private static final String PREFS = "eink_dash_prefs";
    private static final String KEY_MODE = "dash_mode"; // "standalone" or "server"
    private static final String KEY_URL = "server_url";
    private static final String KEY_INTERVAL = "refresh_minutes";
    private static final String KEY_KEEP_ON = "keep_screen_on";
    private static final String KEY_CACHED_JSON = "cached_weather_json";
    private static final String KEY_LAST_SYNC = "last_sync_str";

    private static final String MODE_STANDALONE = "standalone";
    private static final String MODE_SERVER = "server";
    private static final String DEFAULT_SERVER_URL = "http://192.168.1.100:8099/dashboard.png";

    private static final int CANVAS_W = 1072;
    private static final int CANVAS_H = 1448;

    private static final String[] CITY_NAMES = new String[] {
            "南投", "員林", "台中", "台南"
    };
    private static final String[] CITY_SUBS = new String[] {
            "南投市", "彰化員林", "台中市", "台南市"
    };
    private static final String OPEN_METEO_URL =
            "http://api.open-meteo.com/v1/forecast"
            + "?latitude=23.9097,23.9589,24.1477,22.9999"
            + "&longitude=120.6852,120.5736,120.6736,120.2270"
            + "&current=temperature_2m,relative_humidity_2m,apparent_temperature,weather_code,wind_speed_10m"
            + "&daily=weather_code,temperature_2m_max,temperature_2m_min,precipitation_probability_max"
            + "&timezone=Asia%2FTaipei&forecast_days=2";

    private static final String[] WEEKDAYS_ZH = new String[] {
            "", "星期日", "星期一", "星期二", "星期三", "星期四", "星期五", "星期六"
    };

    private static class CityWeather {
        String name;
        String sub;
        int temp;
        int apparent;
        int humidity;
        int code;
        int todayMin;
        int todayMax;
        int todayPop;
        int tmrMin;
        int tmrMax;
        int tmrPop;
        int tmrCode;
        boolean valid;
    }

    private ImageView imageView;
    private SharedPreferences prefs;
    private final Handler handler = new Handler(Looper.getMainLooper());
    private volatile boolean isFetching = false;
    private String lastError = null;

    private final Runnable weatherRefreshTask = new Runnable() {
        @Override
        public void run() {
            refreshAll(false);
            scheduleWeatherRefresh();
        }
    };

    private final Runnable clockTickTask = new Runnable() {
        @Override
        public void run() {
            if (isStandaloneMode()) {
                renderStandaloneFromCache();
            }
            scheduleClockTick();
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        prefs = getSharedPreferences(PREFS, MODE_PRIVATE);

        FrameLayout root = new FrameLayout(this);
        root.setBackgroundColor(Color.WHITE);

        imageView = new ImageView(this);
        imageView.setScaleType(ImageView.ScaleType.FIT_CENTER);
        imageView.setBackgroundColor(Color.WHITE);
        root.addView(imageView, new FrameLayout.LayoutParams(
                FrameLayout.LayoutParams.MATCH_PARENT,
                FrameLayout.LayoutParams.MATCH_PARENT));

        root.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                showActionMenu();
            }
        });

        setContentView(root);
        applyKeepScreenOn();
        if (isStandaloneMode()) {
            renderStandaloneFromCache();
        } else {
            loadCachedServerImage();
        }
    }

    @Override
    protected void onResume() {
        super.onResume();
        applyKeepScreenOn();
        if (isStandaloneMode()) {
            renderStandaloneFromCache();
            scheduleClockTick();
        }
        refreshAll(false);
        scheduleWeatherRefresh();
    }

    @Override
    protected void onPause() {
        super.onPause();
        handler.removeCallbacks(weatherRefreshTask);
        handler.removeCallbacks(clockTickTask);
    }

    private boolean isStandaloneMode() {
        return MODE_STANDALONE.equals(prefs.getString(KEY_MODE, MODE_STANDALONE));
    }

    private void applyKeepScreenOn() {
        boolean keepOn = prefs.getBoolean(KEY_KEEP_ON, false);
        if (keepOn) {
            getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        } else {
            getWindow().clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        }
    }

    private void scheduleWeatherRefresh() {
        handler.removeCallbacks(weatherRefreshTask);
        int mins = prefs.getInt(KEY_INTERVAL, 30);
        if (mins < 1) mins = 1;
        handler.postDelayed(weatherRefreshTask, mins * 60L * 1000L);
    }

    private void scheduleClockTick() {
        handler.removeCallbacks(clockTickTask);
        Calendar cal = Calendar.getInstance(TimeZone.getTimeZone("Asia/Taipei"));
        int sec = cal.get(Calendar.SECOND);
        long delayMs = (60 - sec) * 1000L + 200L;
        handler.postDelayed(clockTickTask, delayMs);
    }

    private int getBatteryPercent() {
        Intent bat = registerReceiver(null, new IntentFilter(Intent.ACTION_BATTERY_CHANGED));
        if (bat == null) return -1;
        int level = bat.getIntExtra(BatteryManager.EXTRA_LEVEL, -1);
        int scale = bat.getIntExtra(BatteryManager.EXTRA_SCALE, 100);
        if (level < 0 || scale <= 0) return -1;
        return (int) ((level * 100f) / scale);
    }

    private byte[] httpGet(String rawUrl) throws Exception {
        HttpURLConnection conn = (HttpURLConnection) new URL(rawUrl).openConnection();
        conn.setConnectTimeout(6000);
        conn.setReadTimeout(10000);
        conn.setUseCaches(false);
        conn.setRequestMethod("GET");
        conn.setRequestProperty("User-Agent", "Readmoo-E60QP2-Dashboard/2.0");
        int code = conn.getResponseCode();
        if (code != 200) {
            conn.disconnect();
            throw new Exception("HTTP " + code);
        }
        InputStream in = conn.getInputStream();
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buf = new byte[8192];
        int n;
        while ((n = in.read(buf)) > 0) {
            out.write(buf, 0, n);
        }
        in.close();
        conn.disconnect();
        return out.toByteArray();
    }

    private void refreshAll(final boolean userTriggered) {
        if (isStandaloneMode()) {
            fetchStandaloneWeather(userTriggered);
        } else {
            fetchServerPng(userTriggered);
        }
    }

    private void fetchStandaloneWeather(final boolean userTriggered) {
        if (isFetching) return;
        isFetching = true;

        new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    byte[] raw = httpGet(OPEN_METEO_URL);
                    String jsonStr = new String(raw, "UTF-8");
                    // Validate JSON array of 4 cities before caching
                    JSONArray arr = new JSONArray(jsonStr);
                    if (arr.length() < 4) {
                        throw new Exception("資料筆數不足");
                    }
                    Calendar now = Calendar.getInstance(TimeZone.getTimeZone("Asia/Taipei"));
                    String syncStr = String.format(Locale.US, "%02d/%02d %02d:%02d",
                            now.get(Calendar.MONTH) + 1,
                            now.get(Calendar.DAY_OF_MONTH),
                            now.get(Calendar.HOUR_OF_DAY),
                            now.get(Calendar.MINUTE));
                    prefs.edit()
                            .putString(KEY_CACHED_JSON, jsonStr)
                            .putString(KEY_LAST_SYNC, syncStr)
                            .apply();
                    lastError = null;
                    handler.post(new Runnable() {
                        @Override
                        public void run() {
                            renderStandaloneFromCache();
                            if (userTriggered) {
                                Toast.makeText(MainActivity.this, "四地天氣已更新", Toast.LENGTH_SHORT).show();
                            }
                        }
                    });
                } catch (final Exception e) {
                    lastError = e.getClass().getSimpleName() + ": " + e.getMessage();
                    handler.post(new Runnable() {
                        @Override
                        public void run() {
                            renderStandaloneFromCache();
                            if (userTriggered) {
                                Toast.makeText(MainActivity.this, "連線失敗，請檢查手機熱點 / Wi-Fi", Toast.LENGTH_SHORT).show();
                            }
                        }
                    });
                } finally {
                    isFetching = false;
                }
            }
        }).start();
    }

    private CityWeather[] parseCities(String jsonStr) {
        CityWeather[] list = new CityWeather[4];
        for (int i = 0; i < 4; i++) {
            list[i] = new CityWeather();
            list[i].name = CITY_NAMES[i];
            list[i].sub = CITY_SUBS[i];
            list[i].valid = false;
        }
        if (jsonStr == null || jsonStr.isEmpty()) {
            return list;
        }
        try {
            JSONArray arr = new JSONArray(jsonStr);
            for (int i = 0; i < Math.min(4, arr.length()); i++) {
                JSONObject obj = arr.getJSONObject(i);
                JSONObject cur = obj.getJSONObject("current");
                JSONObject daily = obj.getJSONObject("daily");
                CityWeather cw = list[i];
                cw.temp = (int) Math.round(cur.optDouble("temperature_2m", 0));
                cw.apparent = (int) Math.round(cur.optDouble("apparent_temperature", 0));
                cw.humidity = (int) Math.round(cur.optDouble("relative_humidity_2m", 0));
                cw.code = cur.optInt("weather_code", 0);

                JSONArray tmin = daily.getJSONArray("temperature_2m_min");
                JSONArray tmax = daily.getJSONArray("temperature_2m_max");
                JSONArray pop = daily.getJSONArray("precipitation_probability_max");
                JSONArray codes = daily.getJSONArray("weather_code");

                cw.todayMin = (int) Math.round(tmin.optDouble(0, 0));
                cw.todayMax = (int) Math.round(tmax.optDouble(0, 0));
                cw.todayPop = pop.isNull(0) ? 0 : pop.optInt(0, 0);
                if (tmin.length() > 1) {
                    cw.tmrMin = (int) Math.round(tmin.optDouble(1, 0));
                    cw.tmrMax = (int) Math.round(tmax.optDouble(1, 0));
                    cw.tmrPop = pop.isNull(1) ? 0 : pop.optInt(1, 0);
                    cw.tmrCode = codes.optInt(1, 0);
                }
                cw.valid = true;
            }
        } catch (Exception ignored) {
        }
        return list;
    }

    private static String wmoDesc(int code) {
        switch (code) {
            case 0: return "晴朗";
            case 1: return "大致晴朗";
            case 2: return "局部多雲";
            case 3: return "陰天";
            case 45: return "起霧";
            case 48: return "濃霧";
            case 51: return "毛毛雨";
            case 53: return "小雨";
            case 55: return "細雨";
            case 61: return "小雨";
            case 63: return "中雨";
            case 65: return "大雨";
            case 80: return "短暫陣雨";
            case 81: return "陣雨";
            case 82: return "強陣雨";
            case 95: return "雷陣雨";
            case 96:
            case 99: return "強雷雨";
            default: return "多雲";
        }
    }

    private void drawWeatherIcon(Canvas c, float cx, float cy, int code) {
        Paint stroke = new Paint(Paint.ANTI_ALIAS_FLAG);
        stroke.setColor(Color.BLACK);
        stroke.setStyle(Paint.Style.STROKE);
        stroke.setStrokeWidth(5f);
        stroke.setStrokeCap(Paint.Cap.ROUND);

        Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
        fill.setColor(Color.rgb(235, 235, 235));
        fill.setStyle(Paint.Style.FILL);

        if (code == 0 || code == 1) {
            // Sun
            c.drawCircle(cx, cy, 20f, stroke);
            for (int deg = 0; deg < 360; deg += 45) {
                double rad = Math.toRadians(deg);
                float x1 = cx + (float) (Math.cos(rad) * 28f);
                float y1 = cy + (float) (Math.sin(rad) * 28f);
                float x2 = cx + (float) (Math.cos(rad) * 37f);
                float y2 = cy + (float) (Math.sin(rad) * 37f);
                c.drawLine(x1, y1, x2, y2, stroke);
            }
        } else if (code == 2 || code == 3 || code == 45 || code == 48) {
            // Cloud
            RectF base = new RectF(cx - 34f, cy - 6f, cx + 34f, cy + 22f);
            c.drawRoundRect(base, 14f, 14f, fill);
            c.drawRoundRect(base, 14f, 14f, stroke);
            c.drawCircle(cx - 6f, cy - 8f, 18f, fill);
            c.drawCircle(cx - 6f, cy - 8f, 18f, stroke);
            c.drawRect(cx - 24f, cy + 2f, cx + 24f, cy + 19f, fill);
            c.drawLine(cx - 24f, cy + 22f, cx + 24f, cy + 22f, stroke);
        } else {
            // Rain cloud
            RectF base = new RectF(cx - 34f, cy - 18f, cx + 34f, cy + 8f);
            c.drawRoundRect(base, 12f, 12f, fill);
            c.drawRoundRect(base, 12f, 12f, stroke);
            c.drawCircle(cx - 6f, cy - 20f, 16f, fill);
            c.drawCircle(cx - 6f, cy - 20f, 16f, stroke);
            c.drawRect(cx - 24f, cy - 10f, cx + 24f, cy + 5f, fill);
            c.drawLine(cx - 24f, cy + 8f, cx + 24f, cy + 8f, stroke);
            c.drawLine(cx - 18f, cy + 18f, cx - 24f, cy + 32f, stroke);
            c.drawLine(cx, cy + 18f, cx - 6f, cy + 32f, stroke);
            c.drawLine(cx + 18f, cy + 18f, cx + 12f, cy + 32f, stroke);
        }
    }

    private void renderStandaloneFromCache() {
        Bitmap bmp = Bitmap.createBitmap(CANVAS_W, CANVAS_H, Bitmap.Config.RGB_565);
        Canvas c = new Canvas(bmp);
        c.drawColor(Color.WHITE);

        Calendar now = Calendar.getInstance(TimeZone.getTimeZone("Asia/Taipei"));
        int year = now.get(Calendar.YEAR);
        int roc = year - 1911;
        int month = now.get(Calendar.MONTH) + 1;
        int day = now.get(Calendar.DAY_OF_MONTH);
        String wd = WEEKDAYS_ZH[now.get(Calendar.DAY_OF_WEEK)];
        String clockStr = String.format(Locale.US, "%02d:%02d",
                now.get(Calendar.HOUR_OF_DAY), now.get(Calendar.MINUTE));
        int bat = getBatteryPercent();
        String syncStr = prefs.getString(KEY_LAST_SYNC, "尚未更新");

        Paint pLine = new Paint(Paint.ANTI_ALIAS_FLAG);
        pLine.setColor(Color.BLACK);
        pLine.setStrokeWidth(4f);

        Paint pLightLine = new Paint(Paint.ANTI_ALIAS_FLAG);
        pLightLine.setColor(Color.rgb(150, 150, 150));
        pLightLine.setStrokeWidth(2f);

        Paint pCardBorder = new Paint(Paint.ANTI_ALIAS_FLAG);
        pCardBorder.setColor(Color.BLACK);
        pCardBorder.setStyle(Paint.Style.STROKE);
        pCardBorder.setStrokeWidth(4f);

        Paint pCardBg = new Paint(Paint.ANTI_ALIAS_FLAG);
        pCardBg.setColor(Color.rgb(246, 246, 246));
        pCardBg.setStyle(Paint.Style.FILL);

        Paint pTop = new Paint(Paint.ANTI_ALIAS_FLAG);
        pTop.setColor(Color.BLACK);
        pTop.setTypeface(Typeface.DEFAULT_BOLD);
        pTop.setTextSize(28f);

        Paint pClock = new Paint(Paint.ANTI_ALIAS_FLAG);
        pClock.setColor(Color.BLACK);
        pClock.setTypeface(Typeface.DEFAULT_BOLD);
        pClock.setTextSize(176f);
        pClock.setTextAlign(Paint.Align.CENTER);

        Paint pCity = new Paint(Paint.ANTI_ALIAS_FLAG);
        pCity.setColor(Color.BLACK);
        pCity.setTypeface(Typeface.DEFAULT_BOLD);
        pCity.setTextSize(46f);

        Paint pSub = new Paint(Paint.ANTI_ALIAS_FLAG);
        pSub.setColor(Color.rgb(90, 90, 90));
        pSub.setTextSize(26f);

        Paint pTemp = new Paint(Paint.ANTI_ALIAS_FLAG);
        pTemp.setColor(Color.BLACK);
        pTemp.setTypeface(Typeface.DEFAULT_BOLD);
        pTemp.setTextSize(92f);

        Paint pDesc = new Paint(Paint.ANTI_ALIAS_FLAG);
        pDesc.setColor(Color.BLACK);
        pDesc.setTypeface(Typeface.DEFAULT_BOLD);
        pDesc.setTextSize(34f);

        Paint pInfo = new Paint(Paint.ANTI_ALIAS_FLAG);
        pInfo.setColor(Color.rgb(45, 45, 45));
        pInfo.setTextSize(28f);

        Paint pSmall = new Paint(Paint.ANTI_ALIAS_FLAG);
        pSmall.setColor(Color.rgb(75, 75, 75));
        pSmall.setTextSize(25f);

        int margin = 46;

        // Top Bar
        String leftBar = year + " 年 " + month + " 月 " + day + " 日  " + wd + "（民國 " + roc + " 年）";
        c.drawText(leftBar, margin, 64f, pTop);

        String rightBar = (bat >= 0 ? ("電量 " + bat + "%") : "獨立直連");
        pTop.setTextAlign(Paint.Align.RIGHT);
        c.drawText(rightBar, CANVAS_W - margin, 64f, pTop);
        pTop.setTextAlign(Paint.Align.LEFT);
        c.drawLine(margin, 86f, CANVAS_W - margin, 86f, pLine);

        // Hero Clock
        c.drawText(clockStr, CANVAS_W / 2f, 272f, pClock);

        // Subtitle / sync status
        Paint pSync = new Paint(Paint.ANTI_ALIAS_FLAG);
        pSync.setColor(Color.rgb(70, 70, 70));
        pSync.setTextSize(26f);
        pSync.setTextAlign(Paint.Align.CENTER);
        String syncBanner = "台灣中南部即時天氣  ·  上次更新：" + syncStr;
        if (lastError != null) {
            syncBanner = "離線顯示快取（上次更新：" + syncStr + "）· 請確認手機熱點";
        }
        c.drawText(syncBanner, CANVAS_W / 2f, 322f, pSync);

        // 2x2 City Weather Cards
        CityWeather[] cities = parseCities(prefs.getString(KEY_CACHED_JSON, ""));
        int gap = 28;
        int cardW = (CANVAS_W - 2 * margin - gap) / 2;
        int cardH = 456;
        int startY = 360;

        for (int i = 0; i < 4; i++) {
            int col = i % 2;
            int row = i / 2;
            float left = margin + col * (cardW + gap);
            float top = startY + row * (cardH + gap);
            float right = left + cardW;
            float bottom = top + cardH;

            RectF rect = new RectF(left, top, right, bottom);
            c.drawRoundRect(rect, 22f, 22f, pCardBorder);

            CityWeather cw = cities[i];
            c.drawText(cw.name, left + 28f, top + 64f, pCity);
            c.drawText(cw.sub, left + 132f, top + 60f, pSub);

            c.drawLine(left + 24f, top + 84f, right - 24f, top + 84f, pLightLine);

            if (cw.valid) {
                drawWeatherIcon(c, left + 74f, top + 162f, cw.code);
                c.drawText(cw.temp + "°C", left + 136f, top + 190f, pTemp);
                c.drawText(wmoDesc(cw.code), left + 28f, top + 252f, pDesc);

                c.drawText("體感 " + cw.apparent + "°C   ·   濕度 " + cw.humidity + "%",
                        left + 28f, top + 300f, pInfo);
                c.drawText("今日 " + cw.todayMin + "° ~ " + cw.todayMax + "°C   降雨 " + cw.todayPop + "%",
                        left + 28f, top + 344f, pInfo);

                RectF tmrBox = new RectF(left + 22f, top + 372f, right - 22f, bottom - 20f);
                c.drawRoundRect(tmrBox, 12f, 12f, pCardBg);
                c.drawText("明日 " + wmoDesc(cw.tmrCode) + "  " + cw.tmrMin + "°~" + cw.tmrMax + "°  降雨 " + cw.tmrPop + "%",
                        left + 34f, top + 414f, pSmall);
            } else {
                c.drawText("尚未取得天氣資料", left + 28f, top + 190f, pDesc);
                c.drawText("請輕觸螢幕 → Wi-Fi 設定", left + 28f, top + 248f, pInfo);
                c.drawText("連上手機熱點後即自動更新", left + 28f, top + 292f, pInfo);
            }
        }

        // Bottom status & hint bar
        int footerY = startY + 2 * cardH + gap + 36;
        c.drawLine(margin, footerY, CANVAS_W - margin, footerY, pLightLine);
        Paint pFooter = new Paint(Paint.ANTI_ALIAS_FLAG);
        pFooter.setColor(Color.rgb(60, 60, 60));
        pFooter.setTextSize(26f);
        pFooter.setTextAlign(Paint.Align.CENTER);
        c.drawText("輕觸螢幕開啟選單：立即刷新  /  讀墨書櫃  /  KOReader  /  Wi-Fi  /  設定",
                CANVAS_W / 2f, footerY + 46f, pFooter);

        imageView.setImageBitmap(bmp);
    }

    // --- Optional LAN Server PNG Mode ---
    private File getCacheFile() {
        return new File(getCacheDir(), "last_dashboard.png");
    }

    private void loadCachedServerImage() {
        File f = getCacheFile();
        if (f.exists() && f.length() > 0) {
            Bitmap bmp = BitmapFactory.decodeFile(f.getAbsolutePath());
            if (bmp != null) {
                imageView.setImageBitmap(bmp);
            }
        }
    }

    private void fetchServerPng(final boolean userTriggered) {
        if (isFetching) return;
        isFetching = true;
        final String rawUrl = prefs.getString(KEY_URL, DEFAULT_SERVER_URL);
        final int battery = getBatteryPercent();

        new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    String sep = rawUrl.contains("?") ? "&" : "?";
                    String fullUrl = battery >= 0 ? (rawUrl + sep + "battery=" + battery) : rawUrl;
                    byte[] data = httpGet(fullUrl);
                    final Bitmap bmp = BitmapFactory.decodeByteArray(data, 0, data.length);
                    if (bmp != null) {
                        FileOutputStream fos = new FileOutputStream(getCacheFile());
                        fos.write(data);
                        fos.close();
                        handler.post(new Runnable() {
                            @Override
                            public void run() {
                                imageView.setImageBitmap(bmp);
                                if (userTriggered) {
                                    Toast.makeText(MainActivity.this, "伺服器看板已更新", Toast.LENGTH_SHORT).show();
                                }
                            }
                        });
                    }
                } catch (Exception e) {
                    handler.post(new Runnable() {
                        @Override
                        public void run() {
                            if (userTriggered) {
                                Toast.makeText(MainActivity.this, "伺服器連線失敗", Toast.LENGTH_SHORT).show();
                            }
                        }
                    });
                } finally {
                    isFetching = false;
                }
            }
        }).start();
    }

    private void launchPackage(String pkg, String friendlyName) {
        Intent intent = getPackageManager().getLaunchIntentForPackage(pkg);
        if (intent != null) {
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            startActivity(intent);
        } else {
            Toast.makeText(this, "找不到 " + friendlyName + " (" + pkg + ")", Toast.LENGTH_SHORT).show();
        }
    }

    private void showActionMenu() {
        String modeLabel = isStandaloneMode()
                ? "切換為：區網伺服器 PNG 模式"
                : "切換為：獨立直連模式（南投/員林/台中/台南）";
        final String[] items = new String[] {
                "立即刷新天氣 / 看板",
                "Wi-Fi / 手機熱點設定",
                "開啟 Readmoo 讀墨書櫃",
                "開啟 KOReader",
                "開啟系統桌面 (Launcher2)",
                modeLabel,
                "看板設定（更新頻率 / 常亮 / 伺服器網址）",
                "Android 系統設定"
        };
        new AlertDialog.Builder(this)
                .setTitle("Readmoo E60QP2 控制台")
                .setItems(items, new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface dialog, int which) {
                        switch (which) {
                            case 0:
                                refreshAll(true);
                                break;
                            case 1:
                                startActivity(new Intent(Settings.ACTION_WIFI_SETTINGS));
                                break;
                            case 2:
                                launchPackage("com.readmoo.mooreader.eink", "Readmoo 讀墨");
                                break;
                            case 3:
                                launchPackage("org.koreader.launcher", "KOReader");
                                break;
                            case 4:
                                Intent home = new Intent(Intent.ACTION_MAIN);
                                home.setClassName("com.android.launcher", "com.android.launcher2.Launcher");
                                home.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                                try {
                                    startActivity(home);
                                } catch (Exception e) {
                                    Toast.makeText(MainActivity.this, "無法開啟 Launcher2", Toast.LENGTH_SHORT).show();
                                }
                                break;
                            case 5:
                                String nextMode = isStandaloneMode() ? MODE_SERVER : MODE_STANDALONE;
                                prefs.edit().putString(KEY_MODE, nextMode).apply();
                                if (isStandaloneMode()) {
                                    renderStandaloneFromCache();
                                    scheduleClockTick();
                                } else {
                                    loadCachedServerImage();
                                }
                                refreshAll(true);
                                break;
                            case 6:
                                showSettingsDialog();
                                break;
                            case 7:
                                startActivity(new Intent(Settings.ACTION_SETTINGS));
                                break;
                        }
                    }
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private void showSettingsDialog() {
        LinearLayout layout = new LinearLayout(this);
        layout.setOrientation(LinearLayout.VERTICAL);
        layout.setPadding(36, 24, 36, 12);

        TextView intLabel = new TextView(this);
        intLabel.setText("自動更新天氣間隔（分鐘，預設 30）：");
        layout.addView(intLabel);

        final EditText intInput = new EditText(this);
        intInput.setInputType(InputType.TYPE_CLASS_NUMBER);
        intInput.setText(String.valueOf(prefs.getInt(KEY_INTERVAL, 30)));
        layout.addView(intInput);

        final CheckBox keepOnBox = new CheckBox(this);
        keepOnBox.setText("保持螢幕常亮（不自動休眠）");
        keepOnBox.setChecked(prefs.getBoolean(KEY_KEEP_ON, false));
        keepOnBox.setPadding(0, 18, 0, 18);
        layout.addView(keepOnBox);

        TextView urlLabel = new TextView(this);
        urlLabel.setText("（選用）區網伺服器 PNG 網址：");
        layout.addView(urlLabel);

        final EditText urlInput = new EditText(this);
        urlInput.setText(prefs.getString(KEY_URL, DEFAULT_SERVER_URL));
        urlInput.setSingleLine(true);
        layout.addView(urlInput);

        new AlertDialog.Builder(this)
                .setTitle("看板設定")
                .setView(layout)
                .setPositiveButton("儲存並刷新", new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface dialog, int which) {
                        int mins = 30;
                        try {
                            mins = Integer.parseInt(intInput.getText().toString().trim());
                        } catch (Exception ignored) {
                        }
                        if (mins < 1) mins = 1;
                        String newUrl = urlInput.getText().toString().trim();
                        if (newUrl.isEmpty()) newUrl = DEFAULT_SERVER_URL;
                        prefs.edit()
                                .putInt(KEY_INTERVAL, mins)
                                .putBoolean(KEY_KEEP_ON, keepOnBox.isChecked())
                                .putString(KEY_URL, newUrl)
                                .apply();
                        applyKeepScreenOn();
                        refreshAll(true);
                        scheduleWeatherRefresh();
                    }
                })
                .setNegativeButton("取消", null)
                .show();
    }
}
