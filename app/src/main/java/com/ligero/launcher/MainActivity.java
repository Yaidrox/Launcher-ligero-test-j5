package com.ligero.launcher;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.BroadcastReceiver;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.content.pm.ResolveInfo;
import android.content.res.Resources;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.drawable.Drawable;
import android.net.Uri;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.view.Gravity;
import android.view.MotionEvent;
import android.widget.Toast;
import android.widget.FrameLayout;
import android.widget.GridLayout;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.TextView;

import org.xmlpull.v1.XmlPullParser;
import org.xmlpull.v1.XmlPullParserFactory;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.HashMap;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;

/** Launcher minimo: solo pantalla de inicio, sin nombres, con paquetes de iconos. */
public class MainActivity extends Activity {
    static final int COLS = 4, ROWS = 6;
    static final String PREFS = "cfg", KEY_PACK = "pack", KEY_HIDDEN = "hidden";

    static class App { ComponentName cn; String label; Bitmap icon; }
    static class Pack { String pkg; Resources res; Map<String, String> map = new HashMap<>(); }

    final List<App> apps = new ArrayList<>();
    final List<App> hiddenApps = new ArrayList<>();
    final Handler ui = new Handler(Looper.getMainLooper());
    Pager pager;
    LinearLayout row;
    TextView dots;
    int iconPx, pageW, pageH;
    volatile boolean dirty = true;
    boolean loading = false;
    BroadcastReceiver receiver;

    int dp(int v) { return Math.round(v * getResources().getDisplayMetrics().density); }

    @Override
    protected void onCreate(android.os.Bundle b) {
        super.onCreate(b);
        iconPx = dp(56);

        FrameLayout root = new FrameLayout(this);
        root.setPadding(0, dp(36), 0, dp(40));

        pager = new Pager(this);
        pager.setHorizontalScrollBarEnabled(false);
        pager.setOverScrollMode(HorizontalScrollView.OVER_SCROLL_NEVER);
        row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        pager.addView(row);
        root.addView(pager, new FrameLayout.LayoutParams(-1, -1));

        dots = new TextView(this);
        dots.setTextColor(0xCCFFFFFF);
        dots.setTextSize(10);
        FrameLayout.LayoutParams dlp = new FrameLayout.LayoutParams(-2, -2, Gravity.BOTTOM | Gravity.CENTER_HORIZONTAL);
        root.addView(dots, dlp);
        setContentView(root);

        receiver = new BroadcastReceiver() {
            @Override public void onReceive(Context c, Intent i) { dirty = true; load(); }
        };
        IntentFilter f = new IntentFilter();
        f.addAction(Intent.ACTION_PACKAGE_ADDED);
        f.addAction(Intent.ACTION_PACKAGE_REMOVED);
        f.addAction(Intent.ACTION_PACKAGE_REPLACED);
        f.addDataScheme("package");
        registerReceiver(receiver, f);
    }

    @Override protected void onResume() { super.onResume(); if (dirty) load(); }

    @Override protected void onNewIntent(Intent i) {
        super.onNewIntent(i);
        if (pager != null) pager.smoothScrollTo(0, 0);
    }

    @Override protected void onDestroy() { super.onDestroy(); unregisterReceiver(receiver); }

    @Override public void onBackPressed() { /* es el inicio: no hace nada */ }

