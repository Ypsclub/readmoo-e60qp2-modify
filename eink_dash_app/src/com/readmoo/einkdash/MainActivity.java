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
    private static final String KEY_WEEK_PREFIX = "week_city";
    private static final String KEY_CARD_PREFIX = "card_city_";

    private static final String MODE_STANDALONE = "standalone";
    private static final String MODE_SERVER = "server";
    private static final String DEFAULT_SERVER_URL = "http://192.168.1.100:8099/dashboard.png";
    private static final int DEFAULT_REFRESH_MINUTES = 60;

    private static final int CANVAS_W = 1072;
    private static final int CANVAS_H = 1448;

    private static class CityOption {
        final String name;
        final String sub;
        final String lat;
        final String lon;

        CityOption(String name, String sub, String lat, String lon) {
            this.name = name;
            this.sub = sub;
            this.lat = lat;
            this.lon = lon;
        }
    }

    private static final CityOption[] PRESET_CITIES = new CityOption[] {
            new CityOption("台北", "台北市", "25.0330", "121.5654"),
            new CityOption("新北", "新北市板橋", "25.0118", "121.4658"),
            new CityOption("基隆", "基隆市", "25.1276", "121.7392"),
            new CityOption("桃園", "桃園市", "24.9936", "121.3010"),
            new CityOption("新竹", "新竹市", "24.8138", "120.9675"),
            new CityOption("苗栗", "苗栗縣", "24.5602", "120.8214"),
            new CityOption("台中", "台中市", "24.1477", "120.6736"),
            new CityOption("彰化", "彰化市", "24.0518", "120.5161"),
            new CityOption("員林", "彰化員林", "23.9589", "120.5736"),
            new CityOption("南投", "南投市", "23.9097", "120.6852"),
            new CityOption("雲林", "雲林斗六", "23.7094", "120.5432"),
            new CityOption("嘉義", "嘉義市", "23.4801", "120.4491"),
            new CityOption("台南", "台南市", "22.9999", "120.2270"),
            new CityOption("高雄", "高雄市", "22.6273", "120.3014"),
            new CityOption("屏東", "屏東市", "22.6762", "120.4929"),
            new CityOption("宜蘭", "宜蘭市", "24.7570", "121.7533"),
            new CityOption("花蓮", "花蓮市", "23.9872", "121.6016"),
            new CityOption("台東", "台東市", "22.7583", "121.1444"),
            new CityOption("澎湖", "澎湖馬公", "23.5711", "119.5793"),
            new CityOption("金門", "金門縣", "24.4493", "118.3767"),
            new CityOption("馬祖", "連江南竿", "26.1505", "119.9293")
    };

    private static final CityOption DEFAULT_WEEK_CITY =
            new CityOption("員林", "彰化員林", "23.9589", "120.5736");
    private static final CityOption[] DEFAULT_CARD_CITIES = new CityOption[] {
            new CityOption("南投", "南投市", "23.9097", "120.6852"),
            new CityOption("員林", "彰化員林", "23.9589", "120.5736"),
            new CityOption("台中", "台中市", "24.1477", "120.6736"),
            new CityOption("台南", "台南市", "22.9999", "120.2270")
    };

    private static final String[] WEEKDAYS_ZH = new String[] {
            "", "星期日", "星期一", "星期二", "星期三", "星期四", "星期五", "星期六"
    };
    private static final String[] WEEKDAYS_SHORT_ZH = new String[] {
            "", "週日", "週一", "週二", "週三", "週四", "週五", "週六"
    };

    private static class DayForecast {
        String dateLabel;
        String dayLabel;
        int code;
        int minTemp;
        int maxTemp;
        int pop;
        boolean valid;
    }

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
    }

    @Override
    protected void onResume() {
        super.onResume();
        applyKeepScreenOn();
        if (isStandaloneMode()) {
            renderStandaloneFromCache();
        } else {
            loadCachedServerImage();
        }
        refreshAll(false);
        scheduleWeatherRefresh();
    }

    @Override
    protected void onPause() {
        super.onPause();
        handler.removeCallbacks(weatherRefreshTask);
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
        int mins = prefs.getInt(KEY_INTERVAL, DEFAULT_REFRESH_MINUTES);
        if (mins < 1) mins = 1;
        handler.postDelayed(weatherRefreshTask, mins * 60L * 1000L);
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
        conn.setRequestProperty("User-Agent", "Readmoo-E60QP2-Dashboard/2.1");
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

    private CityOption loadCity(String prefix, CityOption fallback) {
        String name = prefs.getString(prefix + "_name", null);
        String sub = prefs.getString(prefix + "_sub", null);
        String lat = prefs.getString(prefix + "_lat", null);
        String lon = prefs.getString(prefix + "_lon", null);
        if (name == null || sub == null || lat == null || lon == null) {
            return fallback;
        }
        return new CityOption(name, sub, lat, lon);
    }

    private void saveCity(SharedPreferences.Editor ed, String prefix, CityOption city) {
        ed.putString(prefix + "_name", city.name);
        ed.putString(prefix + "_sub", city.sub);
        ed.putString(prefix + "_lat", city.lat);
        ed.putString(prefix + "_lon", city.lon);
    }

    private CityOption getWeekCity() {
        return loadCity(KEY_WEEK_PREFIX, DEFAULT_WEEK_CITY);
    }

    private CityOption[] getCardCities() {
        CityOption[] out = new CityOption[4];
        for (int i = 0; i < 4; i++) {
            out[i] = loadCity(KEY_CARD_PREFIX + i, DEFAULT_CARD_CITIES[i]);
        }
        return out;
    }

    private String buildOpenMeteoUrl() {
        CityOption week = getWeekCity();
        CityOption[] cards = getCardCities();
        StringBuilder lats = new StringBuilder(week.lat);
        StringBuilder lons = new StringBuilder(week.lon);
        for (int i = 0; i < 4; i++) {
            lats.append(",").append(cards[i].lat);
            lons.append(",").append(cards[i].lon);
        }
        return "http://api.open-meteo.com/v1/forecast"
                + "?latitude=" + lats.toString()
                + "&longitude=" + lons.toString()
                + "&current=temperature_2m,relative_humidity_2m,apparent_temperature,weather_code,wind_speed_10m"
                + "&daily=weather_code,temperature_2m_max,temperature_2m_min,precipitation_probability_max"
                + "&timezone=Asia%2FTaipei&forecast_days=7";
    }

    private void fetchStandaloneWeather(final boolean userTriggered) {
        if (isFetching) return;
        isFetching = true;
        final String requestUrl = buildOpenMeteoUrl();

        new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    byte[] raw = httpGet(requestUrl);
                    String jsonStr = new String(raw, "UTF-8");
                    // Validate JSON array of 5 locations (1 week + 4 cards) before caching
                    JSONArray arr = new JSONArray(jsonStr);
                    if (arr.length() < 5) {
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
                                Toast.makeText(MainActivity.this, "天氣與一週預報已更新", Toast.LENGTH_SHORT).show();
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

    private CityWeather[] parseCities(String jsonStr, CityOption[] cardCities) {
        CityWeather[] list = new CityWeather[4];
        for (int i = 0; i < 4; i++) {
            list[i] = new CityWeather();
            list[i].name = cardCities[i].name;
            list[i].sub = cardCities[i].sub;
            list[i].valid = false;
        }
        if (jsonStr == null || jsonStr.isEmpty()) {
            return list;
        }
        try {
            JSONArray arr = new JSONArray(jsonStr);
            if (arr.length() < 5) {
                return list;
            }
            for (int i = 0; i < 4; i++) {
                JSONObject obj = arr.getJSONObject(i + 1);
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

    private DayForecast[] parseWeekForecast(String jsonStr) {
        DayForecast[] days = new DayForecast[7];
        for (int i = 0; i < 7; i++) {
            days[i] = new DayForecast();
            days[i].dateLabel = "--/--";
            days[i].dayLabel = "--";
            days[i].valid = false;
        }
        if (jsonStr == null || jsonStr.isEmpty()) {
            return days;
        }
        try {
            JSONArray arr = new JSONArray(jsonStr);
            if (arr.length() < 5) {
                return days;
            }
            JSONObject weekObj = arr.getJSONObject(0);
            JSONObject daily = weekObj.getJSONObject("daily");
            JSONArray times = daily.getJSONArray("time");
            JSONArray tmin = daily.getJSONArray("temperature_2m_min");
            JSONArray tmax = daily.getJSONArray("temperature_2m_max");
            JSONArray pop = daily.getJSONArray("precipitation_probability_max");
            JSONArray codes = daily.getJSONArray("weather_code");

            TimeZone tz = TimeZone.getTimeZone("Asia/Taipei");
            Calendar todayCal = Calendar.getInstance(tz);
            String todayIso = String.format(Locale.US, "%04d-%02d-%02d",
                    todayCal.get(Calendar.YEAR),
                    todayCal.get(Calendar.MONTH) + 1,
                    todayCal.get(Calendar.DAY_OF_MONTH));
            Calendar tmrCal = (Calendar) todayCal.clone();
            tmrCal.add(Calendar.DAY_OF_MONTH, 1);
            String tmrIso = String.format(Locale.US, "%04d-%02d-%02d",
                    tmrCal.get(Calendar.YEAR),
                    tmrCal.get(Calendar.MONTH) + 1,
                    tmrCal.get(Calendar.DAY_OF_MONTH));

            int count = Math.min(7, times.length());
            for (int i = 0; i < count; i++) {
                String dateStr = times.optString(i, "");
                String[] parts = dateStr.split("-");
                if (parts.length == 3) {
                    int y = Integer.parseInt(parts[0]);
                    int m = Integer.parseInt(parts[1]);
                    int d = Integer.parseInt(parts[2]);
                    Calendar cal = Calendar.getInstance(tz);
                    cal.set(y, m - 1, d, 12, 0, 0);
                    days[i].dateLabel = String.format(Locale.US, "%02d/%02d", m, d);
                    if (dateStr.equals(todayIso)) {
                        days[i].dayLabel = "今日";
                    } else if (dateStr.equals(tmrIso)) {
                        days[i].dayLabel = "明日";
                    } else {
                        days[i].dayLabel = WEEKDAYS_SHORT_ZH[cal.get(Calendar.DAY_OF_WEEK)];
                    }
                }
                days[i].code = codes.optInt(i, 0);
                days[i].minTemp = (int) Math.round(tmin.optDouble(i, 0));
                days[i].maxTemp = (int) Math.round(tmax.optDouble(i, 0));
                days[i].pop = pop.isNull(i) ? 0 : pop.optInt(i, 0);
                days[i].valid = true;
            }
        } catch (Exception ignored) {
        }
        return days;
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

    private void drawWeatherIcon(Canvas c, float cx, float cy, int code, float scale) {
        c.save();
        c.translate(cx, cy);
        c.scale(scale, scale);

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
            c.drawCircle(0f, 0f, 20f, stroke);
            for (int deg = 0; deg < 360; deg += 45) {
                double rad = Math.toRadians(deg);
                float x1 = (float) (Math.cos(rad) * 28f);
                float y1 = (float) (Math.sin(rad) * 28f);
                float x2 = (float) (Math.cos(rad) * 37f);
                float y2 = (float) (Math.sin(rad) * 37f);
                c.drawLine(x1, y1, x2, y2, stroke);
            }
        } else if (code == 2 || code == 3 || code == 45 || code == 48) {
            // Cloud
            RectF base = new RectF(-34f, -6f, 34f, 22f);
            c.drawRoundRect(base, 14f, 14f, fill);
            c.drawRoundRect(base, 14f, 14f, stroke);
            c.drawCircle(-6f, -8f, 18f, fill);
            c.drawCircle(-6f, -8f, 18f, stroke);
            c.drawRect(-24f, 2f, 24f, 19f, fill);
            c.drawLine(-24f, 22f, 24f, 22f, stroke);
        } else {
            // Rain cloud
            RectF base = new RectF(-34f, -18f, 34f, 8f);
            c.drawRoundRect(base, 12f, 12f, fill);
            c.drawRoundRect(base, 12f, 12f, stroke);
            c.drawCircle(-6f, -20f, 16f, fill);
            c.drawCircle(-6f, -20f, 16f, stroke);
            c.drawRect(-24f, -10f, 24f, 5f, fill);
            c.drawLine(-24f, 8f, 24f, 8f, stroke);
            c.drawLine(-18f, 18f, -24f, 32f, stroke);
            c.drawLine(0f, 18f, -6f, 32f, stroke);
            c.drawLine(18f, 18f, 12f, 32f, stroke);
        }
        c.restore();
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
        int bat = getBatteryPercent();
        String syncStr = prefs.getString(KEY_LAST_SYNC, "尚未更新");
        String cachedJson = prefs.getString(KEY_CACHED_JSON, "");

        Paint pLine = new Paint(Paint.ANTI_ALIAS_FLAG);
        pLine.setColor(Color.BLACK);
        pLine.setStrokeWidth(4f);

        Paint pLightLine = new Paint(Paint.ANTI_ALIAS_FLAG);
        pLightLine.setColor(Color.rgb(150, 150, 150));
        pLightLine.setStrokeWidth(2f);

        Paint pColSep = new Paint(Paint.ANTI_ALIAS_FLAG);
        pColSep.setColor(Color.rgb(190, 190, 190));
        pColSep.setStrokeWidth(1.5f);

        Paint pCardBorder = new Paint(Paint.ANTI_ALIAS_FLAG);
        pCardBorder.setColor(Color.BLACK);
        pCardBorder.setStyle(Paint.Style.STROKE);
        pCardBorder.setStrokeWidth(4f);

        Paint pCardBg = new Paint(Paint.ANTI_ALIAS_FLAG);
        pCardBg.setColor(Color.rgb(246, 246, 246));
        pCardBg.setStyle(Paint.Style.FILL);

        Paint pTopLeft = new Paint(Paint.ANTI_ALIAS_FLAG);
        pTopLeft.setColor(Color.BLACK);
        pTopLeft.setTypeface(Typeface.DEFAULT_BOLD);
        pTopLeft.setTextSize(27f);

        Paint pTopRight = new Paint(Paint.ANTI_ALIAS_FLAG);
        pTopRight.setColor(Color.BLACK);
        pTopRight.setTypeface(Typeface.DEFAULT_BOLD);
        pTopRight.setTextSize(25f);
        pTopRight.setTextAlign(Paint.Align.RIGHT);

        Paint pWeekTitle = new Paint(Paint.ANTI_ALIAS_FLAG);
        pWeekTitle.setColor(Color.BLACK);
        pWeekTitle.setTypeface(Typeface.DEFAULT_BOLD);
        pWeekTitle.setTextSize(36f);

        Paint pWeekSub = new Paint(Paint.ANTI_ALIAS_FLAG);
        pWeekSub.setColor(Color.rgb(75, 75, 75));
        pWeekSub.setTextSize(24f);
        pWeekSub.setTextAlign(Paint.Align.RIGHT);

        Paint pWeekDay = new Paint(Paint.ANTI_ALIAS_FLAG);
        pWeekDay.setColor(Color.BLACK);
        pWeekDay.setTypeface(Typeface.DEFAULT_BOLD);
        pWeekDay.setTextSize(28f);
        pWeekDay.setTextAlign(Paint.Align.CENTER);

        Paint pWeekDate = new Paint(Paint.ANTI_ALIAS_FLAG);
        pWeekDate.setColor(Color.rgb(85, 85, 85));
        pWeekDate.setTextSize(23f);
        pWeekDate.setTextAlign(Paint.Align.CENTER);

        Paint pWeekDesc = new Paint(Paint.ANTI_ALIAS_FLAG);
        pWeekDesc.setColor(Color.BLACK);
        pWeekDesc.setTypeface(Typeface.DEFAULT_BOLD);
        pWeekDesc.setTextSize(24f);
        pWeekDesc.setTextAlign(Paint.Align.CENTER);

        Paint pWeekTemp = new Paint(Paint.ANTI_ALIAS_FLAG);
        pWeekTemp.setColor(Color.BLACK);
        pWeekTemp.setTypeface(Typeface.DEFAULT_BOLD);
        pWeekTemp.setTextSize(26f);
        pWeekTemp.setTextAlign(Paint.Align.CENTER);

        Paint pWeekPop = new Paint(Paint.ANTI_ALIAS_FLAG);
        pWeekPop.setColor(Color.rgb(60, 60, 60));
        pWeekPop.setTextSize(22f);
        pWeekPop.setTextAlign(Paint.Align.CENTER);

        Paint pCity = new Paint(Paint.ANTI_ALIAS_FLAG);
        pCity.setColor(Color.BLACK);
        pCity.setTypeface(Typeface.DEFAULT_BOLD);
        pCity.setTextSize(44f);

        Paint pSub = new Paint(Paint.ANTI_ALIAS_FLAG);
        pSub.setColor(Color.rgb(90, 90, 90));
        pSub.setTextSize(25f);

        Paint pTemp = new Paint(Paint.ANTI_ALIAS_FLAG);
        pTemp.setColor(Color.BLACK);
        pTemp.setTypeface(Typeface.DEFAULT_BOLD);
        pTemp.setTextSize(86f);

        Paint pDesc = new Paint(Paint.ANTI_ALIAS_FLAG);
        pDesc.setColor(Color.BLACK);
        pDesc.setTypeface(Typeface.DEFAULT_BOLD);
        pDesc.setTextSize(32f);

        Paint pInfo = new Paint(Paint.ANTI_ALIAS_FLAG);
        pInfo.setColor(Color.rgb(45, 45, 45));
        pInfo.setTextSize(27f);

        Paint pSmall = new Paint(Paint.ANTI_ALIAS_FLAG);
        pSmall.setColor(Color.rgb(75, 75, 75));
        pSmall.setTextSize(25f);

        int margin = 46;

        // Top Bar (no live clock to avoid 1-minute e-ink refresh)
        String leftBar = year + " 年 " + month + " 月 " + day + " 日  " + wd + "（民國 " + roc + " 年）";
        c.drawText(leftBar, margin, 58f, pTopLeft);

        String rightBar = (lastError != null ? "離線快取 " : "更新 ") + syncStr
                + (bat >= 0 ? ("  ·  電量 " + bat + "%") : "");
        c.drawText(rightBar, CANVAS_W - margin, 58f, pTopRight);
        c.drawLine(margin, 80f, CANVAS_W - margin, 80f, pLine);

        // Upper Panel: 7-Day Weather Forecast
        CityOption weekCity = getWeekCity();
        float weekLeft = margin;
        float weekTop = 98f;
        float weekRight = CANVAS_W - margin;
        float weekBottom = 466f;
        c.drawRoundRect(new RectF(weekLeft, weekTop, weekRight, weekBottom), 22f, 22f, pCardBorder);

        c.drawText(weekCity.name + "一週天氣預測", weekLeft + 28f, 142f, pWeekTitle);
        String weekStatus = (lastError != null)
                ? "離線顯示快取 · 請確認手機熱點"
                : (weekCity.sub + " · 未來 7 日高低溫與降雨");
        c.drawText(weekStatus, weekRight - 28f, 140f, pWeekSub);
        c.drawLine(weekLeft + 20f, 162f, weekRight - 20f, 162f, pLightLine);

        DayForecast[] weekDays = parseWeekForecast(cachedJson);
        boolean hasAnyDay = false;
        for (int d = 0; d < 7; d++) {
            if (weekDays[d].valid) {
                hasAnyDay = true;
                break;
            }
        }

        if (hasAnyDay) {
            float innerLeft = 54f;
            float innerRight = 1018f;
            float colW = (innerRight - innerLeft) / 7f;
            for (int d = 0; d < 7; d++) {
                if (d > 0) {
                    float sepX = innerLeft + d * colW;
                    c.drawLine(sepX, 176f, sepX, 450f, pColSep);
                }
                float cx = innerLeft + (d + 0.5f) * colW;
                DayForecast df = weekDays[d];
                c.drawText(df.dayLabel, cx, 202f, pWeekDay);
                c.drawText(df.dateLabel, cx, 234f, pWeekDate);
                if (df.valid) {
                    drawWeatherIcon(c, cx, 286f, df.code, 0.80f);
                    c.drawText(wmoDesc(df.code), cx, 352f, pWeekDesc);
                    c.drawText(df.minTemp + "°~" + df.maxTemp + "°", cx, 394f, pWeekTemp);
                    c.drawText("降雨 " + df.pop + "%", cx, 434f, pWeekPop);
                } else {
                    pWeekDate.setColor(Color.rgb(110, 110, 110));
                    c.drawText("待更新", cx, 352f, pWeekDate);
                    pWeekDate.setColor(Color.rgb(85, 85, 85));
                }
            }
        } else {
            Paint pEmpty = new Paint(Paint.ANTI_ALIAS_FLAG);
            pEmpty.setColor(Color.rgb(75, 75, 75));
            pEmpty.setTextSize(28f);
            pEmpty.setTextAlign(Paint.Align.CENTER);
            c.drawText("尚未取得" + weekCity.name + "一週預報，連上手機熱點後將自動更新", CANVAS_W / 2f, 315f, pEmpty);
        }

        // Lower Section: 2x2 City Weather Cards
        CityOption[] cardCities = getCardCities();
        CityWeather[] cities = parseCities(cachedJson, cardCities);
        int gap = 24;
        int cardW = (CANVAS_W - 2 * margin - gap) / 2;
        int cardH = 418;
        int startY = 490;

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
            c.drawText(cw.name, left + 28f, top + 58f, pCity);
            c.drawText(cw.sub, left + 128f, top + 54f, pSub);

            c.drawLine(left + 24f, top + 76f, right - 24f, top + 76f, pLightLine);

            if (cw.valid) {
                drawWeatherIcon(c, left + 72f, top + 148f, cw.code, 0.95f);
                c.drawText(cw.temp + "°C", left + 134f, top + 174f, pTemp);
                c.drawText(wmoDesc(cw.code), left + 28f, top + 230f, pDesc);

                c.drawText("體感 " + cw.apparent + "°C   ·   濕度 " + cw.humidity + "%",
                        left + 28f, top + 274f, pInfo);
                c.drawText("今日 " + cw.todayMin + "° ~ " + cw.todayMax + "°C   降雨 " + cw.todayPop + "%",
                        left + 28f, top + 314f, pInfo);

                RectF tmrBox = new RectF(left + 20f, top + 338f, right - 20f, bottom - 18f);
                c.drawRoundRect(tmrBox, 12f, 12f, pCardBg);
                c.drawText("明日 " + wmoDesc(cw.tmrCode) + "  " + cw.tmrMin + "°~" + cw.tmrMax + "°  降雨 " + cw.tmrPop + "%",
                        left + 32f, top + 379f, pSmall);
            } else {
                c.drawText("尚未取得天氣資料", left + 28f, top + 176f, pDesc);
                c.drawText("請輕觸螢幕 → Wi-Fi 設定", left + 28f, top + 232f, pInfo);
                c.drawText("連上手機熱點後即自動更新", left + 28f, top + 276f, pInfo);
            }
        }

        // Bottom status & hint bar
        int footerY = 1374;
        c.drawLine(margin, footerY, CANVAS_W - margin, footerY, pLightLine);
        Paint pFooter = new Paint(Paint.ANTI_ALIAS_FLAG);
        pFooter.setColor(Color.rgb(60, 60, 60));
        pFooter.setTextSize(25f);
        pFooter.setTextAlign(Paint.Align.CENTER);
        c.drawText("輕觸螢幕開啟選單：立即刷新  /  讀墨書櫃  /  KOReader  /  Wi-Fi  /  設定",
                CANVAS_W / 2f, 1418f, pFooter);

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
                : "切換為：獨立直連模式（自訂城市天氣）";
        final String[] items = new String[] {
                "立即刷新天氣 / 看板",
                "城市設定（一週預報 / 四格城市）",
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
                                showCitySettingsDialog();
                                break;
                            case 2:
                                startActivity(new Intent(Settings.ACTION_WIFI_SETTINGS));
                                break;
                            case 3:
                                launchPackage("com.readmoo.mooreader.eink", "Readmoo 讀墨");
                                break;
                            case 4:
                                launchPackage("org.koreader.launcher", "KOReader");
                                break;
                            case 5:
                                Intent home = new Intent(Intent.ACTION_MAIN);
                                home.setClassName("com.android.launcher", "com.android.launcher2.Launcher");
                                home.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                                try {
                                    startActivity(home);
                                } catch (Exception e) {
                                    Toast.makeText(MainActivity.this, "無法開啟 Launcher2", Toast.LENGTH_SHORT).show();
                                }
                                break;
                            case 6:
                                String nextMode = isStandaloneMode() ? MODE_SERVER : MODE_STANDALONE;
                                prefs.edit().putString(KEY_MODE, nextMode).apply();
                                if (isStandaloneMode()) {
                                    renderStandaloneFromCache();
                                } else {
                                    loadCachedServerImage();
                                }
                                refreshAll(true);
                                break;
                            case 7:
                                showSettingsDialog();
                                break;
                            case 8:
                                startActivity(new Intent(Settings.ACTION_SETTINGS));
                                break;
                        }
                    }
                })
                .setNegativeButton("取消", null)
                .show();
    }

    private void showCitySettingsDialog() {
        CityOption week = getWeekCity();
        CityOption[] cards = getCardCities();
        String[] rows = new String[] {
                "一週天氣城市：" + week.name + "（" + week.sub + "）",
                "看板城市 1（左上）：" + cards[0].name + "（" + cards[0].sub + "）",
                "看板城市 2（右上）：" + cards[1].name + "（" + cards[1].sub + "）",
                "看板城市 3（左下）：" + cards[2].name + "（" + cards[2].sub + "）",
                "看板城市 4（右下）：" + cards[3].name + "（" + cards[3].sub + "）"
        };
        new AlertDialog.Builder(this)
                .setTitle("選擇要修改的天氣城市")
                .setItems(rows, new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface dialog, int which) {
                        showCityPickerDialog(which);
                    }
                })
                .setNeutralButton("恢復預設", new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface dialog, int which) {
                        SharedPreferences.Editor ed = prefs.edit();
                        saveCity(ed, KEY_WEEK_PREFIX, DEFAULT_WEEK_CITY);
                        for (int i = 0; i < 4; i++) {
                            saveCity(ed, KEY_CARD_PREFIX + i, DEFAULT_CARD_CITIES[i]);
                        }
                        ed.remove(KEY_CACHED_JSON);
                        ed.apply();
                        if (isStandaloneMode()) {
                            renderStandaloneFromCache();
                        }
                        refreshAll(true);
                    }
                })
                .setNegativeButton("關閉", null)
                .show();
    }

    private void applyCityChoice(int slotIndex, CityOption chosen) {
        String prefix = (slotIndex == 0) ? KEY_WEEK_PREFIX : (KEY_CARD_PREFIX + (slotIndex - 1));
        SharedPreferences.Editor ed = prefs.edit();
        saveCity(ed, prefix, chosen);
        ed.remove(KEY_CACHED_JSON);
        ed.apply();
        if (isStandaloneMode()) {
            renderStandaloneFromCache();
        }
        refreshAll(true);
    }

    private void showCityPickerDialog(final int slotIndex) {
        String title = (slotIndex == 0)
                ? "選擇一週天氣城市"
                : ("選擇看板城市 " + slotIndex);
        String[] labels = new String[PRESET_CITIES.length + 1];
        for (int i = 0; i < PRESET_CITIES.length; i++) {
            labels[i] = PRESET_CITIES[i].name + "（" + PRESET_CITIES[i].sub + "）";
        }
        labels[PRESET_CITIES.length] = "自訂城市名稱與經緯度...";

        new AlertDialog.Builder(this)
                .setTitle(title)
                .setItems(labels, new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface dialog, int which) {
                        if (which < PRESET_CITIES.length) {
                            applyCityChoice(slotIndex, PRESET_CITIES[which]);
                        } else {
                            showCustomCityDialog(slotIndex);
                        }
                    }
                })
                .setNegativeButton("返回", new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface dialog, int which) {
                        showCitySettingsDialog();
                    }
                })
                .show();
    }

    private void showCustomCityDialog(final int slotIndex) {
        String prefix = (slotIndex == 0) ? KEY_WEEK_PREFIX : (KEY_CARD_PREFIX + (slotIndex - 1));
        CityOption current = (slotIndex == 0)
                ? getWeekCity()
                : loadCity(prefix, DEFAULT_CARD_CITIES[slotIndex - 1]);

        LinearLayout layout = new LinearLayout(this);
        layout.setOrientation(LinearLayout.VERTICAL);
        layout.setPadding(36, 20, 36, 10);

        TextView nameLabel = new TextView(this);
        nameLabel.setText("城市簡稱（例如：草屯）：");
        layout.addView(nameLabel);
        final EditText nameInput = new EditText(this);
        nameInput.setText(current.name);
        nameInput.setSingleLine(true);
        layout.addView(nameInput);

        TextView subLabel = new TextView(this);
        subLabel.setText("顯示副標題（例如：南投草屯）：");
        layout.addView(subLabel);
        final EditText subInput = new EditText(this);
        subInput.setText(current.sub);
        subInput.setSingleLine(true);
        layout.addView(subInput);

        TextView latLabel = new TextView(this);
        latLabel.setText("緯度 Latitude（例如：23.9756）：");
        layout.addView(latLabel);
        final EditText latInput = new EditText(this);
        latInput.setInputType(InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_FLAG_DECIMAL | InputType.TYPE_NUMBER_FLAG_SIGNED);
        latInput.setText(current.lat);
        latInput.setSingleLine(true);
        layout.addView(latInput);

        TextView lonLabel = new TextView(this);
        lonLabel.setText("經度 Longitude（例如：120.6845）：");
        layout.addView(lonLabel);
        final EditText lonInput = new EditText(this);
        lonInput.setInputType(InputType.TYPE_CLASS_NUMBER | InputType.TYPE_NUMBER_FLAG_DECIMAL | InputType.TYPE_NUMBER_FLAG_SIGNED);
        lonInput.setText(current.lon);
        lonInput.setSingleLine(true);
        layout.addView(lonInput);

        new AlertDialog.Builder(this)
                .setTitle("自訂城市與經緯度")
                .setView(layout)
                .setPositiveButton("儲存並刷新", new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface dialog, int which) {
                        String name = nameInput.getText().toString().trim();
                        String sub = subInput.getText().toString().trim();
                        String latStr = latInput.getText().toString().trim();
                        String lonStr = lonInput.getText().toString().trim();
                        if (name.isEmpty()) {
                            Toast.makeText(MainActivity.this, "請輸入城市名稱", Toast.LENGTH_SHORT).show();
                            return;
                        }
                        if (sub.isEmpty()) sub = name;
                        try {
                            Double.parseDouble(latStr);
                            Double.parseDouble(lonStr);
                        } catch (Exception e) {
                            Toast.makeText(MainActivity.this, "經緯度格式不正確", Toast.LENGTH_SHORT).show();
                            return;
                        }
                        applyCityChoice(slotIndex, new CityOption(name, sub, latStr, lonStr));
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
        intLabel.setText("自動更新天氣間隔（分鐘，預設 60）：");
        layout.addView(intLabel);

        final EditText intInput = new EditText(this);
        intInput.setInputType(InputType.TYPE_CLASS_NUMBER);
        intInput.setText(String.valueOf(prefs.getInt(KEY_INTERVAL, DEFAULT_REFRESH_MINUTES)));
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
                        int mins = DEFAULT_REFRESH_MINUTES;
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
