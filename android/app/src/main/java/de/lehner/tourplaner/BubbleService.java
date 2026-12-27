package de.lehner.tourplaner;

import android.animation.ValueAnimator;
import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.Context;
import android.content.Intent;
import android.content.pm.ServiceInfo;
import android.content.res.Configuration;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.LinearGradient;
import android.graphics.RadialGradient;
import android.graphics.Shader;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.PixelFormat;
import android.graphics.Rect;
import android.graphics.RectF;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.os.IBinder;
import android.provider.Settings;
import android.text.TextUtils;
import android.util.DisplayMetrics;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.MotionEvent;
import android.view.View;
import android.view.WindowManager;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.TextView;

/*
 * Schwebende Anzeige über Google Maps (Entwurf „Nadel, Farbe 3“):
 *  - mintgrüne Kartennadel mit der Tütennummer, darunter ein dunkles Schild mit „offen“ und Ankunft am Tourende
 *  - kurz vor dem Stopp rollt rechts daneben ein grünes Feld mit den Kundendaten aus (wie auf dem Etikett, ohne Artikel)
 *  - im Feld: „Geliefert“ (Stopp abhaken, Google Maps navigiert sofort zum nächsten Stopp, 10 Sekunden „Rückgängig“)
 *    und „Ziel setzen“ (aktueller Standort an der Haustür wird das gemerkte Ziel) – nur bei Stopps ohne gemerktes Ziel,
 *    sonst per langem Drücken aufs Feld („Ziel neu setzen“)
 *  - Antippen der Nadel = zurück in die Liefer-App (ohne abzuhaken)
 */
public class BubbleService extends Service {
    static final String CH = "tour";

    // Farben
    static final int MINT = 0xFF3FBFA8, PIN_TEXT = 0xFF08302B, PIN_LABEL = 0xB008302B;
    static final int SHIELD = 0xFF08302B, PANEL = 0xFF00594F, WHITE = 0xFFFFFFFF;

    WindowManager wm;
    FrameLayout root;
    WindowManager.LayoutParams lp;

    String bag = "", rest = "", total = "", eta = "";
    String cName = "", cStreet = "", cCity = "", cNote = "", cBags = "";
    boolean cFixed = false;
    android.location.Location lastLoc;
    final android.os.Handler h = new android.os.Handler(android.os.Looper.getMainLooper());
    double dLat = Double.NaN, dLng = Double.NaN;

    @Override public IBinder onBind(Intent i) { return null; }

    @Override
    public void onCreate() {
        super.onCreate();
        wm = (WindowManager) getSystemService(Context.WINDOW_SERVICE);
    }

