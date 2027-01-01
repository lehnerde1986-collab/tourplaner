package de.lehner.tourplaner;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.ActivityNotFoundException;
import android.content.ContentValues;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Environment;
import android.provider.MediaStore;
import android.provider.Settings;
import android.util.Base64;
import android.view.View;
import android.view.Window;
import android.webkit.GeolocationPermissions;
import android.webkit.JavascriptInterface;
import android.webkit.ValueCallback;
import android.webkit.WebChromeClient;
import android.webkit.WebResourceRequest;
import android.webkit.WebSettings;
import android.webkit.WebView;
import android.webkit.WebViewClient;
import android.widget.Toast;

import androidx.core.content.FileProvider;

import java.io.File;
import java.io.FileOutputStream;
import java.io.OutputStream;

public class MainActivity extends Activity {
    static final String HOME = "https://lehnerde1986-collab.github.io/tourplaner/";
    static final String HOST = "lehnerde1986-collab.github.io";
    static final int REQ_FILE = 11, REQ_LOC = 12, REQ_NOTIF = 13;

    WebView web;
    static String infoBag = "", infoRest = "", infoTotal = "", infoEta = "";
    static double infoLat = Double.NaN, infoLng = Double.NaN;
    static boolean infoExact = false;
    static String infoName = "", infoStreet = "", infoCity = "", infoNote = "", infoBags = "", infoGroup = "";
    static boolean infoFixed = false;
    static MainActivity inst;
    boolean pendingBubble = false;
    android.os.Handler h = new android.os.Handler(android.os.Looper.getMainLooper());
    ValueCallback<Uri[]> fileCb;
    GeolocationPermissions.Callback geoCb;
    String geoOrigin;

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        inst = this;
        web = new WebView(this);
        setContentView(web);
        WebSettings s = web.getSettings();
        s.setJavaScriptEnabled(true);
        s.setDomStorageEnabled(true);
        s.setDatabaseEnabled(true);
        s.setGeolocationEnabled(true);
        s.setAllowFileAccess(false);
        s.setMediaPlaybackRequiresUserGesture(false);
        s.setSupportMultipleWindows(false);
        s.setJavaScriptCanOpenWindowsAutomatically(true);
        s.setUserAgentString(s.getUserAgentString() + " TourplanerApp/" + BuildConfigVersion());
        web.addJavascriptInterface(new Bridge(), "TPApp");
        web.setWebViewClient(new WebViewClient() {
            @Override
            public boolean shouldOverrideUrlLoading(WebView v, WebResourceRequest r) {
                Uri u = r.getUrl();
                if ("https".equals(u.getScheme()) && HOST.equals(u.getHost())) return false;
                openExternal(u.toString());
                return true;
            }
            @Override
            public void onPageFinished(WebView v, String url) { if (pendingBubble) runBubble(0); }
        });
        web.setWebChromeClient(new WebChromeClient() {
            @Override
            public void onGeolocationPermissionsShowPrompt(String origin, GeolocationPermissions.Callback cb) {
                if (hasLoc()) { cb.invoke(origin, true, false); return; }
                geoCb = cb; geoOrigin = origin;
                requestPermissions(new String[]{Manifest.permission.ACCESS_FINE_LOCATION, Manifest.permission.ACCESS_COARSE_LOCATION}, REQ_LOC);
            }
            @Override
            public boolean onShowFileChooser(WebView v, ValueCallback<Uri[]> cb, FileChooserParams p) {
                if (fileCb != null) fileCb.onReceiveValue(null);
                fileCb = cb;
                Intent i = new Intent(Intent.ACTION_GET_CONTENT);
                i.addCategory(Intent.CATEGORY_OPENABLE);
                i.setType("*/*");
                try { startActivityForResult(Intent.createChooser(i, "Datei wählen"), REQ_FILE); }
                catch (ActivityNotFoundException e) { fileCb = null; return false; }
                return true;
            }
        });
        if (getIntent() != null && getIntent().getBooleanExtra("bubble", false)) pendingBubble = true;
        if (b != null) web.restoreState(b); else web.loadUrl(HOME);
        firstStartChecks();
    }

    String BuildConfigVersion() {
        try { return getPackageManager().getPackageInfo(getPackageName(), 0).versionName; } catch (Exception e) { return "1"; }
    }

    boolean hasLoc() {
        return checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED
                || checkSelfPermission(Manifest.permission.ACCESS_COARSE_LOCATION) == PackageManager.PERMISSION_GRANTED;
    }

    void firstStartChecks() {
        // Standort wird für das Hüpfen des Knopfs am Ziel gebraucht, Benachrichtigungen für den Weg zurück
        java.util.ArrayList<String> need = new java.util.ArrayList<>();
        if (!hasLoc()) { need.add(Manifest.permission.ACCESS_FINE_LOCATION); need.add(Manifest.permission.ACCESS_COARSE_LOCATION); }
        if (Build.VERSION.SDK_INT >= 33 && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
                && !getPreferences(MODE_PRIVATE).getBoolean("askedNotif", false)) {
            getPreferences(MODE_PRIVATE).edit().putBoolean("askedNotif", true).apply();
            need.add(Manifest.permission.POST_NOTIFICATIONS);
        }
        if (!need.isEmpty()) requestPermissions(need.toArray(new String[0]), REQ_NOTIF);
        else askOverlay(false);
    }

    void askOverlay(boolean force) {
        if (Settings.canDrawOverlays(this)) return;
        if (!force && getPreferences(MODE_PRIVATE).getBoolean("askedOverlay", false)) return;
        getPreferences(MODE_PRIVATE).edit().putBoolean("askedOverlay", true).apply();
        new AlertDialog.Builder(this)
                .setTitle("Zurück-Knopf über Google Maps")
                .setMessage("Damit während der Navigation ein kleiner Knopf zurück in die Liefer-App erscheint, braucht die App die Erlaubnis „Über anderen Apps einblenden“.\n\nAuf der nächsten Seite den Schalter bei „Tourplaner“ einschalten und dann zurück.")
                .setPositiveButton("Erlauben", (d, w) -> {
                    try { startActivity(new Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION, Uri.parse("package:" + getPackageName()))); }
                    catch (Exception e) { startActivity(new Intent(Settings.ACTION_MANAGE_OVERLAY_PERMISSION)); }
                })
                .setNegativeButton("Später", null)
                .show();
    }

    boolean isMaps(String url) {
        String l = url.toLowerCase();
        return l.startsWith("google.navigation:") || l.startsWith("geo:") || l.contains("google.com/maps") || l.contains("maps.google.") || l.contains("maps.app.goo.gl");
    }

    void openExternal(String url) {
        try {
            Intent i;
            if (url.startsWith("intent:")) i = Intent.parseUri(url, Intent.URI_INTENT_SCHEME);
            else i = new Intent(Intent.ACTION_VIEW, Uri.parse(url));
            i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            boolean maps = isMaps(url);
            if (maps) {
                // Route direkt als Navigation starten (ohne Zwischenschritt „Starten“ in Google Maps)
                try {
                    Uri u = Uri.parse(url);
                    String dest = url.contains("/maps/dir/") ? u.getQueryParameter("destination") : null;
                    if (dest != null && !dest.isEmpty()) {
                        // genau gefundene Adresse: per Koordinaten navigieren – sonst macht Google aus „3/1“ eine „3-1“
                        String q = (infoExact && !Double.isNaN(infoLat) && !Double.isNaN(infoLng))
                                ? String.format(java.util.Locale.US, "%.6f,%.6f", infoLat, infoLng) : Uri.encode(dest);
                        Intent nav = new Intent(Intent.ACTION_VIEW, Uri.parse("google.navigation:q=" + q + "&mode=d"));
                        nav.setPackage("com.google.android.apps.maps");
                        nav.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
                        startBubble();
                        startActivity(nav);
                        return;
                    }
                } catch (Exception ignored) {}
                startBubble();
                try { i.setPackage("com.google.android.apps.maps"); startActivity(i); return; }
                catch (ActivityNotFoundException e) { i.setPackage(null); }
            }
            startActivity(i);
        } catch (Exception e) {
            Toast.makeText(this, "Konnte den Link nicht öffnen", Toast.LENGTH_SHORT).show();
        }
    }

    void startBubble() {
        Intent s = new Intent(this, BubbleService.class);
        s.putExtra("bag", infoBag);
        s.putExtra("rest", infoRest);
        s.putExtra("total", infoTotal);
        s.putExtra("eta", infoEta);
        s.putExtra("lat", infoLat);
        s.putExtra("lng", infoLng);
        s.putExtra("cName", infoName);
        s.putExtra("cStreet", infoStreet);
        s.putExtra("cCity", infoCity);
        s.putExtra("cNote", infoNote);
        s.putExtra("cBags", infoBags);
        s.putExtra("cGroup", infoGroup);
        s.putExtra("cFixed", infoFixed);
        try {
            if (Build.VERSION.SDK_INT >= 26) startForegroundService(s); else startService(s);
        } catch (Exception ignored) {}
        if (!Settings.canDrawOverlays(this) && !getPreferences(MODE_PRIVATE).getBoolean("overlayHint", false)) {
            getPreferences(MODE_PRIVATE).edit().putBoolean("overlayHint", true).apply();
            Toast.makeText(this, "Tipp: Unter „Mehr“ den Zurück-Knopf erlauben", Toast.LENGTH_LONG).show();
        }
    }

    void stopBubble() {
        try { stopService(new Intent(this, BubbleService.class)); } catch (Exception ignored) {}
    }

    @Override protected void onResume() { super.onResume(); web.onResume(); stopBubble(); }

    boolean mapsAccess() {
        String v = Settings.Secure.getString(getContentResolver(), "enabled_notification_listeners");
        return v != null && v.contains(getPackageName());
    }

    // einmal am Tag fragen: Benachrichtigungszugriff für den Fortschrittsring (Restweg aus Google Maps)
    void askMapsAccess() {
        if (mapsAccess() || !Settings.canDrawOverlays(this)) return;
        String today = new java.text.SimpleDateFormat("yyyyMMdd", java.util.Locale.GERMANY).format(new java.util.Date());
        if (today.equals(getPreferences(MODE_PRIVATE).getString("askedMaps", ""))) return;
        getPreferences(MODE_PRIVATE).edit().putString("askedMaps", today).apply();
        new AlertDialog.Builder(this)
                .setTitle("Fortschritt bis zum nächsten Stopp")
                .setMessage("Damit die Linie um die Nadel zeigt, wie weit es noch bis zum nächsten Stopp ist, liest die App den Restweg aus der Navigation von Google Maps.\n\nDafür auf der nächsten Seite „Tourplaner“ antippen und den Zugriff erlauben.\n\nIst der Schalter grau? Dann zuerst in den App-Infos von Tourplaner oben rechts auf ⋮ tippen und „Eingeschränkte Einstellungen zulassen“ wählen.")
                .setPositiveButton("Erlauben", (d, w) -> {
                    try { startActivity(new Intent(Settings.ACTION_NOTIFICATION_LISTENER_SETTINGS)); } catch (Exception ignored) {}
                })
                .setNeutralButton("App-Infos", (d, w) -> {
                    try { startActivity(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:" + getPackageName()))); } catch (Exception ignored) {}
                })
                .setNegativeButton("Später", null)
                .show();
    }
    @Override protected void onDestroy() { if (inst == this) inst = null; super.onDestroy(); }

    // für die schwebende Anzeige: Befehl in der Liefer-App ausführen, ohne sie zu öffnen
    static boolean runJs(String code, ValueCallback<String> cb) {
        MainActivity a = inst;
        if (a == null || a.web == null) return false;
        a.runOnUiThread(() -> { try { a.web.evaluateJavascript(code, cb); } catch (Exception e) { if (cb != null) cb.onReceiveValue(null); } });
        return true;
    }

    @Override protected void onPause() { web.onPause(); super.onPause(); }
    @Override protected void onSaveInstanceState(Bundle o) { super.onSaveInstanceState(o); web.saveState(o); }

    @Override
    protected void onNewIntent(Intent intent) {
        super.onNewIntent(intent);
        setIntent(intent);
        stopBubble();
        if (intent != null && intent.getBooleanExtra("bubble", false)) { pendingBubble = true; runBubble(0); }
    }

    // nach dem Zurückspringen über den Knopf: Stopp in der Web-App als geliefert markieren
    void runBubble(int tries) {
        if (!pendingBubble) return;
        h.postDelayed(() -> web.evaluateJavascript("window.tpBubbleBack?tpBubbleBack():0", r -> {
            if ("1".equals(r)) pendingBubble = false;
            else if (tries < 12) runBubble(tries + 1);
            else pendingBubble = false;
        }), tries == 0 ? 250 : 700);
    }

    @Override
    public void onBackPressed() {
        web.evaluateJavascript("(window.tpBack&&window.tpBack())?1:0", r -> {
            if ("1".equals(r)) return;
            if (web.canGoBack()) web.goBack(); else moveTaskToBack(true);
        });
    }

    @Override
    protected void onActivityResult(int req, int res, Intent data) {
        if (req == REQ_FILE && fileCb != null) {
            Uri u = (res == RESULT_OK && data != null) ? data.getData() : null;
            fileCb.onReceiveValue(u != null ? new Uri[]{u} : null);
            fileCb = null;
            return;
        }
        super.onActivityResult(req, res, data);
    }

    @Override
    public void onRequestPermissionsResult(int req, String[] p, int[] g) {
        if (req == REQ_LOC && geoCb != null) { geoCb.invoke(geoOrigin, hasLoc(), false); geoCb = null; }
        if (req == REQ_NOTIF) askOverlay(false);
    }

    void saveFile(String name, String mime, String b64, String mode) {
        try {
            byte[] data = Base64.decode(b64, Base64.DEFAULT);
            String safe = name.replaceAll("[\\\\/:*?\"<>|]", "_");
            if ("save".equals(mode) && Build.VERSION.SDK_INT >= 29) {
                ContentValues cv = new ContentValues();
                cv.put(MediaStore.Downloads.DISPLAY_NAME, safe);
                cv.put(MediaStore.Downloads.MIME_TYPE, mime);
                cv.put(MediaStore.Downloads.RELATIVE_PATH, Environment.DIRECTORY_DOWNLOADS);
                Uri u = getContentResolver().insert(MediaStore.Downloads.EXTERNAL_CONTENT_URI, cv);
                try (OutputStream o = getContentResolver().openOutputStream(u)) { o.write(data); }
                Toast.makeText(this, "Gespeichert unter Downloads: " + safe, Toast.LENGTH_LONG).show();
                return;
            }
            File dir = new File(getCacheDir(), "out");
            dir.mkdirs();
            File f = new File(dir, safe);
            try (FileOutputStream o = new FileOutputStream(f)) { o.write(data); }
            Uri u = FileProvider.getUriForFile(this, "de.lehner.tourplaner.files", f);
            Intent i;
            if ("open".equals(mode)) {
                i = new Intent(Intent.ACTION_VIEW);
                i.setDataAndType(u, mime);
            } else {
                i = new Intent(Intent.ACTION_SEND);
                i.setType(mime);
                i.putExtra(Intent.EXTRA_STREAM, u);
                i.putExtra(Intent.EXTRA_SUBJECT, safe);
            }
            i.addFlags(Intent.FLAG_GRANT_READ_URI_PERMISSION);
            startActivity(Intent.createChooser(i, "open".equals(mode) ? "Öffnen mit" : "Teilen"));
        } catch (Exception e) {
            Toast.makeText(this, "Datei konnte nicht geöffnet werden", Toast.LENGTH_LONG).show();
        }
    }

    class Bridge {
        @JavascriptInterface public String version() { return BuildConfigVersion(); }
        @JavascriptInterface public void openUrl(String url) { runOnUiThread(() -> openExternal(url)); }
        @JavascriptInterface public void saveFile(String name, String mime, String b64, String mode) { runOnUiThread(() -> MainActivity.this.saveFile(name, mime, b64, mode)); }
        @JavascriptInterface public void setInfo(String bag, String rest) { infoBag = bag == null ? "" : bag; infoRest = rest == null ? "" : rest; infoLat = Double.NaN; infoLng = Double.NaN; infoExact = false; infoName = ""; infoStreet = ""; infoCity = ""; infoNote = ""; infoBags = ""; infoFixed = false; infoGroup = ""; }
        @JavascriptInterface public void setInfo3(String bag, String rest, String total) { setInfo(bag, rest); infoTotal = total == null ? "" : total; }
        @JavascriptInterface public void setDest(double lat, double lng) { infoLat = lat; infoLng = lng; }
        @JavascriptInterface public void setExact(boolean e) { infoExact = e; }
        @JavascriptInterface public void setCustomer(String name, String street, String city, String note, String bags) {
            infoName = name == null ? "" : name; infoStreet = street == null ? "" : street; infoCity = city == null ? "" : city;
            infoNote = note == null ? "" : note; infoBags = bags == null ? "" : bags;
        }
        // Verdienst vom Bestellzähler holen (nur diese eine Adresse erlaubt)
        @JavascriptInterface public String getText(String url) {
            try {
                java.net.URL u = new java.net.URL(url);
                if (!"https".equals(u.getProtocol()) || !"zaehler.haustuerbaecker.de".equals(u.getHost())) return null;
                java.net.HttpURLConnection c = (java.net.HttpURLConnection) u.openConnection();
                c.setConnectTimeout(5000); c.setReadTimeout(5000); c.setUseCaches(false);
                if (c.getResponseCode() != 200) return null;
                try (java.io.InputStream in = c.getInputStream()) {
                    java.io.ByteArrayOutputStream o = new java.io.ByteArrayOutputStream();
                    byte[] b = new byte[4096]; int n; while ((n = in.read(b)) > 0 && o.size() < 65536) o.write(b, 0, n);
                    return o.toString("UTF-8");
                }
            } catch (Exception e) { return null; }
        }
        @JavascriptInterface public void setFixed(boolean f) { infoFixed = f; }
        @JavascriptInterface public void setGroup(String g) { infoGroup = g == null ? "" : g; }
        @JavascriptInterface public void setEta(String e) { infoEta = e == null ? "" : e; }
        @JavascriptInterface public boolean overlayOk() { return Settings.canDrawOverlays(MainActivity.this); }
        @JavascriptInterface public void askOverlay() { runOnUiThread(() -> MainActivity.this.askOverlay(true)); }
        @JavascriptInterface public void setBar(String hex, boolean dark) {
            runOnUiThread(() -> {
                try {
                    int c = Color.parseColor(hex);
                    Window w = getWindow();
                    w.setStatusBarColor(c);
                    w.setNavigationBarColor(c);
                    View d = w.getDecorView();
                    int f = d.getSystemUiVisibility();
                    if (dark) f &= ~(View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR | View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR);
                    else f |= View.SYSTEM_UI_FLAG_LIGHT_STATUS_BAR | View.SYSTEM_UI_FLAG_LIGHT_NAVIGATION_BAR;
                    d.setSystemUiVisibility(f);
                } catch (Exception ignored) {}
            });
        }
    }
}
