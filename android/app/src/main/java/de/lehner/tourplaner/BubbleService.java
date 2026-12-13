package de.lehner.tourplaner;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.ServiceInfo;
import android.content.res.Configuration;
import android.graphics.Color;
import android.graphics.PixelFormat;
import android.os.Build;
import android.os.IBinder;
import android.provider.Settings;
import android.util.DisplayMetrics;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.WindowManager;
import android.widget.FrameLayout;

public class BubbleService extends Service {
    static final String CH = "tour";
    WindowManager wm;
    FrameLayout bubble;
    WindowManager.LayoutParams lp;
    SharedPreferences prefs;

    @Override public IBinder onBind(Intent i) { return null; }

    float dp(float v) { return v * getResources().getDisplayMetrics().density; }

    @Override
    public void onCreate() {
        super.onCreate();
        wm = (WindowManager) getSystemService(Context.WINDOW_SERVICE);
        prefs = getSharedPreferences("bubble", MODE_PRIVATE);
    }

    @Override
    public int onStartCommand(Intent intent, int flags, int startId) {
        NotificationManager nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
        if (Build.VERSION.SDK_INT >= 26 && nm.getNotificationChannel(CH) == null) {
            NotificationChannel c = new NotificationChannel(CH, "Tour unterwegs", NotificationManager.IMPORTANCE_LOW);
            c.setDescription("Weg zurück in die Liefer-App während der Navigation");
            c.setShowBadge(false);
            nm.createNotificationChannel(c);
        }
        PendingIntent pi = PendingIntent.getActivity(this, 0, backIntent(), PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
        Notification n = new Notification.Builder(this, CH)
                .setSmallIcon(R.drawable.ic_stat)
                .setContentTitle("Tour läuft")
                .setContentText("Tippen, um zur Liefer-App zurückzukehren")
                .setContentIntent(pi)
                .setOngoing(true)
                .setColor(0xFF1A73E8)
                .build();
        try {
            boolean loc = hasLoc();
            if (Build.VERSION.SDK_INT >= 34) startForeground(1, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE | (loc ? ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION : 0));
            else if (Build.VERSION.SDK_INT >= 29 && loc) startForeground(1, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION);
            else startForeground(1, n);
        } catch (Exception e) { stopSelf(); return START_NOT_STICKY; }
        if (intent != null) {
            if (intent.hasExtra("bag")) bag = String.valueOf(intent.getStringExtra("bag"));
            if (intent.hasExtra("rest")) rest = String.valueOf(intent.getStringExtra("rest"));
            if (intent.hasExtra("total")) total = String.valueOf(intent.getStringExtra("total"));
            if (intent.hasExtra("eta")) eta = String.valueOf(intent.getStringExtra("eta"));
            dLat = intent.getDoubleExtra("lat", Double.NaN); dLng = intent.getDoubleExtra("lng", Double.NaN);
        }
        if (bubble == null && Settings.canDrawOverlays(this)) addBubble();
        else if (bubble != null) { setTexts(); try { place(); wm.updateViewLayout(bubble, lp); } catch (Exception ignored) {} }
        stopPulse();
        watchLocation();
        return START_NOT_STICKY;
    }

    Intent backIntent() {
        Intent i = new Intent(this, MainActivity.class);
        i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_REORDER_TO_FRONT | Intent.FLAG_ACTIVITY_SINGLE_TOP);
        return i;
    }

    // Kästchen oben rechts: passt sich der Bildschirmgröße an
    float scale() {
        DisplayMetrics m = getResources().getDisplayMetrics();
        float shortDp = Math.min(m.widthPixels, m.heightPixels) / m.density;
        return Math.max(0.9f, Math.min(1.35f, shortDp / 400f));
    }

    android.widget.TextView tBag, tRest, tLab, tOff, tEta, tEtaL;
    String eta = "";
    android.graphics.Typeface fBold, fMed, fReg;

