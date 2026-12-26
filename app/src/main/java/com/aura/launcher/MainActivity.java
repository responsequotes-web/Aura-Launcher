package com.aura.launcher;

import android.app.Activity;
import android.app.Notification;
import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.ActivityInfo;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.content.res.Resources;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.PorterDuff;
import android.graphics.PorterDuffColorFilter;
import android.graphics.drawable.AdaptiveIconDrawable;
import android.graphics.drawable.Drawable;
import android.media.MediaMetadata;
import android.media.session.MediaController;
import android.media.session.MediaSessionManager;
import android.media.session.PlaybackState;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.SystemClock;
import android.provider.Settings;
import android.service.notification.StatusBarNotification;
import android.util.Base64;
import android.util.DisplayMetrics;
import android.view.WindowManager;
import android.webkit.JavascriptInterface;
import android.webkit.WebChromeClient;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;

import com.google.android.gms.tasks.OnFailureListener;
import com.google.android.gms.tasks.OnSuccessListener;
import com.google.mlkit.vision.common.InputImage;
import com.google.mlkit.vision.segmentation.subject.SubjectSegmentation;
import com.google.mlkit.vision.segmentation.subject.SubjectSegmentationResult;
import com.google.mlkit.vision.segmentation.subject.SubjectSegmenter;
import com.google.mlkit.vision.segmentation.subject.SubjectSegmenterOptions;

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
    private RippleView ripple;
    private BroadcastReceiver pkgReceiver;

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        live = new WeakReference<>(this);
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_FULLSCREEN);
        if (Build.VERSION.SDK_INT >= 28) {   // draw behind the camera cut-out, so the island sits around it
            WindowManager.LayoutParams lp = getWindow().getAttributes();
            lp.layoutInDisplayCutoutMode = WindowManager.LayoutParams.LAYOUT_IN_DISPLAY_CUTOUT_MODE_SHORT_EDGES;
            getWindow().setAttributes(lp);
        }
        // ask for the screen's fastest refresh rate (90/120 Hz tablets otherwise may run the launcher at 60)
        if (Build.VERSION.SDK_INT >= 23) {
            android.view.Display display = getWindowManager().getDefaultDisplay();
            android.view.Display.Mode now = display.getMode(), best = now;
            for (android.view.Display.Mode m : display.getSupportedModes())
                if (m.getPhysicalWidth() == now.getPhysicalWidth() && m.getPhysicalHeight() == now.getPhysicalHeight()
                        && m.getRefreshRate() > best.getRefreshRate()) best = m;
            WindowManager.LayoutParams lp = getWindow().getAttributes();
            lp.preferredDisplayModeId = best.getModeId();
            getWindow().setAttributes(lp);
        }

        web = new WebView(this);
        android.widget.FrameLayout root = new android.widget.FrameLayout(this);
        root.addView(web);
        ripple = new RippleView(this, web);   // drawn over the page; it never takes touches
        root.addView(ripple);
        setContentView(root);
        web.setBackgroundColor(0xFF000000);

        WebSettings s = web.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setMediaPlaybackRequiresUserGesture(false);
        s.setMixedContentMode(WebSettings.MIXED_CONTENT_COMPATIBILITY_MODE);
        web.setWebViewClient(new WebViewClient());
        web.setWebChromeClient(new WebChromeClient() {
            // without this, <input type=file> does nothing inside a WebView
            @Override public boolean onShowFileChooser(WebView v, android.webkit.ValueCallback<android.net.Uri[]> cb, FileChooserParams p) {
                if (picker != null) picker.onReceiveValue(null);
                picker = cb;
                try {
                    startActivityForResult(new Intent(Intent.ACTION_GET_CONTENT).addCategory(Intent.CATEGORY_OPENABLE).setType("image/*"), PICK);
                } catch (Exception e) { picker = null; return false; }
                return true;
            }
        });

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

    private static final int PICK = 41;
    private android.webkit.ValueCallback<android.net.Uri[]> picker;

    @Override protected void onActivityResult(int req, int res, Intent data) {
        super.onActivityResult(req, res, data);
        if (req != PICK || picker == null) return;
        picker.onReceiveValue(WebChromeClient.FileChooserParams.parseResult(res, data));
        picker = null;
    }

    // ---- tilt for the spatial wallpaper ----
    private boolean tiltWanted, tiltRunning;
    private float tx, ty, baseX, baseY;
    private boolean tiltFresh;
    private final android.hardware.SensorEventListener tiltListener = new android.hardware.SensorEventListener() {
        private final float[] m = new float[9];
        @Override public void onSensorChanged(android.hardware.SensorEvent e) {
            android.hardware.SensorManager.getRotationMatrixFromVector(m, e.values);
            float gx = m[6], gy = m[7], x, y;   // "up" in device coordinates
            int r = getWindowManager().getDefaultDisplay().getRotation();
            if (r == android.view.Surface.ROTATION_90) { x = -gy; y = gx; }
            else if (r == android.view.Surface.ROTATION_180) { x = -gx; y = -gy; }
            else if (r == android.view.Surface.ROTATION_270) { x = gy; y = -gx; }
            else { x = gx; y = gy; }
            if (tiltFresh) { baseX = x; baseY = y; tx = ty = 0; tiltFresh = false; }
            baseX += (x - baseX) * 0.005f;      // slowly re-centre on how the phone is being held
            baseY += (y - baseY) * 0.005f;
            float nx = Math.max(-1f, Math.min(1f, -(x - baseX) / 0.3f));
            float ny = Math.max(-1f, Math.min(1f, (y - baseY) / 0.3f));
            float ox = tx, oy = ty;
            tx += 0.12f * (nx - tx);
            ty += 0.12f * (ny - ty);
            if (Math.abs(tx - ox) + Math.abs(ty - oy) > 0.0008f && web != null)
                web.evaluateJavascript("window.auraTilt&&auraTilt(" + tx + "," + ty + ")", null);
        }
        @Override public void onAccuracyChanged(android.hardware.Sensor s, int a) {}
    };
    private void tiltUpdate(boolean want) {
        if (want == tiltRunning) return;
        android.hardware.SensorManager sm = (android.hardware.SensorManager) getSystemService(SENSOR_SERVICE);
        if (want) {
            android.hardware.Sensor s = sm.getDefaultSensor(android.hardware.Sensor.TYPE_GAME_ROTATION_VECTOR);
            if (s == null) return;
            tiltFresh = true;
            sm.registerListener(tiltListener, s, android.hardware.SensorManager.SENSOR_DELAY_GAME);
        } else sm.unregisterListener(tiltListener);
        tiltRunning = want;
    }

    @Override protected void onResume() {
        super.onResume();
        web.onResume();
        tiltUpdate(tiltWanted);
        js("window.auraResume&&auraResume()");   // closes the app-opening card when you come back
    }

    @Override protected void onPause() { tiltUpdate(false); ripple.stop(); js("window.auraPause&&auraPause()"); web.onPause(); super.onPause(); }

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

    /** the media session that is playing (else the first one with a track). Needs notification access. */
    private MediaController player() {
        try {
            MediaSessionManager sm = (MediaSessionManager) getSystemService(Context.MEDIA_SESSION_SERVICE);
            MediaController first = null;
            for (MediaController c : sm.getActiveSessions(new ComponentName(this, NotifService.class))) {
                if (c.getMetadata() == null) continue;
                PlaybackState s = c.getPlaybackState();
                if (s != null && s.getState() == PlaybackState.STATE_PLAYING) return c;
                if (first == null) first = c;
            }
            return first;
        } catch (Exception e) { return null; }   // access not granted
    }

    private static String text(MediaMetadata m, String a, String b) {
        CharSequence v = m.getText(a);
        if (v == null || v.length() == 0) v = m.getText(b);
        return v == null ? "" : v.toString();
    }

    private class Bridge {
        /** what is playing now, as JSON. The cover is only sent when it differs from the track the page already has. */
        /** facts for the About phone page */
        @JavascriptInterface
        public String deviceInfo() {
            JSONObject o = new JSONObject();
            try {
                o.put("model", android.os.Build.MANUFACTURER + " " + android.os.Build.MODEL);
                String cpu = android.os.Build.HARDWARE;
                if (android.os.Build.VERSION.SDK_INT >= 31) cpu = android.os.Build.SOC_MANUFACTURER + " " + android.os.Build.SOC_MODEL;
                o.put("cpu", cpu);
                android.app.ActivityManager.MemoryInfo mi = new android.app.ActivityManager.MemoryInfo();
                ((android.app.ActivityManager) getSystemService(ACTIVITY_SERVICE)).getMemoryInfo(mi);
                o.put("ram", Math.round(Math.ceil(mi.totalMem / 1073741824.0)) + " GB");
                android.os.StatFs fs = new android.os.StatFs(android.os.Environment.getDataDirectory().getPath());
                o.put("storage", Math.round(fs.getAvailableBytes() / 1e9) + " GB free of " + Math.round(fs.getTotalBytes() / 1e9) + " GB");
                o.put("android", android.os.Build.VERSION.RELEASE);
                o.put("build", android.os.Build.DISPLAY);
                Class<?> p = Class.forName("com.android.internal.os.PowerProfile");
                Object profile = p.getConstructor(android.content.Context.class).newInstance(MainActivity.this);
                double mah = (Double) p.getMethod("getBatteryCapacity").invoke(profile);
                if (mah > 0) o.put("battery", Math.round(mah) + " mAh");
            } catch (Exception ignored) {}
            return o.toString();
        }

        @JavascriptInterface
        public void openSys(final String action) {
            if (action == null || !(action.startsWith("android.settings.") || action.equals("android.intent.action.POWER_USAGE_SUMMARY"))) return;
            runOnUiThread(new Runnable() { public void run() {
                try { startActivity(new android.content.Intent(action).addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)); }
                catch (Exception e) {
                    try { startActivity(new android.content.Intent("android.settings.SETTINGS").addFlags(android.content.Intent.FLAG_ACTIVITY_NEW_TASK)); }
                    catch (Exception ignored) {}
                }
            }});
        }

        @JavascriptInterface
        public String media(String haveKey) {
            try {
                MediaController c = player();
                if (c == null) return "";
                MediaMetadata m = c.getMetadata();
                if (m == null) return "";
                String title = text(m, MediaMetadata.METADATA_KEY_TITLE, MediaMetadata.METADATA_KEY_DISPLAY_TITLE);
                if (title.length() == 0) return "";
                String artist = text(m, MediaMetadata.METADATA_KEY_ARTIST, MediaMetadata.METADATA_KEY_ALBUM_ARTIST);
                PlaybackState s = c.getPlaybackState();
                boolean playing = s != null && s.getState() == PlaybackState.STATE_PLAYING;
                long pos = s == null ? 0 : s.getPosition();
                if (playing) pos += (long) ((SystemClock.elapsedRealtime() - s.getLastPositionUpdateTime()) * s.getPlaybackSpeed());
                String key = c.getPackageName() + "|" + title + "|" + artist;
                JSONObject o = new JSONObject();
                o.put("key", key); o.put("pkg", c.getPackageName()); o.put("t", title); o.put("a", artist);
                o.put("playing", playing); o.put("pos", Math.max(0, pos)); o.put("dur", m.getLong(MediaMetadata.METADATA_KEY_DURATION));
                if (!key.equals(haveKey)) {
                    Bitmap art = m.getBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART);
                    if (art == null) art = m.getBitmap(MediaMetadata.METADATA_KEY_ART);
                    if (art == null) art = m.getBitmap(MediaMetadata.METADATA_KEY_DISPLAY_ICON);
                    if (art != null) {
                        ByteArrayOutputStream out = new ByteArrayOutputStream();
                        Bitmap.createScaledBitmap(art, 200, 200, true).compress(Bitmap.CompressFormat.JPEG, 85, out);
                        o.put("art", "data:image/jpeg;base64," + Base64.encodeToString(out.toByteArray(), Base64.NO_WRAP));
                    }
                }
                return o.toString();
            } catch (Exception e) { return ""; }
        }

        @JavascriptInterface
        public void mediaCmd(String cmd) {
            MediaController c = player();
            if (c == null) return;
            MediaController.TransportControls t = c.getTransportControls();
            PlaybackState s = c.getPlaybackState();
            if ("next".equals(cmd)) t.skipToNext();
            else if ("prev".equals(cmd)) t.skipToPrevious();
            else if (s != null && s.getState() == PlaybackState.STATE_PLAYING) t.pause();
            else t.play();
        }


        /** JSON: [{"n":"Chrome","p":"com.android.chrome","i":"data:image/png;base64,...","c":"r,g,b","f":1?}, ...]
         *  i = just the icon's glyph (the launcher draws its own glass tile behind it); f = icon is full-bleed art, shown as is */
        @JavascriptInterface
        public String getApps() { return getAppsStyled(false); }

        @JavascriptInterface
        public String getAppsStyled(boolean colour) {
            JSONArray out = new JSONArray();
            try {
                PackageManager pm = getPackageManager();
                Intent q = new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER);
                List<ResolveInfo> list = pm.queryIntentActivities(q, 0);
                Set<String> seen = new HashSet<>();
                for (ResolveInfo r : list) {
                    String pkg = r.activityInfo.packageName;
                    if (pkg.equals(getPackageName()) || !seen.add(pkg)) continue;
                    Glyph g = glyph(rawIcon(pm, r), 120, !colour);
                    JSONObject o = new JSONObject();
                    o.put("n", String.valueOf(r.loadLabel(pm)));
                    o.put("p", pkg);
                    o.put("i", "data:image/png;base64," + g.png);
                    o.put("c", g.rgb);
                    if (g.full) o.put("f", 1);
                    out.put(o);
                }
            } catch (Exception ignored) {}
            return out.toString();
        }

        /** touch point as a fraction of the page, so it needs no density maths */
        @JavascriptInterface
        public void ripple(final float fx, final float fy) {
            runOnUiThread(new Runnable() { public void run() { ripple.start(fx * web.getWidth(), fy * web.getHeight()); } });
        }

        @JavascriptInterface
        public void rippleStop() {
            runOnUiThread(new Runnable() { public void run() { ripple.stop(); } });
        }

        @JavascriptInterface
        public boolean launch(String pkg) {
            try {
                Intent i = getPackageManager().getLaunchIntentForPackage(pkg);
                if (i == null) return false;
                i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED
                        | Intent.FLAG_ACTIVITY_NO_ANIMATION);
                // no system open animation at all: the launcher's own card is the transition, a second one on top looked like a glitch
                Bundle anim = android.app.ActivityOptions.makeCustomAnimation(MainActivity.this, 0, 0).toBundle();
                startActivity(i, anim);
                overridePendingTransition(0, 0);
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

        /** small key/value store that survives the app being killed (the launcher's saved layout) */
        @JavascriptInterface
        public String kvGet(String k) { return getSharedPreferences("aura", 0).getString(k, null); }

        @JavascriptInterface
        public void kvSet(String k, String v) { getSharedPreferences("aura", 0).edit().putString(k, v).apply(); }

        /** opens the system "App info" page of an app */
        @JavascriptInterface
        public void appInfo(String pkg) {
            try {
                Intent i = new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:" + pkg));
                i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                startActivity(i);
            } catch (Exception ignored) {}
        }

        /** depth wallpaper: cuts the main subject out of the photo (ML Kit, on-device). Result comes back via auraCutout(dataUrl). */
        @JavascriptInterface
        public void segment(final String dataUrl) {
            new Thread(new Runnable() {
                public void run() {
                    try {
                        byte[] raw = Base64.decode(dataUrl.substring(dataUrl.indexOf(',') + 1), Base64.DEFAULT);
                        BitmapFactory.Options o = new BitmapFactory.Options();
                        o.inJustDecodeBounds = true;
                        BitmapFactory.decodeByteArray(raw, 0, raw.length, o);
                        int sample = 1;
                        while (Math.max(o.outWidth, o.outHeight) / sample > 1280) sample *= 2;
                        o = new BitmapFactory.Options();
                        o.inSampleSize = sample;
                        Bitmap bmp = BitmapFactory.decodeByteArray(raw, 0, raw.length, o);
                        if (bmp == null) { cutFail("Could not read the photo"); return; }
                        final SubjectSegmenter seg = SubjectSegmentation.getClient(
                                new SubjectSegmenterOptions.Builder().enableForegroundBitmap().build());
                        seg.process(InputImage.fromBitmap(bmp, 0))
                            .addOnSuccessListener(new OnSuccessListener<SubjectSegmentationResult>() {
                                public void onSuccess(final SubjectSegmentationResult r) {
                                    new Thread(new Runnable() {
                                        public void run() {
                                            try {
                                                Bitmap fg = r.getForegroundBitmap();
                                                if (fg == null) { cutFail("No subject found"); return; }
                                                ByteArrayOutputStream bo = new ByteArrayOutputStream();
                                                fg.compress(Bitmap.CompressFormat.PNG, 100, bo);
                                                js("window.auraCutout&&auraCutout('data:image/png;base64,"
                                                        + Base64.encodeToString(bo.toByteArray(), Base64.NO_WRAP) + "')");
                                            } catch (Throwable t) { cutFail("Cutout failed"); }
                                            try { seg.close(); } catch (Exception ignored) {}
                                        }
                                    }).start();
                                }
                            })
                            .addOnFailureListener(new OnFailureListener() {
                                public void onFailure(Exception e) {
                                    cutFail("Needs Google Play services to download the cutout model");
                                    try { seg.close(); } catch (Exception ignored) {}
                                }
                            });
                    } catch (Throwable t) { cutFail("Cutout failed"); }
                }
            }).start();
        }

        @JavascriptInterface
        public void tilt(final boolean on) {
            runOnUiThread(new Runnable() { public void run() { tiltWanted = on; tiltUpdate(on); } });
        }

        @JavascriptInterface
        public void openSettings() {
            startActivity(new Intent(Settings.ACTION_SETTINGS).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK));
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

    private void cutFail(String m) { js("window.auraCutoutFail&&auraCutoutFail('" + m.replace("'", "") + "')"); }

    /** the app's own icon straight from its resources: phone makers often hand launchers a pre-themed bitmap that can't be split */
    private static Drawable rawIcon(PackageManager pm, ResolveInfo r) {
        try {
            ActivityInfo ai = r.activityInfo;
            int res = ai.getIconResource();
            if (res != 0) {
                Resources rs = pm.getResourcesForApplication(ai.applicationInfo);
                Drawable d = rs.getDrawableForDensity(res, DisplayMetrics.DENSITY_XXHIGH, null);
                if (d != null) return d;
            }
        } catch (Throwable ignored) {}
        return r.loadIcon(pm);
    }

    private static class Glyph { String png; String rgb = ""; boolean full; }

    /** Splits an app icon into its glyph (foreground / themed monochrome layer) so it can sit on the launcher's glass tile. */
    private static Glyph glyph(Drawable d, int size, boolean white) {
        Glyph g = new Glyph();
        Bitmap whole = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888);
        d.setBounds(0, 0, size, size);
        d.draw(new Canvas(whole));
        g.rgb = avgRgb(whole);
        Bitmap out = null;
        if (Build.VERSION.SDK_INT >= 26 && d instanceof AdaptiveIconDrawable) {
            AdaptiveIconDrawable ad = (AdaptiveIconDrawable) d;
            Drawable layer = null;
            if (white && Build.VERSION.SDK_INT >= 33) layer = ad.getMonochrome();   // the app's own themed-icon glyph
            boolean mono = layer != null;
            if (layer == null) layer = ad.getForeground();
            if (layer != null) {
                Bitmap fg = Bitmap.createBitmap(size, size, Bitmap.Config.ARGB_8888);
                layer.setBounds(0, 0, size, size);
                layer.draw(new Canvas(fg));
                float cov = coverage(fg);
                if (!mono && cov > 0.82f) {                                       // art that fills the whole icon
                    out = white ? keyOut(whole) : null;                           // flat colour behind a glyph -> keep just the glyph
                    if (out == null) { g.full = true; out = whole; }
                }
                else if (white && (mono || cov < 0.5f)) out = silhouette(fg);     // glyph -> soft white
                else out = fg;                                                    // big solid shapes stay in colour (a white blob looks worse)
            }
        }
        if (out == null) {                                                        // old-style icon
            out = white ? keyOut(whole) : null;
            if (out == null) { g.full = true; out = whole; }                      // can't be split: shown as is
        }
        ByteArrayOutputStream bo = new ByteArrayOutputStream();
        out.compress(Bitmap.CompressFormat.PNG, 100, bo);
        g.png = Base64.encodeToString(bo.toByteArray(), Base64.NO_WRAP);
        return g;
    }

    /** old-style icon on one flat colour: make that colour transparent and paint what is left soft white; null if it isn't that simple */
    private static Bitmap keyOut(Bitmap whole) {
        int n = whole.getWidth(), m = Math.max(3, n / 20);
        int[] cs = { whole.getPixel(n / 2, m), whole.getPixel(n / 2, n - 1 - m), whole.getPixel(m, n / 2), whole.getPixel(n - 1 - m, n / 2) };   // edge middles stay inside rounded corners
        int r = 0, g = 0, b = 0;
        for (int c : cs) {
            if ((c >>> 24) < 200) return null;
            r += (c >> 16) & 255; g += (c >> 8) & 255; b += c & 255;
        }
        r /= 4; g /= 4; b /= 4;
        for (int c : cs) if (colourDist(c, r, g, b) > 36) return null;           // corners must agree: a flat background
        int[] px = new int[n * n];
        whole.getPixels(px, 0, n, 0, 0, n, n);
        int lo = n * 18 / 108, hi = n * 90 / 108, hit = 0, all = 0;
        for (int y = 0; y < n; y++) for (int x = 0; x < n; x++) {
            int c = px[y * n + x];
            float k = (float) Math.min(1, Math.max(0, (colourDist(c, r, g, b) - 34) / 46)) * ((c >>> 24) / 255f);
            if (y >= lo && y < hi && x >= lo && x < hi) { all++; if (k > 0.8f) hit++; }
            px[y * n + x] = (((int) (k * 255)) << 24) | 0x00F6F0EE;
        }
        float cov = all == 0 ? 0 : hit / (float) all;
        if (cov < 0.03f || cov > 0.5f) return null;                              // nothing there, or a big solid shape
        Bitmap o = Bitmap.createBitmap(n, n, Bitmap.Config.ARGB_8888);
        o.setPixels(px, 0, n, 0, 0, n, n);
        return o;
    }

    private static double colourDist(int c, int r, int g, int b) {
        int dr = ((c >> 16) & 255) - r, dg = ((c >> 8) & 255) - g, db = (c & 255) - b;
        return Math.sqrt(dr * dr + dg * dg + db * db);
    }

    private static Bitmap silhouette(Bitmap src) {
        Bitmap o = Bitmap.createBitmap(src.getWidth(), src.getHeight(), Bitmap.Config.ARGB_8888);
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
        p.setColorFilter(new PorterDuffColorFilter(0xFFF6F0EE, PorterDuff.Mode.SRC_IN));
        new Canvas(o).drawBitmap(src, 0, 0, p);
        return o;
    }

    /** share of the visible 72/108 window that is opaque */
    private static float coverage(Bitmap b) {
        int n = b.getWidth(), a = n * 18 / 108, z = n * 90 / 108, hit = 0, all = 0;
        for (int y = a; y < z; y += 2) for (int x = a; x < z; x += 2) { all++; if ((b.getPixel(x, y) >>> 24) > 200) hit++; }
        return all == 0 ? 0 : hit / (float) all;
    }

    /** saturation-weighted average colour "r,g,b" (used to tint the app-opening animation) */
    private static String avgRgb(Bitmap b) {
        Bitmap s = Bitmap.createScaledBitmap(b, 12, 12, true);
        double r = 0, g = 0, bl = 0, n = 0;
        for (int y = 0; y < 12; y++) for (int x = 0; x < 12; x++) {
            int c = s.getPixel(x, y);
            if ((c >>> 24) < 200) continue;
            int cr = (c >> 16) & 255, cg = (c >> 8) & 255, cb = c & 255;
            double w = .15 + (Math.max(cr, Math.max(cg, cb)) - Math.min(cr, Math.min(cg, cb))) / 255.0 * 3;
            r += cr * w; g += cg * w; bl += cb * w; n += w;
        }
        if (n == 0) return "";
        return (int) (r / n) + "," + (int) (g / n) + "," + (int) (bl / n);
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
