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
    android.graphics.Typeface fBold, fMed;

    void fonts() {
        if (fBold != null) return;
        try { fBold = android.graphics.Typeface.createFromAsset(getAssets(), "dmsans_bold.ttf"); fMed = android.graphics.Typeface.createFromAsset(getAssets(), "dmsans_medium.ttf"); }
        catch (Exception e) { fBold = android.graphics.Typeface.DEFAULT_BOLD; fMed = android.graphics.Typeface.DEFAULT; }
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
            ll = l -> {
                float[] r = new float[1];
                android.location.Location.distanceBetween(l.getLatitude(), l.getLongitude(), dLat, dLng, r);
                if (r[0] <= 60) startPulse(); else if (r[0] > 90) stopPulse();
            };
            for (String p : new String[]{android.location.LocationManager.GPS_PROVIDER, android.location.LocationManager.NETWORK_PROVIDER})
                if (lm.isProviderEnabled(p)) lm.requestLocationUpdates(p, 2000, 3, ll, android.os.Looper.getMainLooper());
        } catch (Exception ignored) {}
    }

    void stopWatch() {
        try { if (lm != null && ll != null) lm.removeUpdates(ll); } catch (Exception ignored) {}
        ll = null;
    }

    void startPulse() {
        if (box == null || (pulse != null && pulse.isRunning())) return;
        android.animation.ObjectAnimator sx = android.animation.ObjectAnimator.ofFloat(box, "scaleX", 1f, 1.13f);
        android.animation.ObjectAnimator sy = android.animation.ObjectAnimator.ofFloat(box, "scaleY", 1f, 1.13f);
        android.animation.ObjectAnimator ty = android.animation.ObjectAnimator.ofFloat(box, "translationY", 0f, -dp(4));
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

    void place() {
        DisplayMetrics m = getResources().getDisplayMetrics();
        bubble.measure(View.MeasureSpec.UNSPECIFIED, View.MeasureSpec.UNSPECIFIED);
        int w = bubble.getMeasuredWidth(), hh = bubble.getMeasuredHeight();
        lp.width = WindowManager.LayoutParams.WRAP_CONTENT; lp.height = WindowManager.LayoutParams.WRAP_CONTENT;
        float fx = prefs.getFloat("wx", 0f), fy = prefs.getFloat("wy", -1f);
        int maxX = Math.max(0, m.widthPixels - w), maxY = Math.max(0, m.heightPixels - hh);
        int side = 0; // sichtbarer Rand = gleicher Abstand wie die grüne Google-Leiste (ca. 7 dp)
        lp.x = fx >= 0.5f ? maxX - side : side;
        // Standard: links, unter dem grünen Abbiegebalken und dem Hinweis „Dann:“
        // Standard: direkt unter der grünen Abbiegeleiste, mit demselben Abstand wie die Leiste zur Statusleiste
        lp.y = fy < 0 ? (int) (statusBar() + dp(141) - dp(14)) : Math.round(fy * maxY);
        lp.y = Math.max(0, Math.min(maxY, lp.y));
    }

    int statusBar() {
        int id = getResources().getIdentifier("status_bar_height", "dimen", "android");
        return id > 0 ? getResources().getDimensionPixelSize(id) : (int) dp(24);
    }

    void setTexts() {
        if (tBag == null) return;
        boolean has = !bag.isEmpty();
        tLab.setText(has ? "Tüte" : "Tour");
        tBag.setText(has ? bag : "↩");
        tRest.setText(rest.isEmpty() ? "–" : rest);
        tOff.setText("offen");
        boolean hasEta = !eta.isEmpty();
        tEta.setText(eta); tEta.setVisibility(hasEta ? View.VISIBLE : View.GONE);
        tEtaL.setText("am Ziel"); tEtaL.setVisibility(View.GONE); // Größe des Knopfs bleibt wie vorher – die Zielfahne am Balken zeigt, dass die Zeit das Ende ist
        float f = 0f;
        try { float r = Float.parseFloat(rest), tt = Float.parseFloat(total); if (tt > 0) f = Math.max(0f, Math.min(1f, (tt - r) / tt)); } catch (Exception ignored) {}
        if (barView != null) { barView.frac = f; barView.invalidate(); }
    }

    android.widget.TextView tv(float sp, int color, boolean bold) {
        android.widget.TextView v = new android.widget.TextView(this);
        v.setTextColor(color);
        v.setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, sp);
        fonts();
        v.setTypeface(bold ? fBold : fMed);
        v.setIncludeFontPadding(false);
        v.setGravity(Gravity.CENTER_HORIZONTAL);
        v.setShadowLayer(dp(3), 0, dp(1), 0xE6000000);
        return v;
    }

    void addBubble() {
        float sc = scale();
        box = new android.widget.LinearLayout(this);
        box.setOrientation(android.widget.LinearLayout.HORIZONTAL);
        int bw = (int) dp(3);
        box.setPadding(bw + (int) dp(6 * sc), bw + (int) dp(6 * sc), bw + (int) dp(6 * sc), bw + (int) dp(6 * sc));
        box.setBackground(new KnobBg(dp(15 * sc), bw));
        barView = new BarView(this);
        android.widget.LinearLayout.LayoutParams blp = new android.widget.LinearLayout.LayoutParams((int) dp(9 * sc), android.widget.LinearLayout.LayoutParams.MATCH_PARENT);
        blp.setMarginEnd((int) dp(7 * sc));
        box.addView(barView, blp);
        android.widget.LinearLayout col = new android.widget.LinearLayout(this);
        col.setOrientation(android.widget.LinearLayout.VERTICAL);
        col.setGravity(Gravity.CENTER);
        tLab = tv(12.5f * sc, 0xFFE8EAED, false);
        tBag = tv(29 * sc, Color.WHITE, true);
        tBag.setPadding(0, (int) dp(1), 0, 0);
        tRest = tv(23 * sc, 0xFF81C995, true);
        tRest.setPadding(0, (int) dp(4 * sc), 0, 0);
        tOff = tv(12.5f * sc, 0xFF81C995, false);
        tOff.setPadding(0, (int) dp(1), 0, 0);
        tEta = tv(15.5f * sc, Color.WHITE, true);
        tEta.setPadding(0, (int) dp(4 * sc), 0, 0);
        tEtaL = tv(12 * sc, 0xFFE8EAED, false);
        tEtaL.setPadding(0, (int) dp(2), 0, 0);
        col.addView(tLab); col.addView(tBag); col.addView(tRest); col.addView(tOff); col.addView(tEta); col.addView(tEtaL);
        box.addView(col);
        box.setElevation(0);
        bubble = new FrameLayout(this);
        int sp = (int) dp(10);
        bubble.setPadding((int) dp(9), (int) dp(14), (int) dp(9), (int) dp(18));
        bubble.setClipToPadding(false);
        // feste Größe wie vorher (ca. 82 × 127 dp), die Schrift füllt die Fläche aus
        bubble.addView(box, new FrameLayout.LayoutParams((int) dp(82 * sc), (int) dp(127 * sc)));
        bubble.setContentDescription("Zurück zur Liefer-App");
        setTexts();
        lp = new WindowManager.LayoutParams(WindowManager.LayoutParams.WRAP_CONTENT, WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                PixelFormat.TRANSLUCENT);
        lp.gravity = Gravity.TOP | Gravity.START;
        place();
        bubble.setOnTouchListener(new View.OnTouchListener() {
            float sx, sy; int ox, oy; boolean moved;
            @Override public boolean onTouch(View v, MotionEvent e) {
                switch (e.getActionMasked()) {
                    case MotionEvent.ACTION_DOWN:
                        sx = e.getRawX(); sy = e.getRawY(); ox = lp.x; oy = lp.y; moved = false;
                        v.animate().scaleX(0.94f).scaleY(0.94f).setDuration(80).start();
                        return true;
                    case MotionEvent.ACTION_MOVE:
                        float dx = e.getRawX() - sx, dy = e.getRawY() - sy;
                        if (!moved && Math.hypot(dx, dy) > dp(10)) moved = true;
                        if (moved) { lp.x = (int) (ox + dx); lp.y = (int) (oy + dy); try { wm.updateViewLayout(bubble, lp); } catch (Exception ignored) {} }
                        return true;
                    case MotionEvent.ACTION_UP:
                    case MotionEvent.ACTION_CANCEL:
                        v.animate().scaleX(1f).scaleY(1f).setDuration(80).start();
                        if (!moved) {
                            if (e.getActionMasked() == MotionEvent.ACTION_UP) backToApp();
                        } else {
                            DisplayMetrics m = getResources().getDisplayMetrics();
                            int w = bubble.getWidth(), hh = bubble.getHeight();
                            float fx = (lp.x + w / 2f) < m.widthPixels / 2f ? 0f : 1f; // an den Rand schnappen
                            float fy = Math.max(0f, Math.min(1f, lp.y / (float) Math.max(1, m.heightPixels - hh)));
                            prefs.edit().putFloat("wx", fx).putFloat("wy", fy).apply();
                            place();
                            try { wm.updateViewLayout(bubble, lp); } catch (Exception ignored) {}
                        }
                        return true;
                }
                return false;
            }
        });
        try { wm.addView(bubble, lp); } catch (Exception e) { bubble = null; }
    }

    // Fortschrittsbalken: füllt sich grün von unten
    class BarView extends View {
        float frac = 0f;
        final android.graphics.Paint p = new android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG);
        BarView(Context c) { super(c); }
        @Override protected void onDraw(android.graphics.Canvas c) {
            float w = getWidth(), r = w / 2f, top = dp(16), h = getHeight() - top;
            // Zielfahne oben am Balken
            p.setStyle(android.graphics.Paint.Style.FILL);
            p.setShadowLayer(dp(2), 0, dp(1), 0xCC000000);
            p.setColor(Color.WHITE);
            c.drawRect(w / 2f - dp(1), dp(1), w / 2f + dp(1), top + dp(2), p);
            android.graphics.Path fl = new android.graphics.Path();
            fl.moveTo(w / 2f + dp(1), dp(1)); fl.lineTo(w / 2f + dp(9), dp(4.5f)); fl.lineTo(w / 2f + dp(1), dp(8)); fl.close();
            c.drawPath(fl, p);
            p.clearShadowLayer();
            c.save(); c.translate(0, top);
            p.setColor(0x993C4043);
            c.drawRoundRect(0, 0, w, h, r, r, p);
            if (frac > 0) {
                float fh = Math.max(w, h * frac);
                p.setColor(0xFF34A853);
                c.drawRoundRect(0, h - fh, w, h, r, r, p);
            }
            c.restore();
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
