package com.caleb.mimusica;

import android.app.Activity;
import android.content.Context;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.LinearGradient;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.view.ViewOutlineProvider;
import android.widget.HorizontalScrollView;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.text.SimpleDateFormat;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.Date;
import java.util.HashMap;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Map;
import java.util.TimeZone;

/** Pantalla de estadísticas: tarjetas con gráficas de tu historial de escucha (por día, hora, artista, género, calidad…). */
final class StatsUi {
    private static final int CARD = 0xFF1A1B20, CHIP = 0xFF26272D, TXT = 0xFFFFFFFF, MUT = 0xFF9A9CA5, EMPTY = 0xFF2A2B31;
    private static final int[] PAL = {0xFFD2A47F, 0xFF8FB8DE, 0xFFB39DDB, 0xFF81C995, 0xFFE57373, 0xFFFFD54F, 0xFF6B6E78};
    private static final String[] RANGES = {"Semana", "Mes", "3 meses", "6 meses", "Año", "Todo"};
    private static final int[] RDAYS = {7, 30, 90, 180, 365, 0};

    private final Activity a;
    private final int acc;
    private final HashMap<Long, Track> lib = new HashMap<>();
    private final long libMs;
    private final int nAlbums, nArtists, nTracks;
    private final ArrayList<Stats.Rec> hist;
    private final ScrollView scroll;
    private final LinearLayout root, body;
    private final LinearLayout[] pills = new LinearLayout[0];
    private final TextView[] rangeTv = new TextView[RANGES.length];
    private int range = 5;

    StatsUi(Activity a, int acc, ArrayList<Track> tracks, int nAlbums, int nArtists) {
        this.a = a;
        this.acc = acc;
        long ms = 0;
        for (Track t : tracks) {
            lib.put(t.id, t);
            ms += t.duration;
        }
        this.libMs = ms;
        this.nTracks = tracks.size();
        this.nAlbums = nAlbums;
        this.nArtists = nArtists;
        this.hist = Stats.history(a);

        scroll = new ScrollView(a);
        scroll.setVerticalScrollBarEnabled(false);
        root = new LinearLayout(a);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setPadding(dp(14), dp(6), dp(14), dp(40));
        scroll.addView(root);

        // ---- Tu biblioteca
        LinearLayout c = card("Estadísticas", "Información de tu biblioteca");
        Flow f = new Flow(a, dp(8), dp(8));
        f.addView(chip(String.valueOf(nTracks), "Canciones"));
        f.addView(chip(String.valueOf(nAlbums), "Álbumes"));
        f.addView(chip(String.valueOf(nArtists), "Artistas"));
        f.addView(chip(dur(libMs), "Duración total"));
        f.addView(chip(dur(Stats.total(a)), "Tiempo total de escucha"));
        c.addView(f, lpTop(12));
        root.addView(c);

        // ---- Charts
        TextView ch = text("Gráficas", 20, TXT, true);
        ch.setPadding(dp(6), dp(10), 0, dp(8));
        root.addView(ch);
        HorizontalScrollView hs = new HorizontalScrollView(a);
        hs.setHorizontalScrollBarEnabled(false);
        LinearLayout rr = new LinearLayout(a);
        for (int i = 0; i < RANGES.length; i++) {
            final int ri = i;
            TextView t = text(RANGES[i], 14, TXT, true);
            t.setPadding(dp(16), dp(9), dp(16), dp(9));
            t.setOnClickListener(v -> {
                range = ri;
                paintRange();
                refresh();
            });
            rangeTv[i] = t;
            LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(-2, -2);
            lp.rightMargin = dp(8);
            rr.addView(t, lp);
        }
        hs.addView(rr);
        root.addView(hs);
        body = new LinearLayout(a);
        body.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams bp = new LinearLayout.LayoutParams(-1, -2);
        bp.topMargin = dp(10);
        root.addView(body, bp);
        paintRange();
        refresh();
    }

    View view() { return scroll; }

    private void paintRange() {
        for (int i = 0; i < rangeTv.length; i++) {
            boolean on = i == range;
            rangeTv[i].setBackground(round(on ? blend(CHIP, acc, 0.45f) : CHIP, 14));
            rangeTv[i].setTextColor(on ? TXT : 0xFFD0D1D6);
        }
    }

    /* ====================== Datos del rango ====================== */