    void fonts() {
        if (fBold != null) return;
        try { fBold = android.graphics.Typeface.createFromAsset(getAssets(), "dmsans_bold.ttf"); fMed = android.graphics.Typeface.createFromAsset(getAssets(), "dmsans_medium.ttf"); fReg = android.graphics.Typeface.createFromAsset(getAssets(), "dmsans_regular.ttf"); }
        catch (Exception e) { fBold = android.graphics.Typeface.DEFAULT_BOLD; fMed = android.graphics.Typeface.DEFAULT; fReg = android.graphics.Typeface.DEFAULT; }
    }
    android.widget.LinearLayout box;
    double dLat = Double.NaN, dLng = Double.NaN;
    android.location.LocationManager lm;
    android.location.LocationListener ll;
    android.animation.AnimatorSet pulse;

    boolean hasLoc() {
        return checkSelfPermission(android.Manifest.permission.ACCESS_FINE_LOCATION) == android.content.pm.PackageManager.PERMISSION_GRANTED
                || checkSelfPermission(android.Manifest.permission.ACCESS_COARSE_LOCATION) == android.content.pm.PackageManager.PERMISSION_GRANTED;
    }

    // Standort beobachten: kurz vor dem Ziel hüpft der Knopf, damit klar ist, dass er jetzt gedrückt werden soll
    void watchLocation() {
        stopWatch();
        if (Double.isNaN(dLat) || Double.isNaN(dLng) || !hasLoc()) return;
        try {
            lm = (android.location.LocationManager) getSystemService(LOCATION_SERVICE);
            ll = this::checkArrival;
            java.util.ArrayList<String> ps = new java.util.ArrayList<>();
            if (Build.VERSION.SDK_INT >= 31) ps.add("fused");
            ps.add(android.location.LocationManager.GPS_PROVIDER);
            ps.add(android.location.LocationManager.NETWORK_PROVIDER);
            ps.add(android.location.LocationManager.PASSIVE_PROVIDER);
            for (String p : ps) {
                try {
                    if (!lm.getAllProviders().contains(p)) continue;
                    lm.requestLocationUpdates(p, 1500, 0, ll, android.os.Looper.getMainLooper());
                    android.location.Location last = lm.getLastKnownLocation(p);
                    if (last != null && System.currentTimeMillis() - last.getTime() < 60000) checkArrival(last);
                } catch (Exception ignored) {}
            }
        } catch (Exception ignored) {}
    }

    // unter 75 m bis zum Stopp: Knopf hüpft; ab 120 m Entfernung wieder ruhig
    void checkArrival(android.location.Location l) {
        if (Double.isNaN(dLat) || Double.isNaN(dLng)) return;
        float[] r = new float[1];
        android.location.Location.distanceBetween(l.getLatitude(), l.getLongitude(), dLat, dLng, r);
        if (r[0] <= 75) startPulse(); else if (r[0] > 120) stopPulse();
    }

    void stopWatch() {
        try { if (lm != null && ll != null) lm.removeUpdates(ll); } catch (Exception ignored) {}
        ll = null;
    }

    void startPulse() {
        if (box == null || (pulse != null && pulse.isRunning())) return;
        android.animation.ObjectAnimator sx = android.animation.ObjectAnimator.ofFloat(box, "scaleX", 1f, 1.13f);
        android.animation.ObjectAnimator sy = android.animation.ObjectAnimator.ofFloat(box, "scaleY", 1f, 1.13f);
        android.animation.ObjectAnimator ty = android.animation.ObjectAnimator.ofFloat(box, "translationY", 0f, -uu(4));
        for (android.animation.ObjectAnimator a : new android.animation.ObjectAnimator[]{sx, sy, ty}) {
            a.setRepeatCount(android.animation.ValueAnimator.INFINITE);
            a.setRepeatMode(android.animation.ValueAnimator.REVERSE);
            a.setDuration(520);
            a.setInterpolator(new android.view.animation.AccelerateDecelerateInterpolator());
        }
        pulse = new android.animation.AnimatorSet();
        pulse.playTogether(sx, sy, ty);
        pulse.start();
    }

    void stopPulse() {
        if (pulse != null) { pulse.cancel(); pulse = null; }
        if (box != null) box.animate().scaleX(1f).scaleY(1f).translationY(0f).setDuration(150).start();
    }

