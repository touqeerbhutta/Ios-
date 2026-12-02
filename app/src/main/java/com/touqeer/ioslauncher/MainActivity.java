package com.touqeer.ioslauncher;

import android.app.Activity;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.ApplicationInfo;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.drawable.AdaptiveIconDrawable;
import android.graphics.drawable.Drawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.provider.AlarmClock;
import android.provider.MediaStore;
import android.view.View;
import android.webkit.JavascriptInterface;
import android.webkit.ValueCallback;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceRequest;
import android.webkit.WebResourceResponse;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.util.ArrayList;
import java.util.Collections;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

public class MainActivity extends Activity {

    private WebView web;
    private ValueCallback<Uri[]> fileCb;
    private boolean launched = false;
    private final Map<String, byte[]> icons = new HashMap<>();

    private final BroadcastReceiver pkgRcv = new BroadcastReceiver() {
        @Override
        public void onReceive(Context c, Intent i) {
            Uri d = i.getData();
            if (d != null) {
                synchronized (icons) { icons.remove(d.getSchemeSpecificPart()); }
            }
            if (web != null) {
                web.post(() -> web.evaluateJavascript("window.onAppsChanged&&window.onAppsChanged()", null));
            }
        }
    };

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        web = new WebView(this);
        web.setBackgroundColor(Color.BLACK);
        web.setOverScrollMode(View.OVER_SCROLL_NEVER);
        web.setHapticFeedbackEnabled(false);
        web.setOnLongClickListener(v -> true);

        WebSettings s = web.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setAllowFileAccess(true);
        s.setTextZoom(100);
        s.setSupportZoom(false);

        web.addJavascriptInterface(new Bridge(), "Launcher");

        web.setWebViewClient(new WebViewClient() {
            @Override
            public WebResourceResponse shouldInterceptRequest(WebView v, WebResourceRequest r) {
                Uri u = r.getUrl();
                if (u != null && "icon.local".equals(u.getHost())) {
                    String p = u.getLastPathSegment();
                    if (p != null && p.endsWith(".png")) p = p.substring(0, p.length() - 4);
                    byte[] data = p == null ? null : icon(p);
                    if (data != null) {
                        WebResourceResponse res = new WebResourceResponse("image/png", null, new ByteArrayInputStream(data));
                        Map<String, String> h = new HashMap<>();
                        h.put("Cache-Control", "max-age=86400");
                        res.setResponseHeaders(h);
                        return res;
                    }
                }
                return super.shouldInterceptRequest(v, r);
            }
        });

        web.setWebChromeClient(new WebChromeClient() {
            @Override
            public boolean onShowFileChooser(WebView w, ValueCallback<Uri[]> cb, FileChooserParams p) {
                if (fileCb != null) fileCb.onReceiveValue(null);
                fileCb = cb;
                try {
                    startActivityForResult(p.createIntent(), 1);
                } catch (Exception e) {
                    fileCb = null;
                    return false;
                }
                return true;
            }
        });

        web.loadUrl("file:///android_asset/index.html");
        setContentView(web);
        immersive();