    // ---------- carga de apps (hilo aparte) ----------
    void load() {
        if (loading) return;
        loading = true;
        dirty = false;
        new Thread(() -> {
            PackageManager pm = getPackageManager();
            Intent q = new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER);
            List<ResolveInfo> list = pm.queryIntentActivities(q, 0);
            Pack pack = loadPack(pm, getSharedPreferences(PREFS, 0).getString(KEY_PACK, null));
            Set<String> hidden = new HashSet<>(getSharedPreferences(PREFS, 0)
                    .getStringSet(KEY_HIDDEN, new HashSet<String>()));
            List<App> out = new ArrayList<>();
            final List<App> hid = new ArrayList<>();
            for (ResolveInfo ri : list) {
                if (ri.activityInfo.packageName.equals(getPackageName())) continue;
                App a = new App();
                a.cn = new ComponentName(ri.activityInfo.packageName, ri.activityInfo.name);
                a.label = String.valueOf(ri.loadLabel(pm));
                if (hidden.contains(a.cn.flattenToString())) { hid.add(a); continue; }
                Drawable d = null;
                if (pack != null) {
                    String n = pack.map.get(a.cn.flattenToString());
                    if (n != null) {
                        int id = pack.res.getIdentifier(n, "drawable", pack.pkg);
                        if (id != 0) try { d = pack.res.getDrawable(id, null); } catch (Exception ignored) {}
                    }
                }
                if (d == null) d = ri.loadIcon(pm);
                a.icon = toBitmap(d);
                out.add(a);
            }
            Collections.sort(out, new Comparator<App>() {
                @Override public int compare(App x, App y) { return x.label.compareToIgnoreCase(y.label); }
            });
            ui.post(() -> {
                apps.clear();
                apps.addAll(out);
                hiddenApps.clear();
                hiddenApps.addAll(hid);
                loading = false;
                rebuild();
            });
        }).start();
    }

    Bitmap toBitmap(Drawable d) {
        Bitmap bm = Bitmap.createBitmap(iconPx, iconPx, Bitmap.Config.ARGB_8888);
        Canvas c = new Canvas(bm);
        d.setBounds(0, 0, iconPx, iconPx);
        d.draw(c);
        return bm;
    }

    // ---------- paquetes de iconos (appfilter.xml) ----------
    Pack loadPack(PackageManager pm, String pkg) {
        if (pkg == null) return null;
        try {
            Pack p = new Pack();
            p.pkg = pkg;
            p.res = pm.getResourcesForApplication(pkg);
            XmlPullParser x;
            int id = p.res.getIdentifier("appfilter", "xml", pkg);
            if (id != 0) {
                x = p.res.getXml(id);
            } else {
                x = XmlPullParserFactory.newInstance().newPullParser();
                x.setInput(p.res.getAssets().open("appfilter.xml"), "UTF-8");
            }
            int ev;
            while ((ev = x.next()) != XmlPullParser.END_DOCUMENT) {
                if (ev == XmlPullParser.START_TAG && "item".equals(x.getName())) {
                    String c = x.getAttributeValue(null, "component");
                    String d = x.getAttributeValue(null, "drawable");
                    if (c != null && d != null) {
                        int s = c.indexOf('{'), e = c.indexOf('}');
                        if (s >= 0 && e > s) p.map.put(c.substring(s + 1, e), d);
                    }
                }
            }
            return p;
        } catch (Exception e) {
            return null;
        }
    }

    void pickPack() {
        PackageManager pm = getPackageManager();
        final List<String> pkgs = new ArrayList<>();
        List<String> names = new ArrayList<>();
        pkgs.add(null);
        names.add("Predeterminado");
        Set<String> seen = new HashSet<>();
        String[] actions = {"org.adw.launcher.THEMES", "com.novalauncher.THEME", "com.gau.go.launcherex.theme"};
        for (String act : actions) {
            for (ResolveInfo r : pm.queryIntentActivities(new Intent(act), 0)) {
                if (seen.add(r.activityInfo.packageName)) {
                    pkgs.add(r.activityInfo.packageName);
                    names.add(String.valueOf(r.loadLabel(pm)));
                }
            }
        }
        new AlertDialog.Builder(this)
                .setTitle("Paquete de iconos")
                .setItems(names.toArray(new String[0]), (dlg, which) -> {
                    SharedPreferences.Editor ed = getSharedPreferences(PREFS, 0).edit();
                    ed.putString(KEY_PACK, pkgs.get(which));
                    ed.apply();
                    dirty = true;
                    load();
                }).show();
    }

    // ---------- interfaz ----------
    void rebuild() {
        if (pager.getWidth() == 0) { pager.post(this::rebuild); return; }
        pageW = pager.getWidth();
        pageH = pager.getHeight() - dp(28);
        int per = COLS * ROWS;
        int pages = Math.max(1, (apps.size() + per - 1) / per);
        int cw = pageW / COLS, ch = pageH / ROWS;
        row.removeAllViews();
        for (int p = 0; p < pages; p++) {
            GridLayout g = new GridLayout(this);
            g.setColumnCount(COLS);
            g.setRowCount(ROWS);
            g.setOnLongClickListener(v -> { bgMenu(); return true; });
            for (int i = p * per; i < Math.min(apps.size(), (p + 1) * per); i++) {
                final App a = apps.get(i);
                ImageView iv = new ImageView(this);
                iv.setScaleType(ImageView.ScaleType.CENTER);
                iv.setImageBitmap(a.icon);
                iv.setContentDescription(a.label);
                iv.setOnClickListener(v -> launch(a));
                iv.setOnLongClickListener(v -> { appMenu(a); return true; });
                GridLayout.LayoutParams lp = new GridLayout.LayoutParams();
                lp.width = cw;
                lp.height = ch;
                g.addView(iv, lp);
            }
            row.addView(g, new LinearLayout.LayoutParams(pageW, pageH));
        }
        pager.scrollTo(Math.min(pager.getScrollX(), (pages - 1) * pageW), 0);
        pager.updateDots();
    }

    void setHidden(App a, boolean hide) {
        SharedPreferences sp = getSharedPreferences(PREFS, 0);
        Set<String> set = new HashSet<>(sp.getStringSet(KEY_HIDDEN, new HashSet<String>()));
        if (hide) set.add(a.cn.flattenToString()); else set.remove(a.cn.flattenToString());
        sp.edit().putStringSet(KEY_HIDDEN, set).apply();
        dirty = true;
        load();
    }

    void appMenu(final App a) {
        new AlertDialog.Builder(this)
                .setItems(new String[]{"Ocultar", "Info de la app"}, (d, w) -> {
                    if (w == 0) setHidden(a, true); else appInfo(a);
                }).show();
    }

    void bgMenu() {
        new AlertDialog.Builder(this)
                .setItems(new String[]{"Paquete de iconos", "Apps ocultas"}, (d, w) -> {
                    if (w == 0) pickPack(); else showHidden();
                }).show();
    }

    void showHidden() {
        if (hiddenApps.isEmpty()) {
            Toast.makeText(this, "No hay apps ocultas", Toast.LENGTH_SHORT).show();
            return;
        }
        final List<App> snap = new ArrayList<>(hiddenApps);
        String[] names = new String[snap.size()];
        for (int i = 0; i < names.length; i++) names[i] = snap.get(i).label;
        new AlertDialog.Builder(this)
                .setTitle("Toca una app para mostrarla")
                .setItems(names, (d, w) -> setHidden(snap.get(w), false))
                .show();
    }

    void launch(App a) {
        try {
            startActivity(new Intent(Intent.ACTION_MAIN).addCategory(Intent.CATEGORY_LAUNCHER)
                    .setComponent(a.cn)
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED));
        } catch (Exception ignored) {}
    }

    void appInfo(App a) {
        try {
            startActivity(new Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS,
                    Uri.parse("package:" + a.cn.getPackageName())));
        } catch (Exception ignored) {}
    }

    /** Paginas con "snap" estilo iPhone, sin dependencias. */
    class Pager extends HorizontalScrollView {
        int start;
        Pager(Context c) { super(c); }

        int page() { return pageW == 0 ? 0 : Math.round(getScrollX() / (float) pageW); }

        @Override public boolean dispatchTouchEvent(MotionEvent e) {
            int a = e.getActionMasked();
            if (a == MotionEvent.ACTION_DOWN) start = page();
            boolean r = super.dispatchTouchEvent(e);
            if (a == MotionEvent.ACTION_UP || a == MotionEvent.ACTION_CANCEL) snap();
            return r;
        }

        @Override public void fling(int velocityX) { /* el snap lo resuelve */ }

        void snap() {
            if (pageW == 0) return;
            int d = getScrollX() - start * pageW;
            int t = start;
            if (d > pageW / 6) t++; else if (d < -pageW / 6) t--;
            t = Math.max(0, Math.min(row.getChildCount() - 1, t));
            smoothScrollTo(t * pageW, 0);
        }

        void updateDots() {
            int n = row.getChildCount(), cur = page();
            if (n <= 1) { dots.setText(""); return; }
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < n; i++) sb.append(i == cur ? "\u25CF" : "\u25CB").append(' ');
            String s = sb.toString().trim();
            if (!s.contentEquals(dots.getText())) dots.setText(s);
        }

        @Override protected void onScrollChanged(int l, int t, int ol, int ot) {
            super.onScrollChanged(l, t, ol, ot);
            updateDots();
        }
    }
}
