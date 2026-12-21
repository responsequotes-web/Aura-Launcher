package com.aura.launcher;

import android.app.Activity;
import android.app.Notification;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.drawable.Drawable;
import android.net.Uri;
import android.os.Bundle;
import android.provider.Settings;
import android.service.notification.StatusBarNotification;
import android.util.Base64;
import android.view.WindowManager;
import android.webkit.JavascriptInterface;
import android.webkit.WebChromeClient;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.lang.ref.WeakReference;
import java.util.Arrays;
import java.util.Comparator;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

public class MainActivity extends Activity {

    private static WeakReference<MainActivity> live;
    private WebView web;
    private BroadcastReceiver pkgReceiver;

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        live = new WeakReference<>(this);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_FULLSCREEN);

        web = new WebView(this);
        setContentView(web);
        web.setBackgroundColor(0xFF000000);

        WebSettings s = web.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setMediaPlaybackRequiresUserGesture(false);
        s.setMixedContentMode(WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE);
        web.setWebViewClient(new WebViewClient());
        web.setWebChromeClient(new WebChromeClient());

        // the launcher page talks to Android through window.AuraNative
        web.addJavascriptInterface(new Bridge(), "AuraNative");
        web.loadUrl("file:///android_asset/index.html");

        // refresh the app list when something is installed / removed / updated
        pkgReceiver = new BroadcastReceiver() {
            @Override public void onReceive(Context c, Intent i) { js("window.auraRefresh&&auraRefresh()"); }
        };
        IntentFilter f = new IntentFilter();
        f.addAction(Intent.ACTION_PACKAGE_ADDED);
        f.addAction(Intent.ACTION_PACKAGE_REMOVED);
        f.addAction(Intent.ACTION_PACKAGE_REPLACED);
        f.addDataScheme("package");
        registerReceiver(pkgReceiver, f);
    }

    /** called by NotifService when a notification is posted / removed */
    static void notifyChanged() {
        MainActivity a = live == null ? null : live.get();
        if (a != null) a.js("window.auraNotifs&&auraNotifs()");
    }

    private void js(final String code) {
        runOnUiThread(new Runnable() { public void run() { if (web != null) web.evaluateJavascript(code, null); } });
    }

    @Override protected void onResume() {
        super.onResume();
        web.onResume();
        js("window.auraResume&&auraResume()");   // closes the app-opening card when you come back
    }

    @Override protected void onPause() { web.onPause(); super.onPause(); }

    @Override protected void onNewIntent(Intent intent) {      // Home button pressed
        super.onNewIntent(intent);
        js("window.auraHome&&auraHome()");
    }

    @Override public void onBackPressed() { js("window.auraBack&&auraBack()"); }

    @Override protected void onDestroy() {
        try { unregisterReceiver(pkgReceiver); } catch (Exception ignored) {}
        web.destroy();
        super.onDestroy();
    }

    private class Bridge {

        /** JSON: [{"n":"Chrome","p":"com.android.chrome","i":"data:image/png;base64,..."}, ...] */
        @JavascriptInterface
        public String getApps() {
            JSONArray out = new JSONArray();
            try {
                PackageManager pm = getPackageManager();
                Intent q = new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER);
                List<ResolveInfo> list = pm.queryIntentActivities(q, 0);
                Set<String> seen = new HashSet<>();
                for (ResolveInfo r : list) {
                    String pkg = r.activityInfo.packageName;
                    if (pkg.equals(getPackageName()) || !seen.add(pkg)) continue;
                    JSONObject o = new JSONObject();
                    o.put("n", String.valueOf(r.loadLabel(pm)));
                    o.put("p", pkg);
                    o.put("i", "data:image/png;base64," + iconPng(r.loadIcon(pm), 120));
                    out.put(o);
                }
            } catch (Exception ignored) {}
            return out.toString();
        }

        @JavascriptInterface
        public boolean launch(String pkg) {
            try {
                Intent i = getPackageManager().getLaunchIntentForPackage(pkg);
                if (i == null) return false;
                i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED);
                startActivity(i);
                overridePendingTransition(0, 0);   // the launcher's own zoom animation covers the switch
                return true;
            } catch (Exception e) { return false; }
        }

        @JavascriptInterface
        public boolean notifAccess() {
            String s = Settings.Secure.getString(getContentResolver(), "enabled_notification_listeners");
            return s != null && s.contains(getPackageName());
        }

        @JavascriptInterface
        public void openNotifSettings() {
            try {
                Intent i = new Intent("android.settings.ACTION_NOTIFICATION_LISTENER_SETTINGS");
                i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                startActivity(i);
            } catch (Exception ignored) {}
        }

        /** JSON: [{"k":key,"p":pkg,"a":appName,"t":title,"m":text,"w":postTimeMs}, ...] newest first */
        @JavascriptInterface
        public String getNotifs() {
            JSONArray out = new JSONArray();
            NotifService svc = NotifService.inst;
            if (svc == null) return out.toString();
            try {
                StatusBarNotification[] arr = svc.getActiveNotifications();
                if (arr == null) return out.toString();
                Arrays.sort(arr, new Comparator<StatusBarNotification>() {
                    public int compare(StatusBarNotification x, StatusBarNotification y) {
                        return Long.compare(y.getPostTime(), x.getPostTime());
                    }
                });
                PackageManager pm = getPackageManager();
                for (StatusBarNotification sbn : arr) {
                    Notification n = sbn.getNotification();
                    if (sbn.isOngoing() || (n.flags & Notification.FLAG_GROUP_SUMMARY) != 0) continue;
                    if (sbn.getPackageName().equals(getPackageName())) continue;
                    CharSequence t = n.extras.getCharSequence(Notification.EXTRA_TITLE);
                    CharSequence m = n.extras.getCharSequence(Notification.EXTRA_TEXT);
                    if (m == null) m = n.extras.getCharSequence(Notification.EXTRA_BIG_TEXT);
                    if (t == null && m == null) continue;
                    String label = sbn.getPackageName();
                    try { label = String.valueOf(pm.getApplicationLabel(pm.getApplicationInfo(sbn.getPackageName(), 0))); } catch (Exception ignored) {}
                    JSONObject o = new JSONObject();
                    o.put("k", sbn.getKey());
                    o.put("p", sbn.getPackageName());
                    o.put("a", label);
                    o.put("t", t == null ? "" : t.toString());
                    o.put("m", m == null ? "" : m.toString());
                    o.put("w", sbn.getPostTime());
                    out.put(o);
                }
            } catch (Exception ignored) {}
            return out.toString();
        }

        /** opens the notification's own action (e.g. the chat), falling back to just launching the app */
        @JavascriptInterface
        public void openNotif(String key) {
            NotifService svc = NotifService.inst;
            if (svc == null) return;
            try {
                for (StatusBarNotification sbn : svc.getActiveNotifications()) {
                    if (!sbn.getKey().equals(key)) continue;
                    PendingIntent pi = sbn.getNotification().contentIntent;
                    try { if (pi != null) { pi.send(); return; } } catch (Exception ignored) {}
                    launch(sbn.getPackageName());
                    return;
                }
            } catch (Exception ignored) {}
        }

        @JavascriptInterface
        public void openSettings() {
            startActivity(new Intent(Settings.ACTION_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        }
        @JavascriptInterface
        public void appInfo(String pkg) {
            startActivity(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:" + pkg)).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
        }
        @JavascriptInterface
        public void uninstall(String pkg) {
            try {
                Intent i = new Intent(Intent.ACTION_DELETE, Uri.parse("package:" + pkg));
                i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                startActivity(i);
            } catch (Exception ignored) {}
        }
    }

    private static String iconPng(Drawable d, int size) {
        Bitmap bmp = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(bmp);
        d.setBounds(0, 0, size, size);
        d.draw(c);
        ByteArrayOutputStream bo = new ByteArrayOutputStream();
        bmp.compress(Bitmap.CompressFormat.PNG, 100, bo);
        return Base64.encodeToString(bo.toByteArray(), Base64.NO_WRAP);
    }
}