    private void refresh() {
        body.removeAllViews();
        long now = System.currentTimeMillis();
        long today = Stats.dayOf(now);
        long firstAll = today;
        for (Stats.Rec r : hist) firstAll = Math.min(firstAll, r.day);
        long start = range == 5 ? firstAll : today - RDAYS[range] + 1;
        if (start > today) start = today;
        final int nDays = (int) (today - start + 1);
        final long st = start;

        ArrayList<Stats.Rec> rs = new ArrayList<>();
        for (Stats.Rec r : hist) if (r.day >= st) rs.add(r);
        if (rs.isEmpty()) {
            LinearLayout c = card("Sin datos en este periodo", "Las gráficas se llenan con lo que escuchas desde esta versión. Escucha música un rato (cada canción cuenta a los 30 s) y vuelve aquí.");
            body.addView(c);
            return;
        }

        int[] perDay = new int[nDays];
        HashMap<Long, Integer> byId = new HashMap<>();
        HashMap<String, Integer> byArtist = new HashMap<>(), byAlbum = new HashMap<>(), byGenre = new HashMap<>();
        int[] hours = new int[24], dows = new int[7];
        int[][] grid = new int[7][24];
        long firstTs = Long.MAX_VALUE, lastTs = 0;
        int[] kb = new int[5];
        int lossless = 0;
        TimeZone tz = TimeZone.getDefault();
        for (Stats.Rec r : rs) {
            perDay[(int) (r.day - st)]++;
            inc(byId, r.id);
            inc(byArtist, r.artist);
            if (!r.album.isEmpty()) inc(byAlbum, r.album);
            inc(byGenre, r.genre.isEmpty() ? "Género desconocido" : r.genre);
            long local = r.ts + tz.getOffset(r.ts);
            int hr = (int) ((local / 3600000L) % 24);
            int dw = (int) ((r.day + 4) % 7);
            hours[hr]++;
            dows[dw]++;
            grid[dw][hr]++;
            firstTs = Math.min(firstTs, r.ts);
            lastTs = Math.max(lastTs, r.ts);
            kb[r.kbps <= 0 ? 0 : r.kbps < 128 ? 1 : r.kbps < 256 ? 2 : r.kbps < 320 ? 3 : 4]++;
            if (r.lossless) lossless++;
        }
        int plays = rs.size();
        int activeDays = 0, streak = 0, longest = 0, bestDay = 0;
        for (int i = 0; i < nDays; i++) {
            if (perDay[i] > 0) {
                activeDays++;
                streak++;
                longest = Math.max(longest, streak);
                if (perDay[i] > perDay[bestDay]) bestDay = i;
            } else {
                streak = 0;
            }
        }
        long timeMs;
        if (range == 5) {
            timeMs = Stats.total(a);
        } else {
            timeMs = 0;
            for (int i = 0; i < nDays; i++) timeMs += Stats.dayMs(a, st + i);
        }

        // ---- Resumen del periodo
        Flow sum = new Flow(a, dp(8), dp(8));
        sum.addView(chip(String.valueOf(plays), "Escuchas"));
        sum.addView(chip(dur(timeMs), "Tiempo escuchado"));
        sum.addView(chip(String.valueOf(byId.size()), "Canciones"));
        sum.addView(chip(String.valueOf(byArtist.size()), "Artistas"));
        sum.addView(chip(activeDays + " / " + nDays, "Días"));
        sum.addView(chip(longest + (longest == 1 ? " día" : " días"), "Racha"));
        body.addView(sum, lpGap(0, 12));

        // ---- Escuchas por día
        LinearLayout c1 = card("Escuchas", dayStr(st) + "  →  " + dayStr(today));
        int step = nDays > 100 ? 7 : 1;
        int np = (nDays + step - 1) / step;
        float[] ys = new float[np];
        for (int i = 0; i < nDays; i++) ys[i / step] += perDay[i];
        c1.addView(new LineChart(a, ys, dayStr(st), dayStr(today), acc), lpTopH(10, 190));
        body.addView(c1, lpGap(0, 12));

        // ---- Calendario de días
        LinearLayout c2 = card("Días", "Racha más larga: " + longest + (longest == 1 ? " día" : " días")
                + "  •  Día de más escucha: " + dayStr(st + bestDay) + " (" + perDay[bestDay] + ")");
        int mx = 0;
        for (int v : perDay) mx = Math.max(mx, v);
        c2.addView(new CalView(a, st, today, perDay, mx, acc), lpTopH(10, 7 * 22 + 26));
        body.addView(c2, lpGap(0, 12));

        // ---- Reloj de escucha
        LinearLayout c3 = card("Reloj de escucha", "Cuándo escuchas más");
        LinearLayout row = new LinearLayout(a);
        row.setGravity(Gravity.CENTER_VERTICAL);
        int topH = 0;
        for (int i = 1; i < 24; i++) if (hours[i] > hours[topH]) topH = i;
        row.addView(new ClockView(a, hours, topH, acc), new LinearLayout.LayoutParams(0, dp(200), 1.1f));
        row.addView(new DowBars(a, dows, acc), new LinearLayout.LayoutParams(0, dp(170), 1f));
        c3.addView(row, lpTop(10));
        c3.addView(new HeatGrid(a, grid, acc), lpTopH(14, 7 * 20 + 24));
        body.addView(c3, lpGap(0, 12));

        // ---- Hábitos
        LinearLayout c4 = card("Hábitos", null);
        Flow hf = new Flow(a, dp(8), dp(8));
        int repeats = plays - byId.size();
        int once = 0, ten = 0, inLib = 0;
        for (Map.Entry<Long, Integer> e : byId.entrySet()) {
            if (e.getValue() == 1) once++;
            if (e.getValue() >= 10) ten++;
            if (lib.containsKey(e.getKey())) inLib++;
        }
        hf.addView(chip(Math.round(100f * repeats / plays) + "%", "Tasa de repetición"));
        hf.addView(chip(once + " canciones", "con 1 sola escucha"));
        hf.addView(chip(ten + " canciones", "con 10 o más"));
        hf.addView(chip((nTracks == 0 ? 0 : Math.round(100f * inLib / nTracks)) + "%", "Alcance de biblioteca"));
        hf.addView(chip(String.valueOf(Math.max(0, nTracks - inLib)), "sin escuchar"));
        hf.addView(chip(clockStr(firstTs), "Primera escucha"));
        hf.addView(chip(clockStr(lastTs), "Última escucha"));
        c4.addView(hf, lpTop(12));
        body.addView(c4, lpGap(0, 12));

        // ---- Descubrimientos (primera vez que oíste algo, en todo el historial)
        HashMap<Long, Stats.Rec> firstId = new HashMap<>();
        HashMap<String, Long> firstArt = new HashMap<>();
        for (Stats.Rec r : hist) {
            Stats.Rec o = firstId.get(r.id);
            if (o == null || r.ts < o.ts) firstId.put(r.id, r);
            Long fa = firstArt.get(r.artist);
            if (fa == null || r.ts < fa) firstArt.put(r.artist, r.ts);
        }
        ArrayList<Stats.Rec> disc = new ArrayList<>();
        for (Stats.Rec r : firstId.values()) if (r.day >= st) disc.add(r);
        Collections.sort(disc, new Comparator<Stats.Rec>() {
            @Override
            public int compare(Stats.Rec x, Stats.Rec y) { return Long.compare(y.ts, x.ts); }
        });
        ArrayList<String> discArt = new ArrayList<>();
        for (Map.Entry<String, Long> e : firstArt.entrySet()) if (Stats.dayOf(e.getValue()) >= st) discArt.add(e.getKey());
        LinearLayout c5 = card("Descubrimientos", "Primera escucha  •  " + dayStr(st) + "  →  " + dayStr(today));
        Flow df = new Flow(a, dp(8), dp(8));
        df.addView(chip(String.valueOf(disc.size()), "Canciones"));
        df.addView(chip(String.valueOf(discArt.size()), "Artistas"));
        c5.addView(df, lpTop(12));
        for (int i = 0; i < Math.min(5, disc.size()); i++) {
            Stats.Rec r = disc.get(i);
            Integer n = byId.get(r.id);
            c5.addView(songRow(-1, r, n == null ? 1 : n, dayStr(r.day) + " " + yearOf(r.day)), lpTop(10));
        }
        if (!discArt.isEmpty()) {
            TextView tt = text("Artistas descubiertos", 14, TXT, true);
            c5.addView(tt, lpTop(16));
            Flow af = new Flow(a, dp(8), dp(8));
            for (int i = 0; i < Math.min(8, discArt.size()); i++) {
                Integer n = byArtist.get(discArt.get(i));
                af.addView(chip(discArt.get(i), n == null ? "" : String.valueOf(n)));
            }
            c5.addView(af, lpTop(8));
        }
        body.addView(c5, lpGap(0, 12));

        // ---- Canciones más escuchadas
        ArrayList<Map.Entry<Long, Integer>> top = sorted(byId);
        LinearLayout c6 = card("Canciones más escuchadas", null);
        HashMap<Long, Stats.Rec> lastRec = new HashMap<>();
        for (Stats.Rec r : rs) lastRec.put(r.id, r);
        for (int i = 0; i < Math.min(10, top.size()); i++) {
            Map.Entry<Long, Integer> e = top.get(i);
            c6.addView(songRow(i + 1, lastRec.get(e.getKey()), e.getValue(), null), lpTop(10));
        }
        body.addView(c6, lpGap(0, 12));

        // ---- Lo más escuchado
        LinearLayout c7 = card("Lo más escuchado", null);
        c7.addView(topLine("Artista", best(byArtist)), lpTop(14));
        c7.addView(topLine("Álbum", best(byAlbum)), lpTop(12));
        c7.addView(topLine("Género", best(byGenre)), lpTop(12));
        body.addView(c7, lpGap(0, 12));

        // ---- Artistas
        ArrayList<Map.Entry<String, Integer>> ta = sortedS(byArtist);
        LinearLayout c8 = card("Artistas más escuchados", null);
        int amax = ta.get(0).getValue();
        for (int i = 0; i < Math.min(8, ta.size()); i++) {
            Map.Entry<String, Integer> e = ta.get(i);
            LinearLayout r = new LinearLayout(a);
            r.setGravity(Gravity.CENTER_VERTICAL);
            TextView rk = text(String.valueOf(i + 1), 13, MUT, false);
            r.addView(rk, new LinearLayout.LayoutParams(dp(22), -2));
            TextView nm = text(e.getKey(), 14, TXT, false);
            nm.setSingleLine(true);
            nm.setEllipsize(android.text.TextUtils.TruncateAt.END);
            r.addView(nm, new LinearLayout.LayoutParams(dp(104), -2));
            r.addView(new BarView(a, (float) e.getValue() / amax, acc), new LinearLayout.LayoutParams(0, dp(14), 1f));
            TextView ct = text(String.valueOf(e.getValue()), 14, TXT, true);
            ct.setGravity(Gravity.END);
            r.addView(ct, new LinearLayout.LayoutParams(dp(36), -2));
            c8.addView(r, lpTop(12));
        }
        body.addView(c8, lpGap(0, 12));

        // ---- Géneros
        ArrayList<Map.Entry<String, Integer>> tg = sortedS(byGenre);
        ArrayList<String> gl = new ArrayList<>();
        ArrayList<Integer> gv = new ArrayList<>();
        int other = 0;
        for (int i = 0; i < tg.size(); i++) {
            if (i < 5) {
                gl.add(tg.get(i).getKey());
                gv.add(tg.get(i).getValue());
            } else {
                other += tg.get(i).getValue();
            }
        }
        if (other > 0) {
            gl.add("Otros");
            gv.add(other);
        }
        body.addView(donutCard("Géneros", byGenre.size() + (byGenre.size() == 1 ? " género" : " géneros"), "Escuchas", plays, gl, gv), lpGap(0, 12));

        // ---- Audio
        String[] kn = {"Desconocida", "Menos de 128 kbps", "128 – 255 kbps", "256 – 319 kbps", "320 kbps o más"};
        ArrayList<String> kl = new ArrayList<>();
        ArrayList<Integer> kv = new ArrayList<>();
        for (int i = 0; i < 5; i++) {
            if (kb[i] > 0) {
                kl.add(kn[i]);
                kv.add(kb[i]);
            }
        }
        LinearLayout c10 = donutCard("Audio", "Sin pérdida: " + Math.round(100f * lossless / plays) + "%", "Calidad", plays, kl, kv);
        Flow qf = new Flow(a, dp(8), dp(8));
        qf.addView(chip(String.valueOf(lossless), "Sin pérdida"));
        qf.addView(chip(String.valueOf(plays - lossless), "Otros"));
        c10.addView(qf, lpTop(14));
        body.addView(c10, lpGap(0, 12));

        // ---- Tiempo total
        LinearLayout c11 = card("Tiempo escuchado", "Duración total de tu biblioteca: " + dur(libMs));
        float frac = libMs <= 0 ? 0 : Math.min(1f, (float) timeMs / libMs);
        c11.addView(new GaugeView(a, frac, dur(timeMs), String.format(Locale.US, "%.1f%%", frac * 100f), acc), lpTopH(10, 190));
        body.addView(c11, lpGap(0, 12));
    }