        IntentFilter f = new IntentFilter();
        f.addAction(Intent.ACTION_PACKAGE_ADDED);
        f.addAction(Intent.ACTION_PACKAGE_REMOVED);
        f.addDataScheme("package");
        registerReceiver(pkgRcv, f);
    }

    // ---------- bridge to the HTML ----------
    private class Bridge {

        @JavascriptInterface
        public String getApps() {
            PackageManager pm = getPackageManager();
            Intent q = new Intent(Intent.ACTION_MAIN, null);
            q.addCategory(Intent.CATEGORY_LAUNCHER);
            List<String[]> rows = new ArrayList<>();
            Set<String> seen = new HashSet<>();
            for (ResolveInfo r : pm.queryIntentActivities(q, 0)) {
                String p = r.activityInfo.packageName;
                if (p.equals(getPackageName()) || !seen.add(p)) continue;
                rows.add(new String[]{r.loadLabel(pm).toString(), p, category(r.activityInfo.applicationInfo)});
            }
            Collections.sort(rows, (a, b) -> a[0].compareToIgnoreCase(b[0]));
            try {
                JSONObject out = new JSONObject();
                JSONArray apps = new JSONArray();
                for (String[] r : rows) {
                    JSONObject o = new JSONObject();
                    o.put("n", r[0]);
                    o.put("p", r[1]);
                    o.put("c", r[2]);
                    apps.put(o);
                }
                out.put("apps", apps);

                JSONArray dock = new JSONArray();
                String[] ds = {
                        pick(new Intent(Intent.ACTION_DIAL), PackageManager.MATCH_DEFAULT_ONLY),
                        pick(new Intent(Intent.ACTION_SENDTO, Uri.parse("smsto:")), PackageManager.MATCH_DEFAULT_ONLY),
                        pick(new Intent(Intent.ACTION_VIEW, Uri.parse("https://example.com")), PackageManager.MATCH_DEFAULT_ONLY),
                        pick(new Intent(MediaStore.ACTION_IMAGE_CAPTURE), PackageManager.MATCH_DEFAULT_ONLY)};
                for (String d : ds) if (d != null) dock.put(d);
                out.put("dock", dock);

                JSONObject sc = new JSONObject();
                sc.put("cam", pick(new Intent(MediaStore.ACTION_IMAGE_CAPTURE), PackageManager.MATCH_DEFAULT_ONLY));
                sc.put("clock", pick(new Intent(AlarmClock.ACTION_SHOW_ALARMS), PackageManager.MATCH_DEFAULT_ONLY));
                sc.put("calc", pick(new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_APP_CALCULATOR), 0));
                sc.put("music", pick(new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_APP_MUSIC), 0));
                out.put("sc", sc);
                return out.toString();
            } catch (Exception e) {
                return "{\"apps\":[]}";
            }
        }

        @JavascriptInterface
        public void launch(final String pkg) {
            runOnUiThread(() -> {
                Intent i = getPackageManager().getLaunchIntentForPackage(pkg);
                if (i == null) return;
                i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED);
                try {
                    startActivity(i);
                    launched = true;
                    overridePendingTransition(android.R.anim.fade_in, android.R.anim.fade_out);
                } catch (Exception ignored) {
                }
            });
        }
    }

    private String pick(Intent i, int flags) {
        try {
            for (ResolveInfo r : getPackageManager().queryIntentActivities(i, flags)) {
                String p = r.activityInfo.packageName;
                if (!"android".equals(p) && !p.equals(getPackageName())) return p;
            }
        } catch (Exception ignored) {
        }
        return null;
    }

    private static String category(ApplicationInfo ai) {
        if (Build.VERSION.SDK_INT >= 26) {
            switch (ai.category) {
                case ApplicationInfo.CATEGORY_GAME:
                    return "Games";
                case ApplicationInfo.CATEGORY_AUDIO:
                case ApplicationInfo.CATEGORY_VIDEO:
                    return "Entertainment";
                case ApplicationInfo.CATEGORY_IMAGE:
                    return "Creativity";
                case ApplicationInfo.CATEGORY_SOCIAL:
                    return "Social";
                case ApplicationInfo.CATEGORY_NEWS:
                    return "News";
                case ApplicationInfo.CATEGORY_PRODUCTIVITY:
                    return "Productivity";
                default:
                    break;
            }
        }
        return (ai.flags & ApplicationInfo.FLAG_SYSTEM) != 0 ? "Utilities" : "Other";
    }

    // renders the app icon as a square PNG (no system mask, the HTML rounds it)
    private byte[] icon(String pkg) {
        synchronized (icons) {
            byte[] c = icons.get(pkg);
            if (c != null) return c;
        }
        try {
            PackageManager pm = getPackageManager();
            Intent li = pm.getLaunchIntentForPackage(pkg);
            Drawable d = li != null ? pm.getActivityIcon(li) : pm.getApplicationIcon(pkg);
            final int S = 144;
            Bitmap bm = Bitmap.createBitmap(S, S, Bitmap.Config.ARGB_8888);
            Canvas cv = new Canvas(bm);
            if (Build.VERSION.SDK_INT >= 26 && d instanceof AdaptiveIconDrawable) {
                AdaptiveIconDrawable a = (AdaptiveIconDrawable) d;
                Drawable[] layers = {a.getBackground(), a.getForeground()};
                for (Drawable l : layers) {
                    if (l == null) continue;
                    l.setBounds(-S / 4, -S / 4, S + S / 4, S + S / 4);
                    l.draw(cv);
                }
            } else {
                d.setBounds(0, 0, S, S);
                d.draw(cv);
            }
            ByteArrayOutputStream bo = new ByteArrayOutputStream();
            bm.compress(Bitmap.CompressFormat.PNG, 100, bo);
            bm.recycle();
            byte[] out = bo.toByteArray();
            synchronized (icons) { icons.put(pkg, out); }
            return out;
        } catch (Exception e) {
            return null;
        }
    }

    @Override
    protected void onActivityResult(int req, int res, Intent data) {
        super.onActivityResult(req, res, data);
        if (req == 1 && fileCb != null) {
            fileCb.onReceiveValue(WebChromeClient.FileChooserParams.parseResult(res, data));
            fileCb = null;
        }
    }

    @Override
    protected void onNewIntent(Intent i) {
        super.onNewIntent(i);
        web.evaluateJavascript("window.onHome&&window.onHome()", null);
    }

    @Override
    public void onBackPressed() {
        web.evaluateJavascript("window.onBack&&window.onBack()", null);
    }

    @Override
    public void onWindowFocusChanged(boolean hasFocus) {
        super.onWindowFocusChanged(hasFocus);
        if (hasFocus) immersive();
    }

    @Override
    protected void onPause() {
        super.onPause();
        web.onPause();
    }

    @Override
    protected void onResume() {
        super.onResume();
        web.onResume();
        if (launched) {
            launched = false;
            web.evaluateJavascript("window.onHome&&window.onHome()", null);
        }
    }

    @Override
    protected void onDestroy() {
        try { unregisterReceiver(pkgRcv); } catch (Exception ignored) { }
        super.onDestroy();
    }

    @SuppressWarnings("deprecation")
    private void immersive() {
        getWindow().getDecorView().setSystemUiVisibility(
                View.SYSTEM_UI_FLAG_LAYOUT_STABLE
                        | View.SYSTEM_UI_FLAG_LAYOUT_FULLSCREEN
                        | View.SYSTEM_UI_FLAG_LAYOUT_HIDE_NAVIGATION
                        | View.SYSTEM_UI_FLAG_HIDE_NAVIGATION
                        | View.SYSTEM_UI_FLAG_FULLSCREEN
                        | View.SYSTEM_UI_FLAG_IMMERSIVE_STICKY);
    }
}
