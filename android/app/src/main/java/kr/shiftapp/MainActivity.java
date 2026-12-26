package kr.shiftapp;

import android.app.Activity;
import android.appwidget.AppWidgetManager;
import android.content.ComponentName;
import android.content.Intent;
import android.graphics.Color;
import android.net.Uri;
import android.os.Bundle;
import android.view.View;
import android.webkit.JavascriptInterface;
import android.webkit.ValueCallback;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceError;
import android.webkit.WebResourceRequest;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.Toast;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;

/** 웹앱을 그대로 띄우고, 위젯에 필요한 내용만 폰에 따로 저장한다. */
public class MainActivity extends Activity {
    static final String BASE = "https://polestar1318-sys.github.io/shift-app/";
    private static final int PICK = 1, SAVE = 2;
    private WebView web;
    private ValueCallback<Uri[]> picker;
    private volatile String pendingImport;
    private String backupText;
    private boolean failed;

    @Override protected void onCreate(Bundle b) {
        super.onCreate(b);
        web = new WebView(this);
        setContentView(web);
        WebSettings s = web.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setAllowFileAccess(false);
        s.setAllowContentAccess(false);
        web.addJavascriptInterface(new Bridge(), "ShiftNative");
        web.setWebViewClient(new WebViewClient() {
            /* 우리 앱 주소만 이 창에서 연다 (연결 통로가 다른 사이트에 열리지 않게) */
            @Override public boolean shouldOverrideUrlLoading(WebView v, WebResourceRequest r) {
                return !r.getUrl().toString().startsWith(BASE);
            }
            /* 처음 열 때 인터넷이 없으면 안내를 띄우고 연결될 때까지 다시 시도한다 (한 번 열린 뒤에는 인터넷 없이도 열림) */
            @Override public void onReceivedError(WebView v, WebResourceRequest r, WebResourceError e) {
                if (!r.isForMainFrame()) return;
                failed = true;
                v.loadDataWithBaseURL(null, "<meta name=viewport content='width=device-width'><body style='font:18px sans-serif;text-align:center;padding:40vh 20px 0;color:#667089'>인터넷에 연결되면 근무표가 열려요", "text/html", "utf-8", null);
                v.postDelayed(() -> { if (!isDestroyed()) v.loadUrl(BASE); }, 4000);
            }
            @Override public void onPageFinished(WebView v, String url) {
                if (failed && url.startsWith(BASE) && "교대 근무표".equals(v.getTitle())) { failed = false; v.clearHistory(); }
            }
        });
        web.setWebChromeClient(new WebChromeClient() {
            @Override public boolean onShowFileChooser(WebView v, ValueCallback<Uri[]> cb, FileChooserParams p) {
                if (picker != null) picker.onReceiveValue(null);
                picker = cb;
                Intent i = new Intent(Intent.ACTION_OPEN_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE).setType("*/*");
                try { startActivityForResult(i, PICK); } catch (Exception e) { picker = null; return false; }
                return true;
            }
        });
        readImport(getIntent());
        web.loadUrl(BASE);
    }

    private void readImport(Intent i) {
        Uri u = i == null ? null : i.getData();
        if (u != null && "shiftapp".equals(u.getScheme())) pendingImport = u.getQueryParameter("d");
        if (i != null) i.setData(null);
    }

    @Override protected void onNewIntent(Intent i) {
        super.onNewIntent(i);
        readImport(i);
        if (pendingImport != null) web.evaluateJavascript("window.shiftImport&&shiftImport()", null);
    }

    @Override protected void onActivityResult(int req, int res, Intent d) {
        Uri u = res == RESULT_OK && d != null ? d.getData() : null;
        if (req == PICK && picker != null) {
            picker.onReceiveValue(u == null ? null : new Uri[]{u});
            picker = null;
        } else if (req == SAVE && u != null && backupText != null) {
            try (OutputStream o = getContentResolver().openOutputStream(u, "wt")) {
                o.write(backupText.getBytes(StandardCharsets.UTF_8));
                Toast.makeText(this, "저장했어요", Toast.LENGTH_SHORT).show();
            } catch (Exception e) {
                Toast.makeText(this, "저장하지 못했어요", Toast.LENGTH_LONG).show();
            }
        }
    }

    @Override public void onBackPressed() {
        if (web.canGoBack()) web.goBack(); else super.onBackPressed();
    }
    @Override protected void onPause() { super.onPause(); web.onPause(); }
    @Override protected void onResume() { super.onResume(); web.onResume(); ShiftWidget.refresh(this); }
    @Override protected void onDestroy() { web.destroy(); super.onDestroy(); }

    class Bridge {
        @JavascriptInterface public void save(String json) {
            ShiftWidget.prefs(MainActivity.this).edit().putString("state", json).apply();
            ShiftWidget.draw(MainActivity.this);
        }
        @JavascriptInterface public String city() { return ShiftWidget.prefs(MainActivity.this).getString("city", ""); }
        @JavascriptInterface public void setCity(String name, double lat, double lon) {
            ShiftWidget.prefs(MainActivity.this).edit().putString("city", name).putString("lat", "" + lat).putString("lon", "" + lon)
                .remove("weather").remove("wtime").apply();
            ShiftWidget.refresh(MainActivity.this);
        }
        @JavascriptInterface public boolean addWidget() {
            AppWidgetManager m = getSystemService(AppWidgetManager.class);
            return m.isRequestPinAppWidgetSupported() && m.requestPinAppWidget(new ComponentName(MainActivity.this, ShiftWidget.class), null, null);
        }
        @JavascriptInterface public void backup(String name, String json) {
            runOnUiThread(() -> {
                backupText = json;
                try {
                    startActivityForResult(new Intent(Intent.ACTION_CREATE_DOCUMENT).addCategory(Intent.CATEGORY_OPENABLE)
                        .setType("application/json").putExtra(Intent.EXTRA_TITLE, name), SAVE);
                } catch (Exception e) { Toast.makeText(MainActivity.this, "저장할 곳을 열 수 없어요", Toast.LENGTH_LONG).show(); }
            });
        }
        @JavascriptInterface public String takeImport() { String s = pendingImport; return s == null ? "" : s; }
        @JavascriptInterface public void doneImport() { pendingImport = null; }
        @JavascriptInterface public void look(String bg, boolean dark) {
            runOnUiThread(() -> {
                int c;
                try { c = Color.parseColor(bg); } catch (Exception e) { return; }
                getWindow().setStatusBarColor(c);
                getWindow().setNavigationBarColor(c);
                web.setBackgroundColor(c);
                getWindow().getDecorView().setSystemUiVisibility(dark ? 0 : View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR | View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR);
            });
        }
    }
}