    /* ====================== Piezas de interfaz ====================== */

    private LinearLayout donutCard(String title, String sub, String center, int total, ArrayList<String> labels, ArrayList<Integer> vals) {
        LinearLayout c = card(title, sub);
        LinearLayout row = new LinearLayout(a);
        row.setGravity(Gravity.CENTER_VERTICAL);
        float[] v = new float[vals.size()];
        int[] cols = new int[vals.size()];
        for (int i = 0; i < v.length; i++) {
            v[i] = vals.get(i);
            cols[i] = PAL[i % PAL.length];
        }
        row.addView(new DonutView(a, v, cols, String.valueOf(total), center), new LinearLayout.LayoutParams(dp(150), dp(150)));
        LinearLayout lg = new LinearLayout(a);
        lg.setOrientation(LinearLayout.VERTICAL);
        lg.setPadding(dp(16), 0, 0, 0);
        for (int i = 0; i < v.length; i++) {
            LinearLayout l = new LinearLayout(a);
            l.setGravity(Gravity.CENTER_VERTICAL);
            View dot = new View(a);
            dot.setBackground(round(cols[i], 6));
            l.addView(dot, new LinearLayout.LayoutParams(dp(10), dp(10)));
            TextView nm = text(labels.get(i), 13, TXT, false);
            nm.setSingleLine(true);
            nm.setEllipsize(android.text.TextUtils.TruncateAt.END);
            nm.setPadding(dp(8), 0, dp(6), 0);
            l.addView(nm, new LinearLayout.LayoutParams(0, -2, 1f));
            TextView pc = text(String.format(Locale.US, "%.1f%%", 100f * v[i] / Math.max(1, total)), 13, MUT, false);
            l.addView(pc);
            lg.addView(l, lpTop(i == 0 ? 0 : 8));
        }
        row.addView(lg, new LinearLayout.LayoutParams(0, -2, 1f));
        c.addView(row, lpTop(12));
        return c;
    }