    static String ex(Intent i, String k, String old) { return i.hasExtra(k) ? String.valueOf(i.getStringExtra(k)) : old; }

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
                .setColor(0xFF00594F)
                .build();
        try {
            boolean loc = hasLoc();
            if (Build.VERSION.SDK_INT >= 34) startForeground(1, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_SPECIAL_USE | (loc ? ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION : 0));
            else if (Build.VERSION.SDK_INT >= 29 && loc) startForeground(1, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION);
            else startForeground(1, n);
        } catch (Exception e) { stopSelf(); return START_NOT_STICKY; }
        if (intent != null) {
            bag = ex(intent, "bag", bag); rest = ex(intent, "rest", rest); total = ex(intent, "total", total); eta = ex(intent, "eta", eta);
            cName = ex(intent, "cName", cName); cStreet = ex(intent, "cStreet", cStreet); cCity = ex(intent, "cCity", cCity);
            cNote = ex(intent, "cNote", cNote); cBags = ex(intent, "cBags", cBags);
            if (intent.hasExtra("cFixed")) cFixed = intent.getBooleanExtra("cFixed", false);
            endUndo(false);
            showRepin = false;
            dLat = intent.getDoubleExtra("lat", Double.NaN); dLng = intent.getDoubleExtra("lng", Double.NaN);
        }
        if (root == null && Settings.canDrawOverlays(this)) addBubble();
        else if (root != null) { collapse(false); setTexts(); relayout(); }
        stopPulse();
        watchLocation();
        return START_NOT_STICKY;
    }

    Intent backIntent() {
        Intent i = new Intent(this, MainActivity.class);
        i.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_REORDER_TO_FRONT | Intent.FLAG_ACTIVITY_SINGLE_TOP);
        return i;
    }

    boolean hasLoc() {
        return checkSelfPermission(android.Manifest.permission.ACCESS_FINE_LOCATION) == android.content.pm.PackageManager.PERMISSION_GRANTED
                || checkSelfPermission(android.Manifest.permission.ACCESS_COARSE_LOCATION) == android.content.pm.PackageManager.PERMISSION_GRANTED;
    }

    // ---------- Standort: kurz vor dem Stopp ausrollen (oder hüpfen, wenn keine Kundendaten da sind) ----------
    android.location.LocationManager lm;
    android.location.LocationListener ll;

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

    boolean hasCustomer() { return !cName.isEmpty() || !cStreet.isEmpty(); }

    // unter 60 m bis zum Stopp: Feld rollt aus (ohne Hüpfen); ab 120 m Entfernung wieder eingerollt
    void checkArrival(android.location.Location l) {
        if (l != null && (lastLoc == null || !l.hasAccuracy() || !lastLoc.hasAccuracy() || l.getTime() > lastLoc.getTime() + 5000 || l.getAccuracy() <= lastLoc.getAccuracy())) lastLoc = l;
        if (undoActive() || busy || confirming) return; // während „Rückgängig“ läuft, bleibt das Feld stehen
        if (Double.isNaN(dLat) || Double.isNaN(dLng)) return;
        float[] r = new float[1];
        android.location.Location.distanceBetween(l.getLatitude(), l.getLongitude(), dLat, dLng, r);
        if (r[0] <= 60) { if (hasCustomer()) { stopPulse(); expand(); } else startPulse(); }
        else if (r[0] > 120) { stopPulse(); collapse(true); }
    }

    void stopWatch() {
        try { if (lm != null && ll != null) lm.removeUpdates(ll); } catch (Exception ignored) {}
        ll = null;
    }

    // ---------- Maße ----------
    // Maßeinheit: wie bisher an der km/h-Anzeige von Google Maps ausgerichtet (20 % der kurzen Bildschirmseite = 82 Einheiten)
    float u = 1f;
    float uu(float v) { return v * u; }
    int ui(float v) { return Math.round(v * u); }
    int shortSide() { DisplayMetrics m = getResources().getDisplayMetrics(); return Math.min(m.widthPixels, m.heightPixels); }

    static final float PIN_W = 72f;                    // Breite der Nadel
    static final float PIN_H = 106f;    // Stecknadel: Kopf + Nadel + Wellen an der Spitze
    static final float SHIELD_W = 66f, SHIELD_H = 39f, SHIELD_GAP = 4.8f, PILL_H = 19.5f, PILL_GAP = 2.7f;
    PillView pillName, pillTown;
    // Schild in Größe 4 (1,45), Nadel etwas kleiner (1,45 × 0,85) – bezogen auf die Feld-Einheit (1,15)
    static final float KS = 1.45f / 1.15f, KP = 1.45f * 0.85f / 1.15f;
    float up(float v) { return uu(v) * KP; }
    float us(float v) { return uu(v) * KS; }
    int pinLeft() { return Math.max(0, Math.round((us(SHIELD_W) - up(PIN_W)) / 2f)); }
    int pinCx() { return pinLeft() + Math.round(up(PIN_W) / 2f); }
    int pinCy() { return Math.round(up(PIN_W) / 2f); }
    // Glaskante (Rahmen 6)
    static final int GLASS = 0x66FFFFFF, GLASS_IN = 0x33FFFFFF, GLASS_PIN = 0xAAFFFFFF;
    static final float PANEL_H = 156f;
    static final float PAD_L = 9f, PAD_T = 14f, PAD_R = 9f, PAD_B = 18f; // Platz fürs Hüpfen

    Typeface fBold, fMed, fReg;
    void fonts() {
        if (fBold != null) return;
        try { fBold = Typeface.createFromAsset(getAssets(), "dmsans_bold.ttf"); fMed = Typeface.createFromAsset(getAssets(), "dmsans_medium.ttf"); fReg = Typeface.createFromAsset(getAssets(), "dmsans_regular.ttf"); }
        catch (Exception e) { fBold = Typeface.DEFAULT_BOLD; fMed = Typeface.DEFAULT; fReg = Typeface.DEFAULT; }
    }

    TextView tv(float size, int color, Typeface tf) {
        TextView v = new TextView(this);
        v.setTextColor(color);
        v.setTextSize(TypedValue.COMPLEX_UNIT_PX, uu(size)); // feste Größe, unabhängig von der Schriftgrößen-Einstellung
        v.setTypeface(tf);
        v.setIncludeFontPadding(false);
        return v;
    }

    // ---------- Aufbau ----------
    LinearLayout knob;      // Nadel + Schild (hüpft)
    PinView pin;
    ShieldView shield;
    LinearLayout panel;     // ausrollendes Feld
    BadgeView badge;
    TextView pName, pStreet, pCity, pNote;
    LinearLayout pNoteBox, pRow;
    boolean expanded = false;
    int shift = 0;          // wie weit das Fenster beim Ausrollen nach oben rückt
    int baseY = 0;

    void addBubble() {
        fonts();
        u = shortSide() * 0.2003f / 82f * 1.15f; // ausrollendes Feld: etwas größer als ursprünglich, Text passt gut
        root = new FrameLayout(this);
        root.setPadding(ui(PAD_L), ui(PAD_T), ui(PAD_R), ui(PAD_B));
        root.setClipToPadding(false);
        root.setClipChildren(false);

        buildPanel();
        root.addView(panel, new FrameLayout.LayoutParams(panelWidth(), ui(PANEL_H)));
        panel.setVisibility(View.GONE);

        knob = new LinearLayout(this);
        knob.setOrientation(LinearLayout.VERTICAL);
        knob.setClipChildren(false);
        knob.setElevation(uu(6)); // liegt immer über dem ausrollenden Feld
        pin = new PinView(this);
        pin.setLayerType(View.LAYER_TYPE_SOFTWARE, null); // für den Schatten
        LinearLayout.LayoutParams plp = new LinearLayout.LayoutParams(Math.round(up(PIN_W)), Math.round(up(PIN_H)));
        plp.leftMargin = pinLeft();
        knob.addView(pin, plp);
        shield = new ShieldView(this);
        LinearLayout.LayoutParams slp = new LinearLayout.LayoutParams(Math.round(us(SHIELD_W)), Math.round(us(SHIELD_H)));
        slp.topMargin = Math.round(us(SHIELD_GAP));
        shield.setElevation(uu(3));
        knob.addView(shield, slp);
        // darunter zwei Pillen: Nachname und Ort des Stopps, zu dem du gerade fährst
        pillName = new PillView(this, true); pillTown = new PillView(this, false);
        for (PillView pv : new PillView[]{pillName, pillTown}) {
            LinearLayout.LayoutParams q = new LinearLayout.LayoutParams(Math.round(us(SHIELD_W)), Math.round(us(PILL_H)));
            q.topMargin = Math.round(us(PILL_GAP));
            pv.setElevation(uu(3));
            knob.addView(pv, q);
        }
        root.addView(knob, new FrameLayout.LayoutParams(FrameLayout.LayoutParams.WRAP_CONTENT, FrameLayout.LayoutParams.WRAP_CONTENT));

        knob.setContentDescription("Zurück zur Liefer-App");
        setTexts();
        lp = new WindowManager.LayoutParams(WindowManager.LayoutParams.WRAP_CONTENT, WindowManager.LayoutParams.WRAP_CONTENT,
                WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY,
                WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN,
                PixelFormat.TRANSLUCENT);
        lp.gravity = Gravity.TOP | Gravity.START;
        place();
        // kurzes Tippen auf die Nadel macht nichts (nur kurzes Wackeln) – lang drücken fragt „Navigation beenden?“
        knob.setOnClickListener(v -> wiggle());
        knob.setOnLongClickListener(v -> {
            try { v.performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS); } catch (Exception ignored) {}
            showConfirm();
            return true;
        });
        try { wm.addView(root, lp); } catch (Exception e) { root = null; }
    }

    void buildPanel() {
        panel = new LinearLayout(this);
        panel.setOrientation(LinearLayout.VERTICAL);
        panel.setGravity(Gravity.CENTER_VERTICAL);
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(PANEL);
        bg.setCornerRadius(uu(9.8f));
        bg.setStroke(Math.max(2, ui(2.4f)), GLASS);
        GradientDrawable inner = new GradientDrawable();
        inner.setColor(0);
        inner.setCornerRadius(uu(9.8f) - uu(3.4f));
        inner.setStroke(Math.max(1, ui(0.6f)), GLASS_IN);
        android.graphics.drawable.LayerDrawable pbg = new android.graphics.drawable.LayerDrawable(new android.graphics.drawable.Drawable[]{bg, inner});
        pbg.setLayerInset(1, ui(3.4f), ui(3.4f), ui(3.4f), ui(3.4f));
        panel.setBackground(pbg);
        panel.setElevation(uu(4));
        // links beginnt das Feld in der Mitte der Nadel – der Inhalt fängt rechts neben der Nadel an
        panel.setPadding(Math.round(up(PIN_W) / 2f + uu(14.4f)), ui(6), ui(13), ui(6));

        pRow = new LinearLayout(this);
        pRow.setOrientation(LinearLayout.HORIZONTAL);
        pRow.setGravity(Gravity.CENTER_VERTICAL);
        badge = new BadgeView(this);
        LinearLayout.LayoutParams blp = new LinearLayout.LayoutParams(ui(35.4f), ui(35.4f));
        blp.rightMargin = ui(7.9f);
        pRow.addView(badge, blp);
        LinearLayout col = new LinearLayout(this);
        col.setOrientation(LinearLayout.VERTICAL);
        pName = tv(15.1f, WHITE, fBold);
        pName.setMaxLines(2); pName.setEllipsize(TextUtils.TruncateAt.END);
        pStreet = tv(12.1f, WHITE, fMed);
        pStreet.setMaxLines(2); pStreet.setEllipsize(TextUtils.TruncateAt.END);
        pStreet.setPadding(0, ui(2), 0, 0);
        col.addView(pName); col.addView(pStreet);
        pRow.addView(col, new LinearLayout.LayoutParams(0, LinearLayout.LayoutParams.WRAP_CONTENT, 1f));
        panel.addView(pRow, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));

        pCity = tv(10.2f, 0xBFFFFFFF, fReg);
        pCity.setMaxLines(1); pCity.setEllipsize(TextUtils.TruncateAt.END);
        LinearLayout.LayoutParams clp = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        clp.topMargin = ui(3.9f);
        panel.addView(pCity, clp);

        pNoteBox = new LinearLayout(this);
        GradientDrawable nb = new GradientDrawable();
        nb.setColor(0x1FFFFFFF);
        nb.setCornerRadius(uu(4.6f));
        pNoteBox.setBackground(nb);
        pNoteBox.setPadding(ui(6.6f), ui(4.6f), ui(6.6f), ui(4.6f));
        pNote = tv(9.5f, WHITE, fMed);
        pNote.setMaxLines(3); pNote.setEllipsize(TextUtils.TruncateAt.END);
        pNoteBox.addView(pNote);
        LinearLayout.LayoutParams nlp = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        nlp.topMargin = ui(7.2f);
        panel.addView(pNoteBox, nlp);

        // Knöpfe: Geliefert | Ziel setzen  (während „Rückgängig“: Hinweis + Rückgängig)
        btnRow = new LinearLayout(this);
        btnRow.setOrientation(LinearLayout.HORIZONTAL);
        btnRow.setGravity(Gravity.CENTER_VERTICAL);
        bDone = button("✓  Geliefert", true);
        bPin = button("Ziel setzen", false);
        undoInfo = tv(11f, WHITE, fBold);
        undoInfo.setText("✓ Geliefert");
        undoInfo.setGravity(Gravity.CENTER_VERTICAL);
        bUndo = button("Rückgängig", false);
        LinearLayout.LayoutParams b1 = new LinearLayout.LayoutParams(0, ui(30), 1.15f);
        LinearLayout.LayoutParams b2 = new LinearLayout.LayoutParams(0, ui(30), 1f);
        b2.leftMargin = ui(6);
        LinearLayout.LayoutParams b3 = new LinearLayout.LayoutParams(0, ui(30), 1f);
        LinearLayout.LayoutParams b4 = new LinearLayout.LayoutParams(0, ui(30), 1.15f);
        b4.leftMargin = ui(6);
        btnRow.addView(bDone, b1); btnRow.addView(bPin, b2); btnRow.addView(undoInfo, b3); btnRow.addView(bUndo, b4);
        LinearLayout.LayoutParams rlp = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, ui(30));
        rlp.topMargin = ui(9);
        panel.addView(btnRow, rlp);
        bDone.setOnClickListener(v -> deliver());
        bPin.setOnClickListener(v -> setTarget());
        bUndo.setOnClickListener(v -> undo());
        // langes Drücken aufs Feld: „Ziel neu setzen“ auch bei schon gemerkten Stopps
        panel.setOnLongClickListener(v -> {
            if (undoActive() || !cFixed) return false;
            showRepin = true; showButtons();
            try { v.performHapticFeedback(android.view.HapticFeedbackConstants.LONG_PRESS); } catch (Exception ignored) {}
            return true;
        });
        showButtons();
    }

    LinearLayout btnRow;
    TextView bDone, bPin, bUndo, undoInfo;
    boolean showRepin = false, busy = false;

    TextView button(String text, boolean filled) {
        TextView b = tv(10.5f, filled ? PANEL : WHITE, fBold);
        b.setText(text);
        b.setGravity(Gravity.CENTER);
        b.setSingleLine(true);
        b.setEllipsize(TextUtils.TruncateAt.END);
        b.setPadding(ui(4), 0, ui(4), 0);
        // glänzend und plastisch: oben heller, unten dunkle Kante; beim Drücken sinkt der Knopf ein
        android.graphics.drawable.StateListDrawable st = new android.graphics.drawable.StateListDrawable();
        st.addState(new int[]{android.R.attr.state_pressed}, face(filled, true));
        st.addState(new int[]{}, face(filled, false));
        b.setBackground(st);
        b.setPadding(ui(4), 0, ui(4), ui(1.5f));
        b.setClickable(true);
        return b;
    }

    android.graphics.drawable.Drawable face(boolean filled, boolean pressed) {
        float r = uu(15); int edge = Math.max(2, ui(2));
        GradientDrawable shadow = new GradientDrawable();
        shadow.setCornerRadius(r);
        shadow.setColor(filled ? 0xFF9FB8B3 : 0x55000000);
        GradientDrawable g = new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM,
                filled ? (pressed ? new int[]{0xFFE4EEEC, 0xFFF4F8F7} : new int[]{0xFFFFFFFF, 0xFFFFFFFF, 0xFFE2ECEA})
                       : (pressed ? new int[]{0x0DFFFFFF, 0x1FFFFFFF} : new int[]{0x40FFFFFF, 0x14FFFFFF, 0x0AFFFFFF}));
        g.setCornerRadius(r);
        if (!filled) g.setStroke(Math.max(1, ui(0.7f)), 0xCCFFFFFF);
        // feiner Glanzstreifen oben
        GradientDrawable shine = new GradientDrawable(GradientDrawable.Orientation.TOP_BOTTOM, new int[]{filled ? 0x00FFFFFF : 0x30FFFFFF, 0x00FFFFFF});
        shine.setCornerRadius(r);
        android.graphics.drawable.LayerDrawable ld = new android.graphics.drawable.LayerDrawable(
                pressed ? new android.graphics.drawable.Drawable[]{g} : new android.graphics.drawable.Drawable[]{shadow, g, shine});
        if (pressed) ld.setLayerInset(0, 0, edge, 0, 0);
        else { ld.setLayerInset(0, 0, edge, 0, 0); ld.setLayerInset(1, 0, 0, 0, edge); ld.setLayerInset(2, ui(3), ui(1), ui(3), edge + ui(14)); }
        return ld;
    }

    void showButtons() {
        if (btnRow == null) return;
        boolean u = undoActive();
        bDone.setVisibility(u ? View.GONE : View.VISIBLE);
        boolean pinVis = !u && (!cFixed || showRepin);
        bPin.setVisibility(pinVis ? View.VISIBLE : View.GONE);
        if (pinVis && !pinMsg) bPin.setText(cFixed ? "Ziel neu setzen" : "Ziel setzen");
        undoInfo.setVisibility(u ? View.VISIBLE : View.GONE);
        bUndo.setVisibility(u ? View.VISIBLE : View.GONE);
        bDone.setEnabled(!busy); bDone.setAlpha(busy ? 0.6f : 1f);
    }

    // Feld reicht von der Nadelmitte bis knapp vor die runden Knöpfe von Google Maps (rechts)
    int panelWidth() {
        DisplayMetrics m = getResources().getDisplayMetrics();
        int right = Math.round(m.widthPixels * 0.825f);
        int left = (lp != null ? lp.x : 0) + ui(PAD_L) + pinCx();
        int w = right - left;
        return Math.max(ui(150), Math.min(w, ui(330)));
    }

    float frac() {
        try { float r = Float.parseFloat(rest), t = Float.parseFloat(total); if (t > 0) return Math.max(0f, Math.min(1f, (t - r) / t)); } catch (Exception ignored) {}
        return 0f;
    }

    final java.util.HashMap<TextView, Float> base = new java.util.HashMap<>();

    void setTexts() {
        if (pin == null) return;
        pin.invalidate();
        shield.invalidate();
        updatePills();
        pName.setText(cName.isEmpty() ? cStreet : cName);
        pStreet.setText(cName.isEmpty() ? "" : cStreet);
        pStreet.setVisibility(cName.isEmpty() || cStreet.isEmpty() ? View.GONE : View.VISIBLE);
        pCity.setText(cCity);
        pCity.setVisibility(cCity.isEmpty() ? View.GONE : View.VISIBLE);
        pNote.setText(cNote);
        pNoteBox.setVisibility(cNote.trim().isEmpty() ? View.GONE : View.VISIBLE);
        boolean hasBags = !cBags.isEmpty();
        badge.setVisibility(hasBags ? View.VISIBLE : View.GONE);
        badge.invalidate();
        // Ort steht bündig unter der Straße (rechts vom Tüten-Kreis)
        pCity.setPadding(hasBags ? ui(35.4f + 7.9f) : 0, 0, 0, 0);
        showButtons();
        fitPanel();
    }

    // Schrift im Feld so weit verkleinern, dass alles sicher hineinpasst (nichts verschwindet hinter dem Rand)
    void fitPanel() {
        TextView[] all = {pName, pStreet, pCity, pNote};
        for (TextView v : all) { Float s = base.get(v); if (s == null) { s = v.getTextSize(); base.put(v, s); } v.setTextSize(TypedValue.COMPLEX_UNIT_PX, s); }
        int w = panelWidth(), h = ui(PANEL_H);
        for (int i = 0; i < 8; i++) {
            panel.measure(View.MeasureSpec.makeMeasureSpec(w, View.MeasureSpec.EXACTLY), View.MeasureSpec.makeMeasureSpec(0, View.MeasureSpec.UNSPECIFIED));
            int need = panel.getMeasuredHeight();
            boolean cut = false;
            for (TextView v : all) if (v.getVisibility() == View.VISIBLE && v.getLayout() != null && v.getLayout().getEllipsisCount(Math.max(0, v.getLineCount() - 1)) > 0) cut = true;
            if (need <= h && !cut) break;
            float f = Math.min(0.94f, h / (float) Math.max(1, need));
            for (TextView v : all) v.setTextSize(TypedValue.COMPLEX_UNIT_PX, v.getTextSize() * f);
        }
    }

    void place() {
        DisplayMetrics m = getResources().getDisplayMetrics();
        // links mit dem Randabstand der km/h-Anzeige; Nadel + Schild senkrecht mittig auf dem Bildschirm
        lp.x = Math.max(0, Math.round(shortSide() * 0.03f - uu(PAD_L)));
        float body = up(PIN_H) + us(SHIELD_GAP + SHIELD_H) + (pillsShown() ? 2 * us(PILL_GAP + PILL_H) : 0);
        int hh = Math.round(uu(PAD_T + PAD_B) + body);
        baseY = Math.max(0, Math.min(m.heightPixels - hh, Math.round(m.heightPixels * 0.5f - body / 2f - uu(PAD_T))));
        lp.y = baseY - (expanded ? shift : 0);
    }

    void relayout() {
        if (root == null) return;
        try {
            FrameLayout.LayoutParams pl = (FrameLayout.LayoutParams) panel.getLayoutParams();
            pl.width = panelWidth();
            place();
            wm.updateViewLayout(root, lp);
        } catch (Exception ignored) {}
    }

    // ---------- Ausrollen / Einrollen ----------
    ValueAnimator roll;

    void wiggle() {
        if (knob == null || (pulse != null && pulse.isRunning())) return;
        android.animation.ObjectAnimator a = android.animation.ObjectAnimator.ofFloat(knob, "rotation", 0f, -6f, 6f, -4f, 4f, 0f);
        knob.setPivotX(pinCx()); knob.setPivotY(up(PIN_H));
        a.setDuration(380); a.start();
    }

    // ---------- Navigation beenden (lang auf die Nadel drücken) ----------
    LinearLayout confirmBox;
    boolean confirming = false, expandedForConfirm = false;
    Runnable confirmTimeout;

    void buildConfirm() {
        confirmBox = new LinearLayout(this);
        confirmBox.setOrientation(LinearLayout.VERTICAL);
        confirmBox.setGravity(Gravity.CENTER_VERTICAL);
        TextView t = tv(15.1f, WHITE, fBold); t.setText("Navigation beenden?");
        TextView sub = tv(10.2f, 0xBFFFFFFF, fReg); sub.setText("Du kommst zurück in die Liefer-App.");
        sub.setPadding(0, ui(3), 0, 0);
        confirmBox.addView(t); confirmBox.addView(sub);
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        TextView bEnd = button("Beenden", true), bStay = button("Weiter fahren", false);
        LinearLayout.LayoutParams a = new LinearLayout.LayoutParams(0, ui(30), 1f);
        LinearLayout.LayoutParams b = new LinearLayout.LayoutParams(0, ui(30), 1.2f);
        b.leftMargin = ui(6);
        row.addView(bEnd, a); row.addView(bStay, b);
        LinearLayout.LayoutParams rl = new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, ui(30));
        rl.topMargin = ui(12);
        confirmBox.addView(row, rl);
        bEnd.setOnClickListener(v -> { hideConfirm(); backToApp(); });
        bStay.setOnClickListener(v -> hideConfirm());
        confirmBox.setVisibility(View.GONE);
        panel.addView(confirmBox, new LinearLayout.LayoutParams(LinearLayout.LayoutParams.MATCH_PARENT, LinearLayout.LayoutParams.WRAP_CONTENT));
    }

    void showConfirm() {
        if (root == null || undoActive() || busy) return;
        if (confirmBox == null) buildConfirm();
        stopPulse();
        confirming = true;
        expandedForConfirm = !expanded;
        for (int i = 0; i < panel.getChildCount(); i++) { View c = panel.getChildAt(i); c.setVisibility(c == confirmBox ? View.VISIBLE : View.GONE); }
        if (!expanded) expand(); else relayout();
        if (confirmTimeout != null) h.removeCallbacks(confirmTimeout);
        confirmTimeout = this::hideConfirm;
        h.postDelayed(confirmTimeout, 8000);
    }

    void hideConfirm() {
        if (!confirming) return;
        confirming = false;
        if (confirmTimeout != null) h.removeCallbacks(confirmTimeout);
        boolean close = expandedForConfirm;
        expandedForConfirm = false;
        Runnable restore = () -> {
            pRow.setVisibility(View.VISIBLE); btnRow.setVisibility(View.VISIBLE);
            if (confirmBox != null) confirmBox.setVisibility(View.GONE);
            setTexts();
        };
        if (close) { collapse(true); h.postDelayed(() -> { if (!expanded && !confirming) { restore.run(); relayout(); } }, 320); }
        else { restore.run(); relayout(); }
    }

    void expand() {
        if (root == null || expanded || (!hasCustomer() && !confirming)) return;
        expanded = true;
        setTexts();   // immer den aktuellen Stopp und die passenden Knöpfe zeigen
        int pinC = pinCy();
        shift = Math.max(0, ui(PANEL_H) / 2 - pinC);
        FrameLayout.LayoutParams kl = (FrameLayout.LayoutParams) knob.getLayoutParams();
        kl.topMargin = shift;
        FrameLayout.LayoutParams pl = (FrameLayout.LayoutParams) panel.getLayoutParams();
        pl.leftMargin = pinCx();
        pl.topMargin = shift + pinC - ui(PANEL_H) / 2;
        pl.width = panelWidth();
        fitPanel();
        panel.setClipBounds(new Rect(0, 0, 1, ui(PANEL_H)));
        panel.setVisibility(View.VISIBLE);
        relayout();
        if (roll != null) roll.cancel();
        roll = ValueAnimator.ofFloat(0f, 1f);
        roll.setDuration(420);
        roll.setInterpolator(new android.view.animation.DecelerateInterpolator(1.6f));
        roll.addUpdateListener(a -> {
            float f = (float) a.getAnimatedValue();
            int w = Math.max(1, Math.round(pl.width * f));
            panel.setClipBounds(new Rect(0, 0, w, ui(PANEL_H)));
        });
        roll.addListener(new android.animation.AnimatorListenerAdapter() {
            @Override public void onAnimationEnd(android.animation.Animator a) { panel.setClipBounds(null); }
        });
        roll.start();
    }

    void collapse(boolean animate) {
        if (root == null || !expanded) return;
        expanded = false;
        if (roll != null) roll.cancel();
        Runnable done = () -> {
            panel.setVisibility(View.GONE);
            panel.setClipBounds(null);
            ((FrameLayout.LayoutParams) knob.getLayoutParams()).topMargin = 0;
            relayout();
        };
        if (!animate) { done.run(); return; }
        int w0 = panel.getWidth();
        roll = ValueAnimator.ofFloat(1f, 0f);
        roll.setDuration(260);
        roll.addUpdateListener(a -> panel.setClipBounds(new Rect(0, 0, Math.max(1, Math.round(w0 * (float) a.getAnimatedValue())), ui(PANEL_H))));
        roll.addListener(new android.animation.AnimatorListenerAdapter() {
            boolean cancelled = false;
            @Override public void onAnimationCancel(android.animation.Animator a) { cancelled = true; }
            @Override public void onAnimationEnd(android.animation.Animator a) { if (!cancelled && !expanded) done.run(); }
        });
        roll.start();
    }

    // ---------- Hüpfen (nur noch, wenn keine Kundendaten da sind) ----------
    android.animation.AnimatorSet pulse;

    void startPulse() {
        if (knob == null || expanded || (pulse != null && pulse.isRunning())) return;
        knob.setPivotX(pinCx());
        knob.setPivotY(up(PIN_H));
        android.animation.ObjectAnimator sx = android.animation.ObjectAnimator.ofFloat(knob, "scaleX", 1f, 1.13f);
        android.animation.ObjectAnimator sy = android.animation.ObjectAnimator.ofFloat(knob, "scaleY", 1f, 1.13f);
        android.animation.ObjectAnimator ty = android.animation.ObjectAnimator.ofFloat(knob, "translationY", 0f, -uu(4));
        for (android.animation.ObjectAnimator a : new android.animation.ObjectAnimator[]{sx, sy, ty}) {
            a.setRepeatCount(ValueAnimator.INFINITE);
            a.setRepeatMode(ValueAnimator.REVERSE);
            a.setDuration(520);
            a.setInterpolator(new android.view.animation.AccelerateDecelerateInterpolator());
        }
        pulse = new android.animation.AnimatorSet();
        pulse.playTogether(sx, sy, ty);
        pulse.start();
    }

    void stopPulse() {
        if (pulse != null) { pulse.cancel(); pulse = null; }
        if (knob != null) knob.animate().scaleX(1f).scaleY(1f).translationY(0f).setDuration(150).start();
    }

    // ---------- Zeichnen ----------
    Paint textPaint(Typeface tf, float sizeU, int color) {
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        p.setTypeface(tf); p.setTextSize(uu(sizeU)); p.setColor(color); p.setTextAlign(Paint.Align.CENTER);
        return p;
    }

    // Text mittig zeichnen, bei Bedarf schmaler machen, damit er in die Breite passt
    void drawFit(Canvas c, String s, float cx, float baseline, Paint p, float maxW) {
        float w = p.measureText(s);
        float old = p.getTextSize();
        if (w > maxW && w > 0) p.setTextSize(old * maxW / w);
        c.drawText(s, cx, baseline, p);
        p.setTextSize(old);
    }

    // Stecknadel (Nadel 2): runder Glaskopf mit der Tütennummer, Metallnadel, an der Spitze laufen Wellen auf der Karte
    class PinView extends View {
        final Paint fill = new Paint(Paint.ANTI_ALIAS_FLAG);
        float phase = 0f;
        ValueAnimator wave;
        PinView(Context c) {
            super(c);
            wave = ValueAnimator.ofFloat(0f, 1f);
            wave.setDuration(2400); wave.setRepeatCount(ValueAnimator.INFINITE);
            wave.setInterpolator(new android.view.animation.LinearInterpolator());
            wave.addUpdateListener(a -> { phase = (float) a.getAnimatedValue(); invalidate(); });
        }
        @Override protected void onAttachedToWindow() { super.onAttachedToWindow(); if (!wave.isStarted()) wave.start(); }
        @Override protected void onDetachedFromWindow() { wave.cancel(); super.onDetachedFromWindow(); }
        @Override protected void onDraw(Canvas c) {
            float w = getWidth(), r = w / 2f - up(2.8f), cx = w / 2f, cy = w / 2f;
            float tip = Math.min(cy + r * 1.75f, getHeight() - up(12));
            // Wellen an der Spitze
            Paint wp = new Paint(Paint.ANTI_ALIAS_FLAG);
            wp.setStyle(Paint.Style.STROKE); wp.setStrokeWidth(up(1.6f));
            for (int k = 0; k < 3; k++) {
                float q = (phase + k / 3f) % 1f, rx = up(3) + q * up(31), ry = rx * 0.32f;
                wp.setColor(Color.argb(Math.round((1 - q) * 205), 64, 242, 204));
                c.drawOval(new RectF(cx - rx, tip + up(1) - ry, cx + rx, tip + up(1) + ry), wp);
            }
            // Schatten an der Spitze
            fill.setShader(new RadialGradient(cx, tip + up(1.5f), up(9), new int[]{0x99000000, 0x00000000}, null, Shader.TileMode.CLAMP));
            c.save(); c.scale(1f, 0.3f, cx, tip + up(1.5f)); c.drawCircle(cx, tip + up(1.5f), up(9), fill); c.restore();
            // Metallnadel
            Path ndl = new Path();
            float nw = up(2.6f);
            ndl.moveTo(cx - nw, cy + r * 0.8f); ndl.lineTo(cx + nw, cy + r * 0.8f); ndl.lineTo(cx + up(0.25f), tip - up(1)); ndl.lineTo(cx, tip); ndl.lineTo(cx - up(0.25f), tip - up(1)); ndl.close();
            fill.setShader(new LinearGradient(cx - nw, 0, cx + nw, 0, new int[]{0xFF8C9E9E, 0xFFF7FFFF, 0xFF66787A}, new float[]{0f, 0.45f, 1f}, Shader.TileMode.CLAMP));
            c.drawPath(ndl, fill);
            // Glaskopf
            fill.setShader(new RadialGradient(cx - r * 0.35f, cy - r * 0.4f, r * 1.4f, new int[]{0xFF9EEDD9, MINT, 0xFF1F8070}, new float[]{0f, 0.45f, 1f}, Shader.TileMode.CLAMP));
            fill.setShadowLayer(up(3), 0, up(1.5f), 0x66000000);
            c.drawCircle(cx, cy, r, fill);
            fill.clearShadowLayer();
            fill.setShader(new RadialGradient(cx - r * 0.25f, cy - r * 0.55f, r * 0.75f, new int[]{0x80FFFFFF, 0x00FFFFFF}, null, Shader.TileMode.CLAMP));
            c.save(); c.scale(1f, 0.55f, cx - r * 0.25f, cy - r * 0.55f); c.drawCircle(cx - r * 0.25f, cy - r * 0.55f, r * 0.75f, fill); c.restore();
            fill.setShader(null);
            Paint st = new Paint(Paint.ANTI_ALIAS_FLAG);
            st.setStyle(Paint.Style.STROKE); st.setStrokeWidth(up(2.6f)); st.setColor(0x8CFFFFFF);
            c.drawCircle(cx, cy, r - up(1.3f), st);
            boolean has = !bag.isEmpty();
            // Vorschlag 3: dunkle Schrift mit Mint-Neonschein, Zahl füllt die Nadel
            int glow = 0xFFA0FFEB;
            Paint lab = textPaint(fBold, 1f, PIN_TEXT);
            lab.setTextSize(r * 0.24f); lab.setLetterSpacing(0.25f);
            Rect lb = new Rect(); String lt = has ? "TÜTE" : "TOUR";
            lab.getTextBounds(lt, 0, lt.length(), lb);
            float ly = cy - r * 0.70f - lb.top;
            String n = has ? bag : "↩";
            Paint num = textPaint(fBold, 1f, PIN_TEXT);
            num.setLetterSpacing(-0.02f);
            num.setTextSize(r * 1.9f);
            Rect nb = new Rect(); num.getTextBounds(n, 0, n.length(), nb);
            // sicherer Bereich innerhalb der Blase, für ein- und zweistellige Zahlen
            float maxW = (n.length() > 1 ? 1.12f : 0.95f) * r, avail = r * 1.02f;
            float k = Math.min(1f, Math.min(maxW / Math.max(1, nb.width()), avail / Math.max(1, nb.height())));
            num.setTextSize(num.getTextSize() * k);
            num.getTextBounds(n, 0, n.length(), nb);
            float top = cy - r * 0.42f, ny = top + (avail - nb.height()) / 2f - nb.top;
            for (int i = 0; i < 2; i++) {
                lab.setShadowLayer(r * 0.08f, 0, 0, glow); num.setShadowLayer(r * 0.09f, 0, 0, glow);
                c.drawText(lt, cx, ly, lab);
                Paint.Align al = num.getTextAlign(); num.setTextAlign(Paint.Align.LEFT);
                c.drawText(n, cx - nb.exactCenterX(), ny, num); num.setTextAlign(al);
            }
        }
    }

    // dunkles Schild: offene Stopps | Ankunft am Tourende, unten der Fortschritt
    class ShieldView extends View {
        final Paint bg = new Paint(Paint.ANTI_ALIAS_FLAG);
        ShieldView(Context c) { super(c); }
        @Override protected void onDraw(Canvas c) {
            float w = getWidth(), h = getHeight(), rad = us(7.9f);
            Path clip = new Path();
            clip.addRoundRect(new RectF(0, 0, w, h), rad, rad, Path.Direction.CW);
            c.save(); c.clipPath(clip);
            bg.setColor(SHIELD); c.drawRect(0, 0, w, h, bg);
            float by = h - us(2.4f);   // Fortschritt liegt knapp über der Glaskante
            bg.setColor(0x26FFFFFF); c.drawRect(0, by - us(2), w, by, bg);
            bg.setColor(MINT); c.drawRect(0, by - us(2), w * frac(), by, bg);
            c.restore();
            // Glaskante: halbdurchsichtiger heller Rand, innen eine feine zweite Linie
            Paint st = new Paint(Paint.ANTI_ALIAS_FLAG);
            st.setStyle(Paint.Style.STROKE);
            float bw = us(2.4f);
            st.setStrokeWidth(bw); st.setColor(GLASS);
            c.drawRoundRect(new RectF(bw / 2f, bw / 2f, w - bw / 2f, h - bw / 2f), rad - bw / 2f, rad - bw / 2f, st);
            float iw = us(0.6f), io = bw * 1.4f;
            st.setStrokeWidth(iw); st.setColor(GLASS_IN);
            c.drawRoundRect(new RectF(io, io, w - io, h - io), Math.max(0, rad - io), Math.max(0, rad - io), st);
            bg.setColor(0x26FFFFFF);
            c.drawRect(w / 2f - us(0.35f), h * 0.2f, w / 2f + us(0.35f), h * 0.72f, bg);
            float colW = w / 2f - us(4);
            Paint big1 = textPaint(fBold, 13.1f * KS, MINT), big2 = textPaint(fBold, 11.8f * KS, WHITE), sm = textPaint(fMed, 5.9f * KS, 0xCCFFFFFF);
            float lx = w / 4f, rx = w * 3f / 4f, nb = h * 0.52f, lb = h * 0.78f;
            drawFit(c, rest.isEmpty() ? "–" : rest, lx, nb, big1, colW);
            drawFit(c, "offen", lx, lb, sm, colW);
            drawFit(c, eta.isEmpty() ? "–" : eta, rx, nb, big2, colW);
            drawFit(c, "Ende", rx, lb, sm, colW);
        }
    }

    // Nachname: letztes Wort des Namens („Familie Kemmler“ → „Kemmler“); ohne Namen die Straße
    String surname() {
        String n = cName == null ? "" : cName.trim();
        if (n.isEmpty()) return cStreet == null ? "" : cStreet.trim();
        n = n.replaceAll("(?i)^(familie|fam\\.|herr|frau|hr\\.|fr\\.)\\s+", "");
        if (n.contains(",")) return n.substring(0, n.indexOf(',')).trim();   // „Kemmler, Max“
        String[] w = n.split("\\s+");
        return w[w.length - 1];
    }
    // Ort ohne Postleitzahl
    String town() { return (cCity == null ? "" : cCity).replaceAll("^\\s*\\d{4,5}\\s*", "").trim(); }
    boolean pillsShown() { return hasCustomer() && (!surname().isEmpty() || !town().isEmpty()); }
    void updatePills() {
        if (pillName == null) return;
        boolean on = pillsShown();
        pillName.setVisibility(on && !surname().isEmpty() ? View.VISIBLE : View.GONE);
        pillTown.setVisibility(on && !town().isEmpty() ? View.VISIBLE : View.GONE);
        pillName.invalidate(); pillTown.invalidate();
    }

    // Pille im Stil des Schilds (Glaskante), mit Symbol links
    class PillView extends View {
        final boolean name; final Paint bg = new Paint(Paint.ANTI_ALIAS_FLAG);
        PillView(Context c, boolean name) { super(c); this.name = name; }
        @Override protected void onDraw(Canvas c) {
            float w = getWidth(), h = getHeight(), r = h / 2f, bw = us(2.4f);
            bg.setStyle(Paint.Style.FILL); bg.setColor(SHIELD);
            c.drawRoundRect(new RectF(0, 0, w, h), r, r, bg);
            bg.setStyle(Paint.Style.STROKE); bg.setStrokeWidth(bw); bg.setColor(GLASS);
            c.drawRoundRect(new RectF(bw / 2f, bw / 2f, w - bw / 2f, h - bw / 2f), r - bw / 2f, r - bw / 2f, bg);
            // Text zuerst messen, dann Symbol + Text gemeinsam mittig setzen
            float iy = h / 2f, s = us(3.9f), gap = us(2.6f), side = us(4.5f);
            String txt = name ? surname() : town();
            Paint tp = textPaint(name ? fBold : fMed, (name ? 9.0f : 8.2f) * KS, WHITE);
            tp.setTextAlign(Paint.Align.LEFT);
            float maxW = w - 2 * side - 2 * s - gap, tw = tp.measureText(txt);
            if (tw > maxW && tw > 0) tp.setTextSize(Math.max(tp.getTextSize() * maxW / tw, uu(5f) * KS));
            String out = txt; while (tp.measureText(out) > maxW && out.length() > 2) out = out.substring(0, out.length() - 2) + "…";
            float total = 2 * s + gap + tp.measureText(out), start = Math.max(side, (w - total) / 2f);
            float ix = start + s, x0 = start + 2 * s + gap;
            bg.setStyle(Paint.Style.FILL); bg.setColor(MINT);
            if (name) { c.drawCircle(ix, iy - s * 0.45f, s * 0.55f, bg); c.drawRoundRect(new RectF(ix - s, iy + s * 0.2f, ix + s, iy + s * 1.15f), s, s, bg); }
            else { Path p = new Path(); p.addCircle(ix, iy - s * 0.35f, s * 0.85f, Path.Direction.CW); c.drawPath(p, bg);
                Path t = new Path(); t.moveTo(ix - s * 0.75f, iy); t.lineTo(ix + s * 0.75f, iy); t.lineTo(ix, iy + s * 1.2f); t.close(); c.drawPath(t, bg);
                bg.setColor(SHIELD); c.drawCircle(ix, iy - s * 0.35f, s * 0.34f, bg); }
            Paint.FontMetrics fm = tp.getFontMetrics();
            c.drawText(out, x0, iy - (fm.ascent + fm.descent) / 2f, tp);
        }
    }

    // weißer Kreis mit der Tütenzahl im ausgerollten Feld
    class BadgeView extends View {
        final Paint bg = new Paint(Paint.ANTI_ALIAS_FLAG);
        BadgeView(Context c) { super(c); }
        @Override protected void onDraw(Canvas c) {
            float w = getWidth(), cx = w / 2f;
            bg.setColor(WHITE);
            c.drawCircle(cx, cx, cx, bg);
            Paint num = textPaint(fBold, 16.4f, PANEL), lab = textPaint(fBold, 5.2f, PANEL);
            lab.setLetterSpacing(0.12f);
            boolean one = "1".equals(cBags.trim());
            drawFit(c, cBags, cx, cx + uu(3.5f), num, w * 0.8f);
            drawFit(c, one ? "TÜTE" : "TÜTEN", cx, cx + uu(10), lab, w * 0.8f);
        }
    }

    void backToApp() {
        try { startActivity(backIntent()); } catch (Exception ignored) {}
        stopSelf();
    }

    // Notlösung, falls die Liefer-App gerade nicht im Hintergrund erreichbar ist: öffnen und dort abhaken lassen (wie früher)
    void deliverViaApp() {
        try { startActivity(backIntent().putExtra("bubble", true)); } catch (Exception ignored) {}
        stopSelf();
    }

    // ---------- Geliefert → sofort weiter zum nächsten Stopp ----------
    int undoK = -1, undoLeft = 0;
    boolean undoLast = false, pinMsg = false;
    String nBag, nRest, nTotal, nEta, nName, nStreet, nCity, nNote, nBags;
    boolean nFixed;
    double nLat, nLng;
    Runnable tick;

    boolean undoActive() { return undoK >= 0; }

    static org.json.JSONObject parse(String r) {
        try { Object o = new org.json.JSONTokener(r).nextValue(); if (o instanceof String) o = new org.json.JSONTokener((String) o).nextValue(); return o instanceof org.json.JSONObject ? (org.json.JSONObject) o : null; }
        catch (Exception e) { return null; }
    }

    void deliver() {
        if (busy || undoActive()) return;
        busy = true; showButtons();
        try { bDone.performHapticFeedback(android.view.HapticFeedbackConstants.VIRTUAL_KEY); } catch (Exception ignored) {}
        final boolean[] answered = {false};
        Runnable fallback = () -> { if (!answered[0]) { answered[0] = true; busy = false; deliverViaApp(); } };
        boolean sent = MainActivity.runJs("JSON.stringify(window.tpBubbleDeliver?tpBubbleDeliver():{ok:0})", r -> {
            if (answered[0]) return;
            answered[0] = true; busy = false;
            org.json.JSONObject j = r == null ? null : parse(r);
            if (j == null || j.optInt("ok") != 1) { deliverViaApp(); return; }
            undoK = j.optInt("k", -1);
            undoLast = j.optInt("last") == 1;
            if (!undoLast) {
                takeNext();
                // Pin und Schild zeigen schon den nächsten Stopp, das Feld noch den gerade gelieferten
                bag = nBag; rest = nRest; total = nTotal; eta = nEta; dLat = nLat; dLng = nLng;
                pin.invalidate(); shield.invalidate(); updatePills();
                navTo(j.optString("q", ""));
            }
            startUndo();
        });
        if (!sent) { answered[0] = true; busy = false; deliverViaApp(); return; }
        h.postDelayed(fallback, 4000);
    }

    // die Liefer-App hat die Infos zum nächsten Stopp gerade gesetzt
    void takeNext() {
        nBag = MainActivity.infoBag; nRest = MainActivity.infoRest; nTotal = MainActivity.infoTotal; nEta = MainActivity.infoEta;
        nName = MainActivity.infoName; nStreet = MainActivity.infoStreet; nCity = MainActivity.infoCity; nNote = MainActivity.infoNote; nBags = MainActivity.infoBags;
        nFixed = MainActivity.infoFixed; nLat = MainActivity.infoLat; nLng = MainActivity.infoLng;
    }

    void applyNext() {
        bag = nBag; rest = nRest; total = nTotal; eta = nEta; dLat = nLat; dLng = nLng;
        cName = nName; cStreet = nStreet; cCity = nCity; cNote = nNote; cBags = nBags; cFixed = nFixed;
        if (ll == null) watchLocation();
    }

    void navTo(String q) {
        if (q == null || q.isEmpty()) return;
        try {
            String d = q.matches("-?\\d+(\\.\\d+)?,-?\\d+(\\.\\d+)?") ? q : android.net.Uri.encode(q);
            Intent nav = new Intent(Intent.ACTION_VIEW, android.net.Uri.parse("google.navigation:q=" + d + "&mode=d"));
            nav.setPackage("com.google.android.apps.maps");
            nav.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            startActivity(nav);
        } catch (Exception ignored) {}
    }

    void startUndo() {
        undoLeft = 3;
        undoInfo.setText(undoLast ? "✓ Letzter Stopp" : "✓ Geliefert");
        bUndo.setText("Rückgängig · " + undoLeft);
        showButtons();
        if (tick != null) h.removeCallbacks(tick);
        tick = new Runnable() { @Override public void run() {
            undoLeft--;
            if (undoLeft <= 0) { endUndo(true); return; }
            bUndo.setText("Rückgängig · " + undoLeft);
            h.postDelayed(this, 1000);
        } };
        h.postDelayed(tick, 1000);
    }

    // Zeit abgelaufen: endgültig – Feld rollt ein und zeigt ab jetzt den nächsten Stopp
    void endUndo(boolean finished) {
        if (tick != null) h.removeCallbacks(tick);
        tick = null;
        if (!undoActive()) return;
        undoK = -1; showRepin = false;
        if (!finished) { showButtons(); return; }
        if (undoLast) { undoLast = false; backToApp(); return; }
        applyNext();
        // nächster Stopp gleich nebenan (gleiches Haus / unter 60 m): Feld bleibt offen und zeigt sofort den neuen Stopp,
        // damit die Knöpfe nie im alten Zustand hängen bleiben
        if (nearDest() && hasCustomer()) { setTexts(); showButtons(); relayout(); return; }
        collapse(true);
        h.postDelayed(() -> { if (!expanded) { setTexts(); showButtons(); relayout(); } }, 320);
    }

    boolean nearDest() {
        android.location.Location l = lastLoc;
        if (l == null || Double.isNaN(dLat) || Double.isNaN(dLng)) return false;
        float[] r = new float[1];
        android.location.Location.distanceBetween(l.getLatitude(), l.getLongitude(), dLat, dLng, r);
        return r[0] <= 60;
    }

    void undo() {
        if (!undoActive() || busy) return;
        int k = undoK;
        busy = true;
        if (tick != null) h.removeCallbacks(tick);
        boolean sent = MainActivity.runJs("JSON.stringify(window.tpBubbleUndo?tpBubbleUndo(" + k + "):{ok:0})", r -> {
            busy = false;
            org.json.JSONObject j = r == null ? null : parse(r);
            undoK = -1; undoLast = false;
            if (j != null && j.optInt("ok") == 1) {
                takeNext(); applyNext();   // die Liefer-App hat den alten Stopp wieder gesetzt
                navTo(j.optString("q", ""));
            }
            setTexts(); showButtons(); relayout();
        });
        if (!sent) { busy = false; undoK = -1; backToApp(); }
    }

    // ---------- Ziel setzen: Standort an der Haustür merken ----------
    void pinNote(String t) {
        pinMsg = true; bPin.setText(t);
        h.postDelayed(() -> { pinMsg = false; showButtons(); }, 2500);
    }

    void setTarget() {
        if (busy || undoActive()) return;
        android.location.Location l = lastLoc;
        if (l == null || System.currentTimeMillis() - l.getTime() > 30000) { pinNote("Kein GPS"); return; }
        if (l.hasAccuracy() && l.getAccuracy() > 25) { pinNote("GPS zu ungenau"); return; }
        final double la = l.getLatitude(), ln = l.getLongitude();
        busy = true;
        boolean sent = MainActivity.runJs(String.format(java.util.Locale.US, "JSON.stringify(window.tpBubbleFix?tpBubbleFix(%.7f,%.7f):{ok:0})", la, ln), r -> {
            busy = false;
            org.json.JSONObject j = r == null ? null : parse(r);
            if (j != null && j.optInt("ok") == 1) {
                cFixed = true; showRepin = false; dLat = la; dLng = ln;
                try { bPin.performHapticFeedback(android.view.HapticFeedbackConstants.VIRTUAL_KEY); } catch (Exception ignored) {}
                pinMsg = true; bPin.setText("✓ Gespeichert");
                h.postDelayed(() -> { pinMsg = false; showButtons(); }, 2500);
            } else pinNote("Fehlgeschlagen");
            showButtons();
        });
        if (!sent) { busy = false; pinNote("App nicht bereit"); }
    }

    @Override
    public void onConfigurationChanged(Configuration c) {
        super.onConfigurationChanged(c);
        if (root != null) { fitPanel(); relayout(); }
    }

    @Override
    public void onDestroy() {
        stopWatch(); stopPulse();
        if (roll != null) roll.cancel();
        h.removeCallbacksAndMessages(null);
        if (root != null) { try { wm.removeView(root); } catch (Exception ignored) {} root = null; }
        super.onDestroy();
    }
}
