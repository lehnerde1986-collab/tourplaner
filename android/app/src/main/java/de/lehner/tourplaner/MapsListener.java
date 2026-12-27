package de.lehner.tourplaner;

import android.app.Notification;
import android.os.Bundle;
import android.service.notification.NotificationListenerService;
import android.service.notification.StatusBarNotification;
import android.view.View;
import android.view.ViewGroup;
import android.widget.FrameLayout;
import android.widget.RemoteViews;
import android.widget.TextView;
import java.util.ArrayList;
import java.util.List;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

// liest aus der Navigations-Benachrichtigung von Google Maps die Restzeit und den Restweg bis zum Ziel
public class MapsListener extends NotificationListenerService {
    static final String MAPS = "com.google.android.apps.maps";
    static final Pattern DUR_H = Pattern.compile("(\\d+)\\s*(?:Std\\.?|h|hr)\\b\\s*(?:(\\d+)\\s*(?:Min\\.?|min))?", Pattern.CASE_INSENSITIVE);
    static final Pattern DUR_M = Pattern.compile("(\\d+)\\s*(?:Min\\.?|min)", Pattern.CASE_INSENSITIVE);
    static final Pattern DIST = Pattern.compile("(\\d+(?:[.,]\\d+)?)\\s*(km|m)(?![a-zA-Zäöü])");
    static String lastRaw = "";

    @Override public void onListenerConnected() {
        try { for (StatusBarNotification n : getActiveNotifications()) onNotificationPosted(n); } catch (Exception ignored) {}
    }

    @Override public void onNotificationPosted(StatusBarNotification sbn) {
        try {
            if (sbn == null || !MAPS.equals(sbn.getPackageName())) return;
            Notification n = sbn.getNotification();
            List<String> t = new ArrayList<>();
            Bundle x = n.extras;
            if (x != null) for (String k : new String[]{Notification.EXTRA_TITLE, Notification.EXTRA_TEXT, Notification.EXTRA_SUB_TEXT,
                    Notification.EXTRA_BIG_TEXT, Notification.EXTRA_INFO_TEXT, Notification.EXTRA_SUMMARY_TEXT, Notification.EXTRA_TITLE_BIG}) {
                CharSequence cs = x.getCharSequence(k); if (cs != null) t.add(cs.toString());
            }
            if (n.tickerText != null) t.add(n.tickerText.toString());
            int[] r = parse(t);
            if (r[0] < 0 && r[1] < 0) {
                // Maps nutzt teils eigene Ansichten: deren Texte auslesen
                for (RemoteViews rv : new RemoteViews[]{n.contentView, n.bigContentView}) {
                    if (rv == null) continue;
                    try { View v = rv.apply(getApplicationContext(), new FrameLayout(this)); texts(v, t); } catch (Exception ignored) {}
                }
                r = parse(t);
            }
            lastRaw = String.join(" | ", t);
            if (r[0] >= 0 || r[1] >= 0) BubbleService.mapsInfo(r[0], r[1]);
        } catch (Exception ignored) {}
    }

    static void texts(View v, List<String> out) {
        if (v instanceof TextView) { CharSequence cs = ((TextView) v).getText(); if (cs != null && cs.length() > 0) out.add(cs.toString()); }
        if (v instanceof ViewGroup) { ViewGroup g = (ViewGroup) v; for (int i = 0; i < g.getChildCount(); i++) texts(g.getChildAt(i), out); }
    }

    // Zeile mit der Restzeit suchen (z. B. „12 Min. · 11 km · Ankunft 06:40“); daraus Meter und Sekunden
    static int[] parse(List<String> all) {
        int bestScore = 0; int[] best = {-1, -1};
        for (String raw : all) {
            String s = raw.replace('\u00a0', ' ');
            int sec = -1, m = -1, score = 0;
            Matcher h = DUR_H.matcher(s);
            if (h.find()) { sec = Integer.parseInt(h.group(1)) * 3600 + (h.group(2) != null ? Integer.parseInt(h.group(2)) * 60 : 0); score += 2; }
            else { Matcher mm = DUR_M.matcher(s); if (mm.find()) { sec = Integer.parseInt(mm.group(1)) * 60; score += 2; } }
            if (sec < 0) continue;   // ohne Zeitangabe ist es die Entfernung bis zum Abbiegen – nicht nehmen
            Matcher d = DIST.matcher(s);
            if (d.find()) { double v = Double.parseDouble(d.group(1).replace(',', '.')); m = (int) Math.round("km".equals(d.group(2)) ? v * 1000 : v); score += 2; }
            if (s.matches(".*\\b\\d{1,2}:\\d{2}\\b.*")) score += 1;
            if (score > bestScore) { bestScore = score; best = new int[]{m, sec}; }
        }
        return best;
    }
}