    private View topLine(String label, Map.Entry<String, Integer> e) {
        LinearLayout r = new LinearLayout(a);
        r.setGravity(Gravity.CENTER_VERTICAL);
        r.addView(text(label, 13, MUT, false), new LinearLayout.LayoutParams(dp(68), -2));
        TextView nm = text(e == null ? "—" : e.getKey(), 15, TXT, true);
        nm.setSingleLine(true);
        nm.setEllipsize(android.text.TextUtils.TruncateAt.END);
        r.addView(nm, new LinearLayout.LayoutParams(0, -2, 1f));
        r.addView(text(e == null ? "" : String.valueOf(e.getValue()), 15, TXT, true));
        return r;
    }

    private View songRow(int rank, Stats.Rec r, int n, String right) {
        LinearLayout row = new LinearLayout(a);
        row.setGravity(Gravity.CENTER_VERTICAL);
        if (rank > 0) {
            TextView rk = text(String.valueOf(rank), 13, MUT, false);
            row.addView(rk, new LinearLayout.LayoutParams(dp(22), -2));
        }
        ImageView iv = new ImageView(a);
        iv.setScaleType(ImageView.ScaleType.CENTER_CROP);
        iv.setBackground(round(0xFF121317, 10));
        iv.setOutlineProvider(ViewOutlineProvider.BACKGROUND);
        iv.setClipToOutline(true);
        Track t = lib.get(r.id);
        if (t != null) Art.bind(a, iv, t, 128);
        row.addView(iv, new LinearLayout.LayoutParams(dp(46), dp(46)));
        LinearLayout tx = new LinearLayout(a);
        tx.setOrientation(LinearLayout.VERTICAL);
        tx.setPadding(dp(12), 0, dp(8), 0);
        TextView a1 = text(r.title, 15, TXT, true);
        a1.setSingleLine(true);
        a1.setEllipsize(android.text.TextUtils.TruncateAt.END);
        TextView a2 = text(r.artist, 13, MUT, false);
        a2.setSingleLine(true);
        a2.setEllipsize(android.text.TextUtils.TruncateAt.END);
        tx.addView(a1);
        tx.addView(a2);
        row.addView(tx, new LinearLayout.LayoutParams(0, -2, 1f));
        LinearLayout rt = new LinearLayout(a);
        rt.setOrientation(LinearLayout.VERTICAL);
        rt.setGravity(Gravity.END);
        rt.addView(text(String.valueOf(n), 15, TXT, true));
        if (right != null) rt.addView(text(right, 11, MUT, false));
        row.addView(rt);
        return row;
    }

