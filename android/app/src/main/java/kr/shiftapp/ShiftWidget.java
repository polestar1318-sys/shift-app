package kr.shiftapp;

import android.app.AlarmManager;
import android.app.PendingIntent;
import android.appwidget.AppWidgetManager;
import android.appwidget.AppWidgetProvider;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.res.Configuration;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.Typeface;
import android.net.Uri;
import android.os.Bundle;
import android.widget.RemoteViews;
import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.time.LocalDate;
import java.time.ZoneId;
import org.json.JSONArray;
import org.json.JSONObject;

/** 오늘 근무 + 날씨 위젯. 크기에 맞춰 그림 한 장으로 그린다. */
public class ShiftWidget extends AppWidgetProvider {
    static final String TICK = "kr.shiftapp.TICK";
    static final String[] WD = {"월", "화", "수", "목", "금", "토", "일"};

    static SharedPreferences prefs(Context c) { return c.getSharedPreferences("shift", Context.MODE_PRIVATE); }
    static int[] ids(Context c) { return AppWidgetManager.getInstance(c).getAppWidgetIds(new ComponentName(c, ShiftWidget.class)); }

    @Override public void onReceive(Context c, Intent i) {
        String a = i.getAction();
        if (AppWidgetManager.ACTION_APPWIDGET_OPTIONS_CHANGED.equals(a)) { draw(c); return; }
        if (AppWidgetManager.ACTION_APPWIDGET_DELETED.equals(a) || AppWidgetManager.ACTION_APPWIDGET_DISABLED.equals(a)) { super.onReceive(c, i); return; }
        Context app = c.getApplicationContext();
        draw(app);
        if (ids(app).length == 0) return;
        nextMidnight(app);
        PendingResult r = goAsync();
        new Thread(() -> { try { update(app); } finally { r.finish(); } }).start();
    }

    /** 앱을 열었을 때: 바로 그리고 날씨가 오래됐으면 새로 받는다. */
    static void refresh(Context c) {
        Context app = c.getApplicationContext();
        if (ids(app).length == 0) return;
        nextMidnight(app);
        new Thread(() -> { draw(app); update(app); }).start();
    }

    /** 같이 보는 일정과 날씨를 함께 받는다. 하나가 늦어도 먼저 온 것부터 그린다. */
    private static void update(Context app) {
        Thread t = new Thread(() -> { if (Room.fetch(app)) draw(app); });
        t.start();
        if (fetch(app)) draw(app);
        try { t.join(8500); } catch (InterruptedException ignored) { }
    }

