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
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.os.IBinder;
import android.provider.Settings;
import android.util.DisplayMetrics;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.ImageView;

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
            if (Build.VERSION.SDK_INT >= 34) startForeground(1, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE);
            else startForeground(1, n);
        } catch (Exception e) { stopSelf(); return START_NOT_STICKY; }
        if (intent != null) {
            if (intent.hasExtra("bag")) bag = String.valueOf(intent.getStringExtra("bag"));
            if (intent.hasExtra("rest")) rest = String.valueOf(intent.getStringExtra("rest"));
        }
        if (bubble == null && Settings.canDrawOverlays(this)) addBubble();
        else if (bubble != null) { setTexts(); try { place(); wm.updateViewLayout(bubble, lp); } catch (Exception ignored) {} }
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

    android.widget.TextView tBag, tRest;
    String bag = "", rest = "";

    void place() {
        DisplayMetrics m = getResources().getDisplayMetrics();
        bubble.measure(View.MeasureSpec.UNSPECIFIED, View.MeasureSpec.UNSPECIFIED);
        int w = bubble.getMeasuredWidth(), hh = bubble.getMeasuredHeight();
        lp.width = WindowManager.LayoutParams.WRAP_CONTENT; lp.height = WindowManager.LayoutParams.WRAP_CONTENT;
        float fx = prefs.getFloat("rx", 1f), fy = prefs.getFloat("ry", -1f);
        int maxX = Math.max(0, m.widthPixels - w), maxY = Math.max(0, m.heightPixels - hh);
        int margin = (int) dp(2);
        lp.x = fx >= 0.5f ? maxX - margin : margin;
        // Standard: rechts oben auf der grünen Navigationsleiste (knapp unter der Statusleiste)
        lp.y = fy < 0 ? (int) (statusBar() + dp(6)) : Math.round(fy * maxY);
        lp.x = Math.max(0, Math.min(maxX, lp.x));
        lp.y = Math.max(0, Math.min(maxY, lp.y));
    }

    int statusBar() {
        int id = getResources().getIdentifier("status_bar_height", "dimen", "android");
        return id > 0 ? getResources().getDimensionPixelSize(id) : (int) dp(24);
    }

    void setTexts() {
        if (tBag == null) return;
        tBag.setText(bag.isEmpty() ? "Zur Tour" : "Tüte " + bag);
        tRest.setText(rest.isEmpty() ? "zurück zur App" : ("noch " + rest + (rest.equals("1") ? " Tüte" : " Tüten")));
    }

    void addBubble() {
        float sc = scale();
        android.widget.LinearLayout box = new android.widget.LinearLayout(this);
        box.setOrientation(android.widget.LinearLayout.HORIZONTAL);
        box.setGravity(Gravity.CENTER_VERTICAL);
        int ph = (int) dp(10 * sc), pv = (int) dp(7 * sc);
        box.setPadding(ph, pv + (int) dp(4), ph + (int) dp(2), pv);
        box.setBackground(new StripeBg(dp(14 * sc), dp(4)));
        ImageView img = new ImageView(this);
        img.setImageResource(R.drawable.bubble_logo);
        img.setScaleType(ImageView.ScaleType.CENTER_CROP);
        img.setOutlineProvider(new android.view.ViewOutlineProvider() {
            @Override public void getOutline(View v, android.graphics.Outline o) { o.setOval(0, 0, v.getWidth(), v.getHeight()); }
        });
        img.setClipToOutline(true);
        int is = (int) dp(32 * sc);
        android.widget.LinearLayout.LayoutParams ilp = new android.widget.LinearLayout.LayoutParams(is, is);
        ilp.setMarginEnd((int) dp(8 * sc));
        box.addView(img, ilp);
        android.widget.LinearLayout col = new android.widget.LinearLayout(this);
        col.setOrientation(android.widget.LinearLayout.VERTICAL);
        tBag = new android.widget.TextView(this);
        tBag.setTextColor(0xFF202124);
        tBag.setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 18 * sc);
        tBag.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
        tBag.setIncludeFontPadding(false);
        tRest = new android.widget.TextView(this);
        tRest.setTextColor(0xFF5F6368);
        tRest.setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 12.5f * sc);
        tRest.setIncludeFontPadding(false);
        tRest.setPadding(0, (int) dp(3), 0, 0);
        col.addView(tBag); col.addView(tRest);
        box.addView(col);
        bubble = new FrameLayout(this);
        int sp = (int) dp(8);
        bubble.setPadding(sp, sp, sp, sp);
        bubble.setClipToPadding(false);
        box.setElevation(dp(6));
        bubble.addView(box);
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
                            prefs.edit().putFloat("rx", fx).putFloat("ry", fy).apply();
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

    // weißes Kästchen mit Streifen oben in den vier Google-Farben
    class StripeBg extends android.graphics.drawable.Drawable {
        final android.graphics.Paint p = new android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG);
        final float r, sh;
        final int[] cols = {0xFF4285F4, 0xFFEA4335, 0xFFFBBC05, 0xFF34A853};
        StripeBg(float r, float sh) { this.r = r; this.sh = sh; }
        @Override public void draw(android.graphics.Canvas c) {
            android.graphics.Rect b = getBounds();
            android.graphics.RectF rf = new android.graphics.RectF(b);
            android.graphics.Path clip = new android.graphics.Path();
            clip.addRoundRect(rf, r, r, android.graphics.Path.Direction.CW);
            c.save(); c.clipPath(clip);
            p.setStyle(android.graphics.Paint.Style.FILL); p.setColor(Color.WHITE); c.drawRect(rf, p);
            float w = rf.width() / 4f;
            for (int k = 0; k < 4; k++) { p.setColor(cols[k]); c.drawRect(rf.left + k * w, rf.top, rf.left + (k + 1) * w + 1, rf.top + sh, p); }
            c.restore();
            p.setStyle(android.graphics.Paint.Style.STROKE); p.setStrokeWidth(dp(1)); p.setColor(0x22000000);
            c.drawRoundRect(new android.graphics.RectF(rf.left + dp(0.5f), rf.top + dp(0.5f), rf.right - dp(0.5f), rf.bottom - dp(0.5f)), r, r, p);
        }
        @Override public void setAlpha(int a) {}
        @Override public void setColorFilter(android.graphics.ColorFilter cf) {}
        @Override public int getOpacity() { return PixelFormat.TRANSLUCENT; }
        @Override public void getOutline(android.graphics.Outline o) { o.setRoundRect(getBounds(), r); }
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
        if (bubble != null) { try { wm.removeView(bubble); } catch (Exception ignored) {} bubble = null; }
        super.onDestroy();
    }
}