    private LinearLayout card(String title, String sub) {
        LinearLayout c = new LinearLayout(a);
        c.setOrientation(LinearLayout.VERTICAL);
        c.setBackground(round(CARD, 24));
        c.setPadding(dp(18), dp(16), dp(18), dp(18));
        c.addView(text(title, 18, TXT, true));
        if (sub != null) {
            TextView s = text(sub, 13, MUT, false);
            s.setPadding(0, dp(2), 0, 0);
            c.addView(s);
        }
        return c;
    }

    private View chip(String value, String label) {
        LinearLayout c = new LinearLayout(a);
        c.setGravity(Gravity.CENTER_VERTICAL);
        c.setBackground(round(CHIP, 14));
        c.setPadding(dp(12), dp(8), dp(12), dp(8));
        c.addView(text(value, 14, TXT, true));
        if (!label.isEmpty()) {
            TextView l = text(label, 12, MUT, false);
            l.setPadding(dp(6), 0, 0, 0);
            c.addView(l);
        }
        return c;
    }

    private TextView text(String s, float sp, int color, boolean bold) {
        TextView t = new TextView(a);
        t.setText(s);
        t.setTextSize(TypedValue.COMPLEX_UNIT_SP, sp);
        t.setTextColor(color);
        Typeface cf = Fonts.custom();
        if (cf != null) t.setTypeface(bold ? Fonts.boldFace() : cf);
        else if (bold) t.setTypeface(null, Typeface.BOLD);
        return t;
    }

    private GradientDrawable round(int color, float rDp) {
        GradientDrawable g = new GradientDrawable();
        g.setColor(color);
        g.setCornerRadius(dp(rDp));
        return g;
    }

    private int dp(float v) { return Math.round(v * a.getResources().getDisplayMetrics().density); }

    private LinearLayout.LayoutParams lpTop(int top) {
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(-1, -2);
        p.topMargin = dp(top);
        return p;
    }

    private LinearLayout.LayoutParams lpTopH(int top, int h) {
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(-1, dp(h));
        p.topMargin = dp(top);
        return p;
    }

    private LinearLayout.LayoutParams lpGap(int top, int bottom) {
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(-1, -2);
        p.topMargin = dp(top);
        p.bottomMargin = dp(bottom);
        return p;
    }

    /* ====================== Utilidades de datos ====================== */

    private static <K> void inc(HashMap<K, Integer> m, K k) {
        Integer v = m.get(k);
        m.put(k, v == null ? 1 : v + 1);
    }

    private static ArrayList<Map.Entry<Long, Integer>> sorted(HashMap<Long, Integer> m) {
        ArrayList<Map.Entry<Long, Integer>> l = new ArrayList<>(m.entrySet());
        Collections.sort(l, new Comparator<Map.Entry<Long, Integer>>() {
            @Override
            public int compare(Map.Entry<Long, Integer> x, Map.Entry<Long, Integer> y) { return y.getValue() - x.getValue(); }
        });
        return l;
    }

    private static ArrayList<Map.Entry<String, Integer>> sortedS(HashMap<String, Integer> m) {
        ArrayList<Map.Entry<String, Integer>> l = new ArrayList<>(m.entrySet());
        Collections.sort(l, new Comparator<Map.Entry<String, Integer>>() {
            @Override
            public int compare(Map.Entry<String, Integer> x, Map.Entry<String, Integer> y) { return y.getValue() - x.getValue(); }
        });
        return l;
    }

    private static Map.Entry<String, Integer> best(HashMap<String, Integer> m) {
        Map.Entry<String, Integer> b = null;
        for (Map.Entry<String, Integer> e : m.entrySet()) if (b == null || e.getValue() > b.getValue()) b = e;
        return b;
    }

    private static String dur(long ms) {
        long min = ms / 60000;
        if (min < 1) return (ms / 1000) + " s";
        if (min < 60) return min + " min";
        return (min / 60) + " h " + (min % 60) + " min";
    }

    private static String dayStr(long day) {
        SimpleDateFormat f = new SimpleDateFormat("d MMM", new Locale("es"));
        f.setTimeZone(TimeZone.getTimeZone("UTC"));
        return f.format(new Date(day * 86400000L));
    }

    private static String yearOf(long day) {
        SimpleDateFormat f = new SimpleDateFormat("yyyy", Locale.US);
        f.setTimeZone(TimeZone.getTimeZone("UTC"));
        return f.format(new Date(day * 86400000L));
    }

    private static String clockStr(long ts) {
        return new SimpleDateFormat("hh:mm a", Locale.US).format(new Date(ts));
    }

    private static int blend(int a, int b, float t) {
        return Color.argb(255,
                Math.round(Color.red(a) + (Color.red(b) - Color.red(a)) * t),
                Math.round(Color.green(a) + (Color.green(b) - Color.green(a)) * t),
                Math.round(Color.blue(a) + (Color.blue(b) - Color.blue(a)) * t));
    }

    private static float dens(View v) { return v.getResources().getDisplayMetrics().density; }

