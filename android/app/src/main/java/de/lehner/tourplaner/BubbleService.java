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
        if (bubble == null && Settings.canDrawOverlays(this)) addBubble();
        return START_NOT_STICKY;
    }

    Intent backIntent() {
        Intent i = new Intent(this, MainActivity.class);
        i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_REORDER_TO_FRONT | Intent.FLAG_ACTIVITY_SINGLE_TOP);
        return i;
    }

    int size() {
        DisplayMetrics m = getResources().getDisplayMetrics();
        int shortSide = Math.min(m.widthPixels, m.heightPixels);
        // passt sich der Bildschirmgröße an: ca. 15 % der kurzen Seite, zwischen 52 und 72 dp
        return (int) Math.max(dp(52), Math.min(dp(72), shortSide * 0.15f));
    }

    void place() {
        DisplayMetrics m = getResources().getDisplayMetrics();
        int s = size();
        lp.width = s; lp.height = s;
        float fx = prefs.getFloat("fx", 0f), fy = prefs.getFloat("fy", 0.24f);
        int maxX = Math.max(0, m.widthPixels - s), maxY = Math.max(0, m.heightPixels - s);
        lp.x = Math.round(fx * maxX + (fx < 0.5f ? dp(10) : -dp(10)));
        lp.y = Math.round(fy * maxY);
        lp.x = Math.max(0, Math.min(maxX, lp.x));
    }

    void addBubble() {
        bubble = new FrameLayout(this);
        bubble.addView(new RingView(this), new FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT));
        bubble.setOutlineProvider(new android.view.ViewOutlineProvider() {
            @Override public void getOutline(View v, android.graphics.Outline o) { o.setOval(0, 0, v.getWidth(), v.getHeight()); }
        });
        bubble.setElevation(dp(8));
        ImageView img = new ImageView(this);
        img.setImageResource(R.drawable.bubble_logo);
        img.setScaleType(ImageView.ScaleType.CENTER_CROP);
        img.setOutlineProvider(new android.view.ViewOutlineProvider() {
            @Override public void getOutline(View v, android.graphics.Outline o) { o.setOval(0, 0, v.getWidth(), v.getHeight()); }
        });
        img.setClipToOutline(true);
        FrameLayout.LayoutParams il = new FrameLayout.LayoutParams(FrameLayout.LayoutParams.MATCH_PARENT, FrameLayout.LayoutParams.MATCH_PARENT);
        int m = (int) dp(6.5f);
        il.setMargins(m, m, m, m);
        bubble.addView(img, il);
        bubble.setContentDescription("Zurück zur Liefer-App");
        lp = new WindowManager.LayoutParams(0, 0,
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
                        v.animate().scaleX(0.9f).scaleY(0.9f).setDuration(80).start();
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
                            int s = size();
                            float fx = (lp.x + s / 2f) < m.widthPixels / 2f ? 0f : 1f; // an den Rand schnappen
                            float fy = Math.max(0f, Math.min(1f, lp.y / (float) Math.max(1, m.heightPixels - s)));
                            prefs.edit().putFloat("fx", fx).putFloat("fy", fy).apply();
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

    // Ring in den vier Google-Farben
    class RingView extends View {
        final android.graphics.Paint p = new android.graphics.Paint(android.graphics.Paint.ANTI_ALIAS_FLAG);
        final android.graphics.RectF r = new android.graphics.RectF();
        final int[] cols = {0xFF4285F4, 0xFFEA4335, 0xFFFBBC05, 0xFF34A853};
        RingView(Context c) { super(c); }
        @Override protected void onDraw(android.graphics.Canvas c) {
            float w = getWidth(), hh = getHeight(), sw = dp(4.5f);
            p.setStyle(android.graphics.Paint.Style.FILL); p.setColor(Color.WHITE);
            c.drawOval(0, 0, w, hh, p);
            p.setStyle(android.graphics.Paint.Style.STROKE); p.setStrokeWidth(sw); p.setStrokeCap(android.graphics.Paint.Cap.BUTT);
            r.set(sw / 2, sw / 2, w - sw / 2, hh - sw / 2);
            for (int k = 0; k < 4; k++) { p.setColor(cols[k]); c.drawArc(r, -135 + k * 90, 90.5f, false, p); }
        }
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