    private static void nextMidnight(Context c) {
        long t = LocalDate.now().plusDays(1).atStartOfDay(ZoneId.systemDefault()).toInstant().toEpochMilli() + 5000;
        PendingIntent p = PendingIntent.getBroadcast(c, 1, new Intent(c, ShiftWidget.class).setAction(TICK), PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
        c.getSystemService(AlarmManager.class).set(AlarmManager.RTC, t, p);
    }

    /** 기상청·에어코리아 값을 모아 둔 곳. 지역마다 파일 하나 */
    static final String DATA = "https://raw.githubusercontent.com/shwimpyo-app/shwimpyo-app.github.io/data/";

    /** 관측값을 먼저 받고, 못 받거나 너무 오래됐을 때만 예측 자료로 대신한다. */
    private static synchronized boolean fetch(Context c) {
        SharedPreferences p = prefs(c);
        String lat = p.getString("lat", null), lon = p.getString("lon", null);
        long now = System.currentTimeMillis();
        if (lat == null || lon == null || Math.abs(now - p.getLong("ftime", 0)) < 10 * 60000L) return false;
        try {
            JSONObject w = new JSONObject(get(DATA + lat + "_" + lon + ".json"));
            long at = w.getJSONObject("current").getLong("at");
            w.getJSONObject("current").getDouble("temperature_2m");
            if (Math.abs(now - at) < 3 * 3600000L && lat.equals(p.getString("lat", null))) {
                p.edit().putString("weather", w.toString()).putLong("wtime", at).putString("air", w.toString()).putLong("ftime", now).apply();
                return true;
            }
        } catch (Exception ignored) { }
        return fetchModel(c);
    }

    /** 고른 측정소 값 [미세먼지, 초미세먼지]. 그 측정소가 쉬면 대표 측정소, 그것도 없으면 지역 안 아무 곳. 4시간 넘은 값은 쓰지 않는다. */
    static double[] measured(SharedPreferences p, StringBuilder name) {
        try {
            JSONObject o = new JSONObject(p.getString("air", "{}")), a = o.getJSONObject("air");
            java.util.ArrayList<String> order = new java.util.ArrayList<>();
            order.add(p.getString("station", "")); order.add(o.optString("d"));
            for (java.util.Iterator<String> i = a.keys(); i.hasNext(); ) order.add(i.next());
            for (String s : order) {
                JSONArray v = a.optJSONArray(s);
                if (v == null || Math.abs(System.currentTimeMillis() - v.optLong(2)) > 4 * 3600000L) continue;
                name.append(s);
                return new double[]{v.optDouble(0, 0), v.optDouble(1, 0)};
            }
        } catch (Exception ignored) { }
        return null;
    }

    private static boolean fetchModel(Context c) {
        boolean[] ok = new boolean[1];
        Thread t = new Thread(() -> ok[0] = fetchDust(c));
        t.start();
        boolean w = fetchWeather(c);
        try { t.join(9000); } catch (InterruptedException ignored) { }
        return w | ok[0];
    }

    static String get(String url) throws Exception {
        HttpURLConnection h = (HttpURLConnection) new URL(url).openConnection();
        try {
            h.setConnectTimeout(4000);
            h.setReadTimeout(4000);
            if (h.getResponseCode() != 200) throw new java.io.IOException();
            ByteArrayOutputStream o = new ByteArrayOutputStream();
            byte[] buf = new byte[4096];
            try (InputStream in = h.getInputStream()) { for (int n; (n = in.read(buf)) > 0; ) o.write(buf, 0, n); }
            return o.toString("UTF-8");
        } finally { h.disconnect(); }
    }

    private static boolean fetchDust(Context c) {
        SharedPreferences p = prefs(c);
        String lat = p.getString("lat", null), lon = p.getString("lon", null);
        if (lat == null || lon == null || Math.abs(System.currentTimeMillis() - p.getLong("dtime", 0)) < 20 * 60000L) return false;
        try {
            JSONObject a = new JSONObject(get("https://air-quality-api.open-meteo.com/v1/air-quality?latitude=" + lat + "&longitude=" + lon
                + "&current=pm10,pm2_5&timezone=Asia%2FSeoul")).getJSONObject("current");
            float pm10 = (float) a.getDouble("pm10"), pm25 = (float) a.getDouble("pm2_5");
            if (!lat.equals(p.getString("lat", null))) return false;
            p.edit().putFloat("pm10", pm10).putFloat("pm25", pm25).putLong("dtime", System.currentTimeMillis()).apply();
            return true;
        } catch (Exception e) { return false; }
    }

    /**
     * 미세미세 앱과 같은 8단계. 미세먼지와 초미세먼지 가운데 나쁜 쪽.
     * 앞의 네 경계(보통까지)는 2027-01-01 미세미세 공개 지도의 전국 측정소 값과 맞춰 보았다.
     * 나쁨 위의 경계는 그날 그만큼 나쁜 곳이 없어 WHO 중간 목표(75·100·150, 37·50·75)로 두었다.
     */
    static final int[] P10 = {10, 22, 35, 45, 75, 100, 150}, P25 = {5, 9, 12, 15, 37, 50, 75};
    static int dust(float pm10, float pm25) {
        int a = 0, b = 0;
        while (a < 7 && Math.round(pm10) > P10[a]) a++;
        while (b < 7 && Math.round(pm25) > P25[b]) b++;
        return Math.max(a, b);
    }
    static final String[] DUST = {"최고 좋음", "좋음", "양호", "보통", "나쁨", "상당히 나쁨", "매우 나쁨", "최악"};
    static final int[] DUST_C = {0xff2472dc, 0xff1a86d0, 0xff0a9aa8, 0xff3a9a3e, 0xffe8790c, 0xffe65100, 0xffdc3a36, 0xff8a8f99};

    private static boolean fetchWeather(Context c) {
        SharedPreferences p = prefs(c);
        String lat = p.getString("lat", null), lon = p.getString("lon", null);
        if (lat == null || lon == null || Math.abs(System.currentTimeMillis() - p.getLong("wtime", 0)) < 20 * 60000L) return false;
        try {
            JSONObject w = new JSONObject(get("https://api.open-meteo.com/v1/forecast?latitude=" + lat + "&longitude=" + lon
                + "&current=temperature_2m,weather_code,is_day&daily=weather_code,temperature_2m_max,temperature_2m_min,precipitation_probability_max&timezone=Asia%2FSeoul&forecast_days=7"));
            w.getJSONObject("current").getDouble("temperature_2m");
            if (!lat.equals(p.getString("lat", null))) return false;
            p.edit().putString("weather", w.toString()).putLong("wtime", System.currentTimeMillis()).apply();
            return true;
        } catch (Exception e) { return false; }
    }

    static synchronized void draw(Context c) {
        AppWidgetManager m = AppWidgetManager.getInstance(c);
        for (int id : ids(c)) {
            Bundle o = m.getAppWidgetOptions(id);
            boolean land = c.getResources().getConfiguration().orientation == Configuration.ORIENTATION_LANDSCAPE;
            int w = o.getInt(land ? AppWidgetManager.OPTION_APPWIDGET_MAX_WIDTH : AppWidgetManager.OPTION_APPWIDGET_MIN_WIDTH, 0);
            int h = o.getInt(land ? AppWidgetManager.OPTION_APPWIDGET_MIN_HEIGHT : AppWidgetManager.OPTION_APPWIDGET_MAX_HEIGHT, 0);
            if (w <= 0) w = 330;
            if (h <= 0) h = 180;
            StringBuilder say = new StringBuilder();
            RemoteViews v = new RemoteViews(c.getPackageName(), R.layout.widget);
            v.setImageViewBitmap(R.id.img, new Painter(c, Math.min(w, 700), Math.min(h, 500), say).bmp);
            v.setContentDescription(R.id.img, say.toString());
            v.setOnClickPendingIntent(R.id.img, PendingIntent.getActivity(c, 0, new Intent(c, MainActivity.class).setAction(Intent.ACTION_MAIN), PendingIntent.FLAG_IMMUTABLE));
            // 날씨 쪽을 누르면 네이버에서 그 지역 날씨를 연다. 지역을 안 골랐으면 앱을 연다
            String city = prefs(c).getString("city", "");
            v.setOnClickPendingIntent(R.id.wx, PendingIntent.getActivity(c, 2, city.isEmpty() ? new Intent(c, MainActivity.class).setAction(Intent.ACTION_MAIN)
                : new Intent(Intent.ACTION_VIEW, Uri.parse("https://search.naver.com/search.naver?query=" + Uri.encode(city + " 날씨"))), PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT));
            m.updateAppWidget(id, v);
        }
    }

    static String icon(int code, boolean day) {
        if (code == 0) return day ? "sun" : "moon";
        if (code <= 2) return day ? "part" : "cloud";
        if (code == 3) return "cloud";
        if (code <= 48) return "fog";
        if (code >= 95) return "bolt";
        if ((code >= 71 && code <= 77) || code == 85 || code == 86) return "snow";
        return "rain";
    }
    static String word(int code) {
        if (code == 0) return "맑음";
        if (code == 1) return "구름 조금";
        if (code == 2) return "구름 많음";
        if (code == 3) return "흐림";
        if (code <= 48) return "안개";
        if (code >= 95) return "천둥번개";
        if ((code >= 71 && code <= 77) || code == 85 || code == 86) return "눈";
        return "비";
    }

    static class Painter {
        private int RED = 0xffea6a66, REST = 0xffffb4ae;
        private final Typeface medium, heavy;
        final Bitmap bmp;
        private final Canvas cv;
        private final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.SUBPIXEL_TEXT_FLAG);
        private final float d;
        private JSONObject st, evs;
        private int bg = 0xffffffff, ink = 0xff1c2333, muted = 0xff667089, accent = 0xff4257d6;

        Painter(Context c, int w, int h, StringBuilder say) {
            medium = c.getResources().getFont(R.font.shwim_m);
            heavy = c.getResources().getFont(R.font.shwim_b);
            float den = Math.min(c.getResources().getDisplayMetrics().density, 3f);
            float s = Math.max(.72f, Math.min(1.3f, Math.min(w / 330f, h >= 140 ? h / 212f : h / 92f)));
            SharedPreferences pf = prefs(c);
            try { st = new JSONObject(pf.getString("state", "{}")); } catch (Exception e) { st = new JSONObject(); }
            try { evs = new JSONObject(pf.getString("ev", "{}")); } catch (Exception e) { evs = new JSONObject(); }
            // 아래 며칠 칸에 안 들어가는 먼 날의 일정·메모가 있으면, 크게 늘리지 않은 위젯에서도 한 줄을 끼운다 (그만큼 글자를 조금 줄인다)
            int today = (int) LocalDate.now().toEpochDay(), far = 0;
            if (h >= 140 && h / s < 251) for (int n = today + (w / s >= 300 ? 7 : 6); n <= today + 60 && far == 0; n++) if (plans(n) != null) far = n;
            if (far > 0) s = Math.max(.6f, Math.min(s, h / 232f));
            d = den * s;
            bmp = Bitmap.createBitmap(Math.round(w * den), Math.round(h * den), Bitmap.Config.ARGB_8888);
            cv = new Canvas(bmp);
            float W = w / s, H = h / s;
            palette(c);
            p.setColor(bg);
            cv.drawRoundRect(0, 0, bmp.getWidth(), bmp.getHeight(), 26 * den, 26 * den, p);
            JSONObject t = st.optBoolean("setup") ? shift(today) : null;
            if (t == null) {
                text("앱을 열어 근무를 맞춰 주세요", W / 2, H / 2 + 5, 16, ink, true, Paint.Align.CENTER);
                say.append("앱을 열어 근무를 맞춰 주세요");
                return;
            }
            boolean strip = h >= 140;
            float x = 22, r = W - 22, y = strip ? 0 : Math.max(-13, (H - 116) / 2);
            LocalDate now = LocalDate.now();
            String date = now.getMonthValue() + "월 " + now.getDayOfMonth() + "일 " + WD[now.getDayOfWeek().getValue() - 1] + "요일";
            float top = Math.max(far > 0 ? 130 : 110, H - 98);
            // 위젯을 크게 늘려 가운데가 비면 다가오는 일정과 메모를 적는다
            int rows = !strip || far > 0 ? 0 : Math.max(0, (int) ((top - 128) / 25));
            String name = t.optString("name");
            StringBuilder stn = new StringBuilder();
            double[] real = measured(pf, stn);
            int air = real != null ? dust((float) real[0], (float) real[1]) : pf.contains("pm10") && Math.abs(System.currentTimeMillis() - pf.getLong("dtime", 0)) < 3 * 3600000L ? dust(pf.getFloat("pm10", 0), pf.getFloat("pm25", 0)) : -1;
            boolean off = t.optBoolean("off");
            String nextT = "", nextV = "";
            for (int i = 1; i <= 60; i++) {
                JSONObject n = shift(today + i);
                if (n != null && n.optBoolean("off") != off) { nextT = off ? "다음 출근" : "다음 휴무"; nextV = i == 1 ? "내일" : i + "일 뒤"; break; }
            }
            // 오늘 일정은 한 곳에만 적는다. 가운데 목록이 있으면 거기 맨 위에 나온다
            JSONArray te = rows > 0 ? null : plans(today);
            say.append(date).append(' ').append(name).append(", ").append(nextT).append(' ').append(nextV);
            if (te == null) {
                text(nextT, x, y + 91, 12.5f, muted, false, Paint.Align.LEFT);
                text(nextV, x + width(nextT, 12.5f, false) + 5, y + 91, 12.5f, ink, true, Paint.Align.LEFT);
            } else {
                StringBuilder all = new StringBuilder();
                for (int i = 0; i < te.length(); i++) all.append(i > 0 ? ", " : "").append(te.optJSONArray(i).optString(0));
                mark(x, y + 91, parse(te.optJSONArray(0).optString(1), accent));
                text(fit(all.toString(), 13, W * .5f - 24, true), x + 11, y + 91, 13, ink, true, Paint.Align.LEFT);
                say.append(", 오늘 일정 ").append(all);
            }

            JSONObject cur = null, day = null;
            String city = pf.getString("city", "");
            try {
                JSONObject w0 = new JSONObject(pf.getString("weather", "{}"));
                day = w0.optJSONObject("daily");
                if (Math.abs(System.currentTimeMillis() - pf.getLong("wtime", 0)) < 3 * 3600000L) cur = w0.optJSONObject("current");
            } catch (Exception ignored) { }
            float right = 0, side = 84;
            int k = dayIndex(day, now);
            if (city.isEmpty()) {
                side = width("날씨 지역을 골라 주세요", 13, false);
                text("앱 설정에서", r, y + 46, 13, muted, false, Paint.Align.RIGHT);
                text("날씨 지역을 골라 주세요", r, y + 64, 13, muted, false, Paint.Align.RIGHT);
            } else if (cur == null && k < 0) {
                right = width(city, 12.5f, false);
                text(city, r, y + 31, 12.5f, muted, false, Paint.Align.RIGHT);
                text("날씨 받는 중", r, y + 62, 13, muted, false, Paint.Align.RIGHT);
            } else {
                int code = cur != null ? cur.optInt("weather_code") : num(day, "weather_code", k);
                String temp = cur != null ? Math.round(cur.optDouble("temperature_2m")) + "°" : num(day, "temperature_2m_max", k) + "°";
                String place = fit(city, 12.5f, W * .25f, false) + (air < 0 ? " " + word(code) : " · 미세먼지 "), grade = air < 0 ? "" : DUST[air];
                float gw = width(grade, 12.5f, true);
                right = gw + width(place, 12.5f, false);
                text(place, r - right, y + 31, 12.5f, muted, false, Paint.Align.LEFT);
                if (air >= 0) text(grade, r - gw, y + 31, 12.5f, DUST_C[air], true, Paint.Align.LEFT);
                side = width(temp, 34, false) + 33;
                text(temp, r + 3, y + 69, 34, ink, false, Paint.Align.RIGHT);
                weather(icon(code, cur == null || cur.optInt("is_day", 1) == 1), r - width(temp, 34, false) - 20, y + 57, 13);
                if (k >= 0) text(num(day, "temperature_2m_min", k) + "° / " + num(day, "temperature_2m_max", k) + "°   비 " + num(day, "precipitation_probability_max", k) + "%", r, y + 91, 12.5f, muted, false, Paint.Align.RIGHT);
                say.append(", ").append(city).append(' ').append(word(code)).append(' ').append(temp);
                if (air >= 0) say.append(", 미세먼지 ").append(DUST[air]).append(real != null ? " (" + stn + " 측정소)" : "");
            }
            // 날짜와 근무를 한 줄에 나란히. 자리가 모자라면 요일을 짧게 하고, 그래도 모자라면 같이 줄인다
            float f = 1, left = r - side - 10 - x;
            String dl = date;
            while (f > .5f && width(dl, 20 * f, true) + 9 * f + width(name, 31 * f, true) > left) {
                if (f < .9f && dl.endsWith("요일")) { dl = dl.substring(0, dl.length() - 2); f = 1; } else f -= .02f;
            }
            text(dl, x, y + 68, 20 * f, ink, true, Paint.Align.LEFT);
            text(name, x + width(dl, 20 * f, true) + 9 * f, y + 68, 31 * f, tint(color(t), .62f, ink), true, Paint.Align.LEFT);
            text("오늘", x, y + 31, 12.5f, muted, false, Paint.Align.LEFT);
            JSONArray hd = hol(today);
            if (hd != null) {
                float hx = x + width("오늘", 12.5f, false) + 7, room = r - right - 10 - hx;
                if (room > 30) text(fit(hd.optString(0), 12.5f, room, false), hx, y + 31, 12.5f, hd.optInt(1) == 0 ? RED : ink, false, Paint.Align.LEFT);
                say.append(", 오늘 ").append(hd.optString(0));
            }
            if (!strip) return;
            int used = 0, all = 0;
            if (far > 0) {
                LocalDate dt = LocalDate.ofEpochDay(far);
                JSONArray a = plans(far).optJSONArray(0);
                String when = dt.getMonthValue() + "/" + dt.getDayOfMonth() + " " + WD[dt.getDayOfWeek().getValue() - 1];
                float ly = (91 + top) / 2 + 2, fx = x + 11 + width(when, 12.5f, false) + 7;
                mark(x, ly, parse(a.optString(1), muted));
                text(when, x + 11, ly, 12.5f, muted, false, Paint.Align.LEFT);
                String more = plans(far).length() > 1 ? " +" + (plans(far).length() - 1) : "";
                text(fit(a.optString(0), 13, r - fx - width(more, 13, true), true) + more, fx, ly, 13, ink, true, Paint.Align.LEFT);
                say.append(", 다음 일정 ").append(dt.getDayOfMonth()).append("일 ").append(a.optString(0));
            }
            if (rows > 0) for (int n = today; n <= today + 60; n++) all += plans(n) == null ? 0 : plans(n).length();
            // 일정이 적으면 줄 사이를 넓혀 빈자리를 고르게 쓴다
            float gap = Math.max(25, Math.min(32, (top - 136) / Math.max(1, Math.min(rows, all))));
            if (rows > 0) for (int n = today; n <= today + 60 && used < rows; n++) {
                JSONArray a = plans(n);
                LocalDate dt = LocalDate.ofEpochDay(n);
                for (int i = 0; a != null && i < a.length() && used < rows; i++) {
                    float ly = 128 + gap * used++;
                    mark(x, ly, parse(a.optJSONArray(i).optString(1), muted));
                    if (i == 0) text(n == today ? "오늘" : dt.getMonthValue() + "/" + dt.getDayOfMonth() + " " + WD[dt.getDayOfWeek().getValue() - 1], x + 13, ly, 13, muted, false, Paint.Align.LEFT);
                    String t1 = fit(a.optJSONArray(i).optString(0), 15, r - x - 68, true);
                    text(t1, x + 68, ly, 15, ink, true, Paint.Align.LEFT);
                    say.append(used == 1 ? ", 다가오는 일정 " : ", ").append(dt.getDayOfMonth()).append("일 ").append(t1);
                }
            }
            // 앞으로 며칠: 앱 달력과 같이 휴무는 날짜에 빨간 동그라미
            int cols = W >= 300 ? 6 : 5;
            float cw = (W - 28) / cols;
            String rest = "";
            JSONArray sh0 = st.optJSONArray("shifts");
            for (int i = 0; sh0 != null && i < sh0.length() && rest.isEmpty(); i++) if (sh0.optJSONObject(i) != null && sh0.optJSONObject(i).optBoolean("off")) rest = sh0.optJSONObject(i).optString("id");
            for (int i = 0; i < cols; i++) {
                LocalDate dt = now.plusDays(i + 1);
                float cx = 14 + cw * i + cw / 2;
                int wd = dt.getDayOfWeek().getValue();
                JSONArray ho = hol(today + i + 1), de = plans(today + i + 1);
                JSONObject sh = shift(today + i + 1);
                boolean red = wd == 7 || (ho != null && ho.optInt(1) == 0), isOff = sh != null && sh.optBoolean("off");
                text(WD[wd - 1], cx, top + 10, 10.5f, red ? RED : muted, false, Paint.Align.CENTER);
                text("" + dt.getDayOfMonth(), cx, top + 30, 15, red ? RED : ink, true, Paint.Align.CENTER);
                if (isOff) {
                    p.setStyle(Paint.Style.STROKE); p.setStrokeWidth(2.3f * d); p.setColor(REST);
                    cv.drawCircle(cx * d, (top + 25) * d, 12 * d, p);
                    p.setStyle(Paint.Style.FILL);
                }
                // 그냥 휴무는 동그라미로 충분하다. 연차처럼 따로 만든 휴무만 글자를 남긴다
                boolean letter = sh != null && !(isOff && rest.equals(sh.optString("id"))), named = de != null || (ho != null && ho.optInt(1) <= 1);
                if (letter) {
                    float ly = top + (named ? 45.5f : 48), hw = Math.max(12, width(sh.optString("short"), 11, true) / 2 + 6);
                    p.setColor(tint(color(sh), .17f, bg));
                    cv.drawRoundRect((cx - hw) * d, (ly - 11.5f) * d, (cx + hw) * d, (ly + 3.5f) * d, 7.5f * d, 7.5f * d, p);
                    text(sh.optString("short"), cx, ly, 11, tint(color(sh), .62f, ink), true, Paint.Align.CENTER);
                }
                float ny = top + (letter ? 57.5f : 50);
                if (de != null) {
                    String more = de.length() > 1 ? "+" + (de.length() - 1) : "", et = fit(de.optJSONArray(0).optString(0), 9.5f, cw - 4 - width(more, 9.5f, true), true) + more;
                    text(et, cx, ny, 9.5f, ink, true, Paint.Align.CENTER);
                    say.append(", ").append(dt.getDayOfMonth()).append("일 일정 ").append(de.optJSONArray(0).optString(0)).append(more);
                }
                if (ho != null && ho.optInt(1) <= 1) {
                    if (de == null) text(fit(ho.optString(0), 9.5f, cw - 2, true), cx, ny, 9.5f, ho.optInt(1) == 0 ? RED : muted, true, Paint.Align.CENTER);
                    say.append(", ").append(dt.getDayOfMonth()).append("일 ").append(ho.optString(0));
                }
                int j = dayIndex(day, dt);
                if (j >= 0) {
                    weather(icon(num(day, "weather_code", j), true), cx, top + 69.5f, 7.5f);
                    text(num(day, "temperature_2m_min", j) + "/" + num(day, "temperature_2m_max", j) + "°", cx, top + 87.5f, 10, muted, false, Paint.Align.CENTER);
                }
            }
        }

        /** 일정 앞의 작은 색 점. y 는 글자 밑선 */
        private void mark(float x, float y, int color) { dot(x + 2.5f, y - 4.5f, 2.5f, color); }
        private void dot(float x, float y, float r, int color) { p.setColor(color); cv.drawCircle(x * d, y * d, r * d, p); }
        private void stroke(float x1, float y1, float x2, float y2, float w, int color) {
            p.setColor(color); p.setStrokeWidth(w * d); p.setStrokeCap(Paint.Cap.ROUND);
            cv.drawLine(x1 * d, y1 * d, x2 * d, y2 * d, p);
        }
        private void cloud(float x, float y, float r, int c) {
            dot(x - r * .42f, y + r * .18f, r * .38f, c); dot(x + r * .05f, y - r * .12f, r * .52f, c); dot(x + r * .52f, y + r * .2f, r * .36f, c);
            cv.drawRoundRect((x - r * .45f) * d, (y + r * .1f) * d, (x + r * .55f) * d, (y + r * .56f) * d, r * .2f * d, r * .2f * d, p);
        }
        /** 날씨 그림. x, y 는 가운데, r 은 반지름 */
        private void weather(String k, float x, float y, float r) {
            int sun = 0xffffb020, light = tint(0xff8fa3c4, .68f, bg), dark = tint(0xff7488ad, .85f, bg);
            switch (k) {
                case "sun":
                    dot(x, y, r * .48f, sun);
                    for (int i = 0; i < 8; i++) {
                        float cs = (float) Math.cos(i * Math.PI / 4), sn = (float) Math.sin(i * Math.PI / 4);
                        stroke(x + cs * r * .72f, y + sn * r * .72f, x + cs * r * .92f, y + sn * r * .92f, r * .17f, sun);
                    }
                    break;
                case "moon":
                    Path m = new Path(), cut = new Path();
                    m.addCircle((x - r * .05f) * d, y * d, r * .78f * d, Path.Direction.CW);
                    cut.addCircle((x + r * .33f) * d, (y - r * .24f) * d, r * .66f * d, Path.Direction.CW);
                    m.op(cut, Path.Op.DIFFERENCE);
                    p.setColor(0xfff0c04a);
                    cv.drawPath(m, p);
                    break;
                case "part": dot(x + r * .38f, y - r * .34f, r * .42f, sun); cloud(x - r * .08f, y + r * .14f, r * .9f, light); break;
                case "cloud": cloud(x, y, r, light); break;
                case "fog":
                    for (int i = -1; i < 2; i++) stroke(x - r * (i == 0 ? .7f : .5f), y + i * r * .42f, x + r * (i == 0 ? .5f : .7f), y + i * r * .42f, r * .2f, light);
                    break;
                default:
                    cloud(x, y - r * .24f, r * .92f, dark);
                    if (k.equals("bolt")) {
                        stroke(x + r * .12f, y + r * .3f, x - r * .1f, y + r * .6f, r * .17f, sun);
                        stroke(x - r * .1f, y + r * .6f, x + r * .14f, y + r * .6f, r * .17f, sun);
                        stroke(x + r * .14f, y + r * .6f, x - r * .06f, y + r * .92f, r * .17f, sun);
                    } else for (int i = -1; i < 2; i++) {
                        if (k.equals("snow")) dot(x + i * r * .4f, y + r * (i == 0 ? .78f : .58f), r * .13f, 0xff8cc4f5);
                        else stroke(x + i * r * .4f + r * .06f, y + r * .5f, x + i * r * .4f - r * .08f, y + r * .84f, r * .16f, 0xff4a8cf0);
                    }
            }
        }

        private void palette(Context c) {
            String look = st.optString("look", "auto");
            boolean dark = "dark".equals(look) || (!"light".equals(look)
                && (c.getResources().getConfiguration().uiMode & Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES);
            if (dark) { RED = 0xffff9c96; REST = 0xffb9716f; }
            JSONObject pal = st.optJSONObject("pal");
            JSONArray a = pal == null ? null : pal.optJSONArray(dark ? "d" : "l");
            if (a == null || a.length() < 7) return;
            bg = parse(a.optString(1), bg); ink = parse(a.optString(2), ink); muted = parse(a.optString(3), muted);
            accent = parse(a.optString(6), accent);
        }

        /** [이름, 종류]. 종류 0 은 공휴일, 1 은 명절처럼 많이 챙기는 날. 웹앱이 넘겨준다 */
        private JSONArray hol(int n) { JSONObject h = st.optJSONObject("hol"); return h == null ? null : h.optJSONArray("" + n); }
        /** 그날의 같이 보는 일정과 내 메모 [[글, 색], ...]. 없으면 null */
        private JSONArray plans(int n) {
            JSONArray out = new JSONArray(), a = evs.optJSONArray("" + n);
            for (int i = 0; a != null && i < a.length(); i++) if (a.optJSONArray(i) != null) out.put(a.optJSONArray(i));
            JSONObject m = st.optJSONObject("notes");
            String note = m == null ? "" : m.optString("" + n).trim().replaceAll("\\s+", " ");
            if (!note.isEmpty()) out.put(new JSONArray().put(note).put("#ffcf5c"));
            return out.length() == 0 ? null : out;
        }
        private JSONObject shift(int n) { return Shifts.at(st, n); }
        private int color(JSONObject s) { return parse(s.optString("color"), accent); }
        private static int parse(String s, int def) { try { return Color.parseColor(s); } catch (Exception e) { return def; } }
        private static int tint(int c, float f, int base) {
            return Color.rgb(Math.round(Color.red(c) * f + Color.red(base) * (1 - f)), Math.round(Color.green(c) * f + Color.green(base) * (1 - f)), Math.round(Color.blue(c) * f + Color.blue(base) * (1 - f)));
        }
        private static int dayIndex(JSONObject day, LocalDate dt) {
            JSONArray t = day == null ? null : day.optJSONArray("time");
            for (int i = 0; t != null && i < t.length(); i++) if (dt.toString().equals(t.optString(i))) return i;
            return -1;
        }
        private static int num(JSONObject day, String key, int i) {
            JSONArray a = day.optJSONArray(key);
            return a == null ? 0 : (int) Math.round(a.optDouble(i, 0));
        }
        private void font(float size, boolean bold) {
            p.setTypeface(bold ? heavy : medium);
            p.setLetterSpacing(-.02f);
            p.setTextSize(size * d);
        }
        private float width(String s, float size, boolean bold) { font(size, bold); return p.measureText(s) / d; }
        private String fit(String s, float size, float max, boolean bold) {
            if (width(s, size, bold) <= max) return s;
            while (s.length() > 1 && width(s + "…", size, bold) > max) s = s.substring(0, s.length() - 1);
            return s + "…";
        }
        private void text(String s, float x, float y, float size, int color, boolean bold, Paint.Align al) {
            font(size, bold); p.setColor(color); p.setTextAlign(al); cv.drawText(s, x * d, y * d, p);
        }
    }
}