    /* ====================== Vistas dibujadas ====================== */

    /** Reparte los hijos en líneas y salta a la siguiente cuando no caben. */
    static final class Flow extends ViewGroup {
        final int hg, vg;

        Flow(Context c, int hg, int vg) {
            super(c);
            this.hg = hg;
            this.vg = vg;
        }

        @Override
        protected void onMeasure(int wSpec, int hSpec) {
            int w = MeasureSpec.getSize(wSpec);
            int x = 0, y = 0, lh = 0;
            for (int i = 0; i < getChildCount(); i++) {
                View c = getChildAt(i);
                c.measure(MeasureSpec.makeMeasureSpec(w, MeasureSpec.AT_MOST), MeasureSpec.UNSPECIFIED);
                int cw = c.getMeasuredWidth(), ch = c.getMeasuredHeight();
                if (x > 0 && x + cw > w) {
                    x = 0;
                    y += lh + vg;
                    lh = 0;
                }
                x += cw + hg;
                lh = Math.max(lh, ch);
            }
            setMeasuredDimension(w, y + lh);
        }

        @Override
        protected void onLayout(boolean ch, int l, int t, int r, int b) {
            int w = r - l, x = 0, y = 0, lh = 0;
            for (int i = 0; i < getChildCount(); i++) {
                View c = getChildAt(i);
                int cw = c.getMeasuredWidth(), chh = c.getMeasuredHeight();
                if (x > 0 && x + cw > w) {
                    x = 0;
                    y += lh + vg;
                    lh = 0;
                }
                c.layout(x, y, x + cw, y + chh);
                x += cw + hg;
                lh = Math.max(lh, chh);
            }
        }
    }

    static final class BarView extends View {
        final float f;
        final int col;
        final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);

        BarView(Context c, float f, int col) {
            super(c);
            this.f = f;
            this.col = col;
        }