    String bag = "", rest = "", total = "";
    BarView barView;
    // Maßeinheit des Knopfs: so breit wie die km/h-Anzeige von Google Maps (20 % der kurzen Bildschirmseite, gemessen an Dennis' Handy)
    float u = 1f;
    float uu(float v) { return v * u; }
    int shortSide() { DisplayMetrics m = getResources().getDisplayMetrics(); return Math.min(m.widthPixels, m.heightPixels); }

    void place() {
        DisplayMetrics m = getResources().getDisplayMetrics();
        bubble.measure(View.MeasureSpec.UNSPECIFIED, View.MeasureSpec.UNSPECIFIED);
        int hh = bubble.getMeasuredHeight();
        lp.width = WindowManager.LayoutParams.WRAP_CONTENT; lp.height = WindowManager.LayoutParams.WRAP_CONTENT;
        // fest: links mit demselben Randabstand wie die km/h-Anzeige (3 % der kurzen Seite);
        // Oberkante des Knopfs bei knapp einem Drittel der Bildschirmhöhe (wie von Dennis markiert)
        lp.x = Math.max(0, Math.round(shortSide() * 0.0305f - uu(9)));
        lp.y = Math.max(0, Math.min(m.heightPixels - hh, Math.round(m.heightPixels * 0.325f - uu(14))));
    }

    int statusBar() {
        int id = getResources().getIdentifier("status_bar_height", "dimen", "android");
        return id > 0 ? getResources().getDimensionPixelSize(id) : (int) dp(24);
    }

    android.widget.LinearLayout colRef;
    final java.util.HashMap<android.widget.TextView, Float> baseSize = new java.util.HashMap<>();