        @Override
        protected void onDraw(Canvas cv) {
            float h = getHeight(), w = getWidth();
            p.setColor(0xFF2A2B31);
            cv.drawRoundRect(new RectF(0, 0, w, h), h / 2, h / 2, p);
            p.setColor(blend(0xFF2A2B31, col, 0.75f));
            cv.drawRoundRect(new RectF(0, 0, Math.max(h, w * f), h), h / 2, h / 2, p);
        }
    }

    static final class LineChart extends View {
        final float[] ys;
        final String x0, x1;
        final int col;
        final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);

        LineChart(Context c, float[] ys, String x0, String x1, int col) {
            super(c);
            this.ys = ys;
            this.x0 = x0;
            this.x1 = x1;
            this.col = col;
        }

        @Override
        protected void onDraw(Canvas cv) {
            float d = dens(this), w = getWidth(), h = getHeight();
            float l = 26 * d, r = w - 6 * d, t = 8 * d, b = h - 22 * d;
            float mx = 1;
            for (float y : ys) mx = Math.max(mx, y);
            p.setTextSize(11 * d);
            p.setColor(MUT);
            p.setStyle(Paint.Style.FILL);
            p.setTextAlign(Paint.Align.LEFT);
            cv.drawText(String.valueOf((int) mx), 0, t + 8 * d, p);
            cv.drawText("0", 0, b + 4 * d, p);
            p.setColor(0x22FFFFFF);
            p.setStrokeWidth(1 * d);
            cv.drawLine(l, t, r, t, p);
            cv.drawLine(l, b, r, b, p);
            p.setColor(MUT);
            p.setTextAlign(Paint.Align.LEFT);
            cv.drawText(x0, l, h - 4 * d, p);
            p.setTextAlign(Paint.Align.RIGHT);
            cv.drawText(x1, r, h - 4 * d, p);
            int n = ys.length;
            float[] px = new float[n], py = new float[n];
            for (int i = 0; i < n; i++) {
                px[i] = n == 1 ? (l + r) / 2 : l + (r - l) * i / (n - 1);
                py[i] = b - (b - t) * ys[i] / mx;
            }
            if (n > 1) {
                Path line = new Path(), fill = new Path();
                line.moveTo(px[0], py[0]);
                fill.moveTo(px[0], b);
                fill.lineTo(px[0], py[0]);
                for (int i = 1; i < n; i++) {
                    float cx = (px[i - 1] + px[i]) / 2;
                    line.cubicTo(cx, py[i - 1], cx, py[i], px[i], py[i]);
                    fill.cubicTo(cx, py[i - 1], cx, py[i], px[i], py[i]);
                }
                fill.lineTo(px[n - 1], b);
                fill.close();
                p.setStyle(Paint.Style.FILL);
                p.setShader(new LinearGradient(0, t, 0, b, (col & 0x00FFFFFF) | 0x66000000, (col & 0x00FFFFFF), Shader.TileMode.CLAMP));
                cv.drawPath(fill, p);
                p.setShader(null);
                p.setStyle(Paint.Style.STROKE);
                p.setStrokeWidth(2.5f * d);
                p.setStrokeCap(Paint.Cap.ROUND);
                p.setColor(col);
                cv.drawPath(line, p);
            }
            p.setStyle(Paint.Style.FILL);
            p.setColor(col);
            if (n <= 40) for (int i = 0; i < n; i++) cv.drawCircle(px[i], py[i], 3.5f * d, p);
        }
    }

    /** Calendario tipo "contribuciones": una columna por semana, una fila por día de la semana. */
    static final class CalView extends View {
        final long start, today;
        final int[] per;
        final int mx, col;
        final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);

        CalView(Context c, long start, long today, int[] per, int mx, int col) {
            super(c);
            this.start = start;
            this.today = today;
            this.per = per;
            this.mx = mx;
            this.col = col;
        }

        @Override
        protected void onDraw(Canvas cv) {
            float d = dens(this), w = getWidth();
            float lab = 16 * d, top = 18 * d, gap = 3 * d;
            float cell = 22 * d;
            long gridStart = start - ((start + 4) % 7);          // domingo de la primera semana
            int weeks = (int) ((today - gridStart) / 7) + 1;
            float minCell = 11 * d;
            int fit = (int) ((w - lab) / (minCell + gap));
            int shown = Math.min(weeks, Math.max(1, fit));
            cell = Math.min(22 * d, (w - lab) / shown - gap);
            long firstWeek = gridStart + (long) (weeks - shown) * 7;
            String[] dl = {"D", "L", "M", "X", "J", "V", "S"};
            p.setTextSize(10 * d);
            p.setStyle(Paint.Style.FILL);
            p.setColor(MUT);
            p.setTextAlign(Paint.Align.LEFT);
            for (int r = 0; r < 7; r++) cv.drawText(dl[r], 0, top + r * (cell + gap) + cell * 0.72f, p);
            String lastMonth = "";
            SimpleDateFormat mf = new SimpleDateFormat("MMM", new Locale("es"));
            mf.setTimeZone(TimeZone.getTimeZone("UTC"));
            for (int wk = 0; wk < shown; wk++) {
                float x = lab + wk * (cell + gap);
                String m = mf.format(new Date((firstWeek + wk * 7L + 3) * 86400000L));
                if (!m.equals(lastMonth)) {
                    p.setColor(MUT);
                    cv.drawText(m, x, 11 * d, p);
                    lastMonth = m;
                }
                for (int r = 0; r < 7; r++) {
                    long day = firstWeek + wk * 7L + r;
                    if (day > today) continue;
                    int v = day >= start ? per[(int) (day - start)] : -1;
                    int c = v < 0 ? 0xFF202127 : v == 0 ? EMPTY : blend(EMPTY, col, 0.35f + 0.65f * v / Math.max(1, mx));
                    p.setColor(c);
                    float y = top + r * (cell + gap);
                    cv.drawRoundRect(new RectF(x, y, x + cell, y + cell), 4 * d, 4 * d, p);
                }
            }
        }
    }

    static final class ClockView extends View {
        final int[] hrs;
        final int top, col;
        final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);

        ClockView(Context c, int[] hrs, int top, int col) {
            super(c);
            this.hrs = hrs;
            this.top = top;
            this.col = col;
        }

        static String hl(int h) {
            return (h % 12 == 0 ? 12 : h % 12) + (h < 12 ? " AM" : " PM");
        }

        @Override
        protected void onDraw(Canvas cv) {
            float d = dens(this), w = getWidth(), h = getHeight();
            float pad = 22 * d;
            float s = Math.min(w - 2 * 30 * d, h - 2 * pad);
            float cx = w / 2, cy = h / 2;
            float rad = s / 2, th = rad * 0.36f;
            int mx = 1;
            for (int v : hrs) mx = Math.max(mx, v);
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeWidth(th);
            RectF rc = new RectF(cx - rad + th / 2, cy - rad + th / 2, cx + rad - th / 2, cy + rad - th / 2);
            for (int i = 0; i < 24; i++) {
                p.setColor(hrs[i] == 0 ? EMPTY : blend(EMPTY, col, 0.4f + 0.6f * hrs[i] / mx));
                cv.drawArc(rc, -90 + i * 15f + 0.8f, 15f - 1.6f, false, p);
            }
            p.setStyle(Paint.Style.FILL);
            p.setColor(MUT);
            p.setTextSize(11 * d);
            p.setTextAlign(Paint.Align.CENTER);
            cv.drawText("12 AM", cx, cy - rad - 6 * d, p);
            cv.drawText("12 PM", cx, cy + rad + 14 * d, p);
            p.setTextAlign(Paint.Align.LEFT);
            cv.drawText("6 AM", cx + rad + 4 * d, cy + 4 * d, p);
            p.setTextAlign(Paint.Align.RIGHT);
            cv.drawText("6 PM", cx - rad - 4 * d, cy + 4 * d, p);
            p.setTextAlign(Paint.Align.CENTER);
            p.setColor(TXT);
            p.setTextSize(20 * d);
            p.setTypeface(Typeface.DEFAULT_BOLD);
            cv.drawText(hl(top), cx, cy + 2 * d, p);
            p.setTypeface(Typeface.DEFAULT);
            p.setColor(MUT);
            p.setTextSize(11 * d);
            cv.drawText("Hora pico", cx, cy + 18 * d, p);
        }
    }

    static final class DowBars extends View {
        final int[] v;
        final int col;
        final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);

        DowBars(Context c, int[] v, int col) {
            super(c);
            this.v = v;
            this.col = col;
        }

        @Override
        protected void onDraw(Canvas cv) {
            float d = dens(this), w = getWidth(), h = getHeight();
            String[] n = {"dom", "lun", "mar", "mié", "jue", "vie", "sáb"};
            int mx = 1, bi = 0;
            for (int i = 0; i < 7; i++) {
                mx = Math.max(mx, v[i]);
                if (v[i] > v[bi]) bi = i;
            }
            float slot = w / 7f, bw = Math.min(18 * d, slot * 0.6f), base = h - 22 * d, top = 8 * d;
            p.setTextSize(9.5f * d);
            p.setTextAlign(Paint.Align.CENTER);
            for (int i = 0; i < 7; i++) {
                float cx = slot * i + slot / 2;
                float bh = v[i] == 0 ? 4 * d : Math.max(6 * d, (base - top) * v[i] / mx);
                p.setStyle(Paint.Style.FILL);
                p.setColor(v[i] == 0 ? EMPTY : i == bi ? col : blend(EMPTY, col, 0.5f));
                cv.drawRoundRect(new RectF(cx - bw / 2, base - bh, cx + bw / 2, base), bw / 2, bw / 2, p);
                p.setColor(MUT);
                cv.drawText(n[i], cx, h - 6 * d, p);
            }
        }
    }

    static final class HeatGrid extends View {
        final int[][] g;
        final int col;
        final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);

        HeatGrid(Context c, int[][] g, int col) {
            super(c);
            this.g = g;
            this.col = col;
        }

        @Override
        protected void onDraw(Canvas cv) {
            float d = dens(this), w = getWidth();
            float lab = 32 * d, top = 16 * d, gap = 2 * d;
            float cw = (w - lab) / 24f - gap, ch = 17 * d;
            int mx = 1;
            for (int[] r : g) for (int v : r) mx = Math.max(mx, v);
            String[] n = {"dom.", "lun.", "mar.", "mié.", "jue.", "vie.", "sáb."};
            p.setTextSize(10 * d);
            p.setStyle(Paint.Style.FILL);
            p.setTextAlign(Paint.Align.LEFT);
            p.setColor(MUT);
            for (int hr = 0; hr < 24; hr += 3) cv.drawText(String.format(Locale.US, "%02d", hr), lab + hr * (cw + gap), 10 * d, p);
            for (int r = 0; r < 7; r++) {
                float y = top + r * (ch + gap);
                p.setColor(MUT);
                cv.drawText(n[r], 0, y + ch * 0.75f, p);
                for (int hr = 0; hr < 24; hr++) {
                    int v = g[r][hr];
                    p.setColor(v == 0 ? EMPTY : blend(EMPTY, col, 0.4f + 0.6f * v / mx));
                    float x = lab + hr * (cw + gap);
                    cv.drawRoundRect(new RectF(x, y, x + cw, y + ch), 3 * d, 3 * d, p);
                }
            }
        }
    }

    static final class DonutView extends View {
        final float[] v;
        final int[] cols;
        final String big, small;
        final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);

        DonutView(Context c, float[] v, int[] cols, String big, String small) {
            super(c);
            this.v = v;
            this.cols = cols;
            this.big = big;
            this.small = small;
        }

        @Override
        protected void onDraw(Canvas cv) {
            float d = dens(this), s = Math.min(getWidth(), getHeight());
            float th = s * 0.2f;
            RectF rc = new RectF(th / 2, th / 2, s - th / 2, s - th / 2);
            float tot = 0;
            for (float x : v) tot += x;
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeWidth(th);
            float ang = -90;
            for (int i = 0; i < v.length; i++) {
                float sw = 360f * v[i] / Math.max(1, tot);
                p.setColor(cols[i]);
                cv.drawArc(rc, ang, v.length > 1 ? Math.max(0.5f, sw - 2f) : sw, false, p);
                ang += sw;
            }
            p.setStyle(Paint.Style.FILL);
            p.setTextAlign(Paint.Align.CENTER);
            p.setColor(TXT);
            p.setTextSize(22 * d);
            p.setTypeface(Typeface.DEFAULT_BOLD);
            cv.drawText(big, s / 2, s / 2 + 4 * d, p);
            p.setTypeface(Typeface.DEFAULT);
            p.setColor(MUT);
            p.setTextSize(11 * d);
            cv.drawText(small, s / 2, s / 2 + 20 * d, p);
        }
    }

    static final class GaugeView extends View {
        final float f;
        final String big, small;
        final int col;
        final Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);

        GaugeView(Context c, float f, String big, String small, int col) {
            super(c);
            this.f = f;
            this.big = big;
            this.small = small;
            this.col = col;
        }

        @Override
        protected void onDraw(Canvas cv) {
            float d = dens(this), w = getWidth(), h = getHeight();
            float s = Math.min(w, h) - 20 * d, th = 26 * d;
            RectF rc = new RectF(w / 2 - s / 2 + th / 2, h / 2 - s / 2 + th / 2, w / 2 + s / 2 - th / 2, h / 2 + s / 2 - th / 2);
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeWidth(th);
            p.setStrokeCap(Paint.Cap.ROUND);
            p.setColor(EMPTY);
            cv.drawArc(rc, 150, 240, false, p);
            p.setColor(col);
            cv.drawArc(rc, 150, Math.max(0.5f, 240f * f), false, p);
            p.setStyle(Paint.Style.FILL);
            p.setTextAlign(Paint.Align.CENTER);
            p.setColor(TXT);
            p.setTextSize(26 * d);
            p.setTypeface(Typeface.DEFAULT_BOLD);
            cv.drawText(big, w / 2, h / 2 + 6 * d, p);
            p.setTypeface(Typeface.DEFAULT);
            p.setColor(MUT);
            p.setTextSize(13 * d);
            cv.drawText(small, w / 2, h / 2 + 26 * d, p);
        }
    }
}