    // passt die Schrift automatisch an, damit alles sicher in den Knopf passt
    void fitTexts() {
        if (colRef == null) return;
        android.widget.TextView[] all = {tLab, tBag, tRest, tOff, tEta};
        for (android.widget.TextView v : all) { Float s = baseSize.get(v); if (s == null) { s = v.getTextSize(); baseSize.put(v, s); } v.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, s); }
        int pd = Math.round(uu(3)) + Math.round(uu(6));
        int colW = Math.round(uu(82)) - 2 * pd - Math.round(uu(9)) - Math.round(uu(6));
        int avail = Math.round(uu(156)) - 2 * pd;
        for (int i = 0; i < 6; i++) {
            colRef.measure(View.MeasureSpec.makeMeasureSpec(colW, View.MeasureSpec.AT_MOST), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED));
            int h = colRef.getMeasuredHeight(), w = 0;
            for (android.widget.TextView v : all) if (v.getVisibility() == View.VISIBLE) { v.measure(View.MeasureSpec.UNSPECIFIED, View.MeasureSpec.UNSPECIFIED); w = Math.max(w, v.getMeasuredWidth()); }
            float f = Math.min(1f, Math.min(avail / (float) Math.max(1, h), colW / (float) Math.max(1, w)));
            if (f >= 0.995f) break;
            for (android.widget.TextView v : all) v.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, v.getTextSize() * f * 0.98f);
        }
    }

    void setTexts() {
        if (tBag == null) return;
        boolean has = !bag.isEmpty();
        tLab.setText(has ? "TÜTE" : "TOUR");
        tBag.setText(has ? bag : "↩");
        tRest.setText(rest.isEmpty() ? "–" : rest);
        tOff.setText("offen");
        boolean hasEta = !eta.isEmpty();
        tEta.setText(eta); tEta.setVisibility(hasEta ? View.VISIBLE : View.GONE);
        tEtaL.setText("am Ziel"); tEtaL.setVisibility(View.GONE); // Größe des Knopfs bleibt wie vorher – die Zielfahne am Balken zeigt, dass die Zeit das Ende ist
        float f = 0f;
        try { float r = Float.parseFloat(rest), tt = Float.parseFloat(total); if (tt > 0) f = Math.max(0f, Math.min(1f, (tt - r) / tt)); } catch (Exception ignored) {}
        if (barView != null) { barView.frac = f; barView.invalidate(); }
        fitTexts();
    }

    android.widget.TextView tv(float sp, int color, boolean bold) {
        android.widget.TextView v = new android.widget.TextView(this);
        v.setTextColor(color);
        v.setTextSize(android.util.TypedValue.COMPLEX_UNIT_PX, uu(sp)); // feste Größe, unabhängig von der Schriftgrößen-Einstellung
        fonts();
        v.setTypeface(bold ? fBold : fMed);
        v.setIncludeFontPadding(false);
        v.setGravity(Gravity.CENTER_HORIZONTAL);
        v.setShadowLayer(uu(3), 0, uu(1), 0xE6000000);
        return v;
    }

    void addBubble() {
        u = shortSide() * 0.2003f / 82f;
        box = new android.widget.LinearLayout(this);
        box.setOrientation(android.widget.LinearLayout.HORIZONTAL);
        int bw = Math.round(uu(3));
        int pd = bw + Math.round(uu(6));
        box.setPadding(pd, pd, pd, pd);
        box.setBackground(new KnobBg(uu(15), bw));
        barView = new BarView(this);
        android.widget.LinearLayout.LayoutParams blp = new android.widget.LinearLayout.LayoutParams(Math.round(uu(9)), android.widget.LinearLayout.LayoutParams.MATCH_PARENT);
        blp.setMarginEnd(Math.round(uu(6)));
        box.addView(barView, blp);
        android.widget.LinearLayout col = new android.widget.LinearLayout(this);
        col.setOrientation(android.widget.LinearLayout.VERTICAL);
        col.setGravity(Gravity.CENTER);
        // Schrift wie Vorschlag 2: kleine Großbuchstaben mit Abstand, Zahlen schlank und groß
        tLab = tv(11, 0xFFE8EAED, false);
        tLab.setLetterSpacing(0.12f);
        tBag = tv(33, Color.WHITE, false); tBag.setTypeface(fReg);
        tBag.setPadding(0, Math.round(uu(1)), 0, 0);
        tRest = tv(25, 0xFF81C995, false); tRest.setTypeface(fReg);
        tRest.setPadding(0, Math.round(uu(3)), 0, 0);
        tOff = tv(12, 0xFF81C995, false);
        tOff.setPadding(0, 0, 0, 0);
        tEta = tv(16.5f, Color.WHITE, false);
        tEta.setPadding(0, Math.round(uu(3)), 0, 0);
        tEtaL = tv(12, 0xFFE8EAED, false);
        col.addView(tLab); col.addView(tBag); col.addView(tRest); col.addView(tOff); col.addView(tEta); col.addView(tEtaL);
        box.addView(col);
        box.setElevation(0);
        bubble = new FrameLayout(this);
        bubble.setPadding(Math.round(uu(9)), Math.round(uu(14)), Math.round(uu(9)), Math.round(uu(18)));
        bubble.setClipToPadding(false);
        // feste Größe: Breite = km/h-Anzeige, Höhe so, dass auch die Ankunftszeit sicher Platz hat
        bubble.addView(box, new FrameLayout.LayoutParams(Math.round(uu(82)), Math.round(uu(156))));
        colRef = col;
        bubble.setContentDescription("Zurück zur Liefer-App");
        setTexts();
        lp = new WindowManager.LayoutParams(WindowManager.LayoutParams.WRAP_CONTENT, WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                PixelFormat.TRANSLUCENT);
        lp.gravity = Gravity.TOP | Gravity.START;
        place();
        bubble.setOnTouchListener((v, e) -> {
            switch (e.getActionMasked()) {
                case MotionEvent.ACTION_DOWN: v.animate().scaleX(0.94f).scaleY(0.94f).setDuration(80).start(); return true;
                case MotionEvent.ACTION_UP: v.animate().scaleX(1f).scaleY(1f).setDuration(80).start(); backToApp(); return true;
                case MotionEvent.ACTION_CANCEL: v.animate().scaleX(1f).scaleY(1f).setDuration(80).start(); return true;
            }
            return false;
        });
        try { wm.addView(bubble, lp); } catch (Exception e) { bubble = null; }
    }

    // Fortschrittsbalken: füllt sich grün von unten
    class BarView extends View {
        float frac = 0f;
        final android.graphics.Paint p = new android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG);
        BarView(Context c) { super(c); }
        @Override protected void onDraw(android.graphics.Canvas c) {
            // vier Abschnitte von unten: Blau, Rot, Gelb, Grün – jeder füllt sich der Reihe nach, offene Teile blass
            int[] cols = {0xFF4285F4, 0xFFEA4335, 0xFFFBBC05, 0xFF34A853};
            float w = getWidth(), h = getHeight(), gap = uu(2.5f), sh = (h - 3 * gap) / 4f, r = Math.min(w / 2f, uu(4));
            p.setStyle(android.graphics.Paint.Style.FILL);
            for (int k = 0; k < 4; k++) {
                float bot = h - k * (sh + gap), top = bot - sh;
                p.setColor((cols[k] & 0x00FFFFFF) | 0x47000000);
                c.drawRoundRect(0, top, w, bot, r, r, p);
                float f = Math.max(0f, Math.min(1f, frac * 4f - k));
                if (f > 0) {
                    p.setColor(cols[k]);
                    c.save(); c.clipRect(0, bot - sh * f, w, bot);
                    c.drawRoundRect(0, top, w, bot, r, r, p);
                    c.restore();
                }
            }
        }
    }

    // durchsichtiger Knopf: Rahmen oben blau, rechts rot, unten gelb, links grün
    class KnobBg extends android.graphics.drawable.Drawable {
        final android.graphics.Paint p = new android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG);
        final float r, bw;
        KnobBg(float r, float bw) { this.r = r; this.bw = bw; }
        @Override public void draw(android.graphics.Canvas c) {
            android.graphics.RectF o = new android.graphics.RectF(getBounds());
            float cx = o.centerX(), cy = o.centerY();
            p.setStyle(android.graphics.Paint.Style.FILL);
            // Hintergrund: Schwarz mit 50 % Deckkraft – die Karte scheint durch
            p.setColor(0x80000000);
            c.drawRoundRect(o, r, r, p);
            android.graphics.RectF in = new android.graphics.RectF(o.left + bw / 2, o.top + bw / 2, o.right - bw / 2, o.bottom - bw / 2);
            int[] cols = {0xFF4285F4, 0xFFEA4335, 0xFFFBBC05, 0xFF34A853};
            float[][] tri = {{o.left, o.top, o.right, o.top}, {o.right, o.top, o.right, o.bottom}, {o.right, o.bottom, o.left, o.bottom}, {o.left, o.bottom, o.left, o.top}};
            p.setStyle(android.graphics.Paint.Style.STROKE); p.setStrokeWidth(bw);
            for (int k = 0; k < 4; k++) {
                android.graphics.Path t = new android.graphics.Path();
                float[] q = tri[k];
                float ex = (q[0] - cx) * 3 + cx, ey = (q[1] - cy) * 3 + cy, fx = (q[2] - cx) * 3 + cx, fy = (q[3] - cy) * 3 + cy;
                t.moveTo(cx, cy); t.lineTo(ex, ey); t.lineTo(fx, fy); t.close();
                c.save(); c.clipPath(t); p.setColor(cols[k]); c.drawRoundRect(in, r - bw / 2, r - bw / 2, p); c.restore();
            }
        }
        @Override public void setAlpha(int a) {}
        @Override public void setColorFilter(android.graphics.ColorFilter cf) {}
        @Override public int getOpacity() { return PixelFormat.TRANSLUCENT; }
        @Override public void getOutline(android.graphics.Outline ol) { ol.setRoundRect(getBounds(), r); }
    }

    void backToApp() {
        try { startActivity(backIntent().putExtra("bubble", true)); } catch (Exception ignored) {}
        stopSelf();
    }

    @Override
    public void onConfigurationChanged(Configuration c) {
        super.onConfigurationChanged(c);
        if (bubble != null) { place(); try { wm.updateViewLayout(bubble, lp); } catch (Exception ignored) {} }
    }

    @Override
    public void onDestroy() {
        stopWatch(); stopPulse();
        if (bubble != null) { try { wm.removeView(bubble); } catch (Exception ignored) {} bubble = null; }
        super.onDestroy();
    }
}
