package com.caleb.mimusica;

import android.content.Context;
import android.content.SharedPreferences;

import java.io.BufferedReader;
import java.io.File;
import java.io.FileReader;
import java.io.FileWriter;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.Map;

/** Estadísticas de uso: se guardan solo dentro de la app (almacenamiento privado), no en el teléfono. */
final class Stats {
    private Stats() { }

    static final class Row {
        String name, sub;
        long ms;
        int plays;
    }

    private static SharedPreferences p(Context c) {
        return c.getSharedPreferences("mimusica_stats", Context.MODE_PRIVATE);
    }

    /** Suma tiempo escuchado a una canción (y a su artista). plays = 1 cuando cuenta como una reproducción. */
    static void add(Context c, Track t, long ms, int plays) {
        if (t == null || (ms <= 0 && plays == 0)) return;
        SharedPreferences sp = p(c);
        SharedPreferences.Editor e = sp.edit();
        e.putLong("t:" + t.id, sp.getLong("t:" + t.id, 0) + ms);
        e.putLong("a:" + t.artist, sp.getLong("a:" + t.artist, 0) + ms);
        e.putLong("tot", sp.getLong("tot", 0) + ms);
        if (plays > 0) {
            e.putInt("p:" + t.id, sp.getInt("p:" + t.id, 0) + plays);
            e.putInt("ptot", sp.getInt("ptot", 0) + plays);
        }
        e.putString("n:" + t.id, t.title + "\n" + t.artist);
        if (ms > 0) {
            String dk = "dm:" + dayOf(System.currentTimeMillis());
            e.putLong(dk, sp.getLong(dk, 0) + ms);
        }
        e.apply();
    }

    /* ---------- Historial: una línea por reproducción (para gráficas por día, hora, género…) ---------- */

    /** Una reproducción guardada en el historial. */
    static final class Rec {
        long ts, id;
        String title, artist, album, genre;
        int kbps;
        boolean lossless;
        long day;
    }

    private static File histFile(Context c) { return new File(c.getFilesDir(), "history.tsv"); }

    private static String clean(String s) {
        return s == null ? "" : s.replace('\t', ' ').replace('\n', ' ').replace('\r', ' ');
    }

    /** Día local (número de días desde 1970) de una marca de tiempo. */
    static long dayOf(long ts) {
        return (ts + java.util.TimeZone.getDefault().getOffset(ts)) / 86400000L;
    }

    static long dayMs(Context c, long day) { return p(c).getLong("dm:" + day, 0); }

    static synchronized void addPlay(Context c, Track t, String genre, int kbps, boolean lossless) {
        try {
            FileWriter w = new FileWriter(histFile(c), true);
            try {
                w.write(System.currentTimeMillis() + "\t" + t.id + "\t" + clean(t.title) + "\t" + clean(t.artist) + "\t"
                        + clean(t.album) + "\t" + clean(genre) + "\t" + kbps + "\t" + (lossless ? 1 : 0) + "\n");
            } finally {
                w.close();
            }
        } catch (Exception ignored) { }
    }

    static synchronized ArrayList<Rec> history(Context c) {
        ArrayList<Rec> out = new ArrayList<>();
        File f = histFile(c);
        if (!f.exists()) return out;
        try {
            BufferedReader r = new BufferedReader(new FileReader(f));
            try {
                String ln;
                while ((ln = r.readLine()) != null) {
                    String[] a = ln.split("\t", -1);
                    if (a.length < 8) continue;
                    try {
                        Rec x = new Rec();
                        x.ts = Long.parseLong(a[0]);
                        x.id = Long.parseLong(a[1]);
                        x.title = a[2];
                        x.artist = a[3];
                        x.album = a[4];
                        x.genre = a[5];
                        x.kbps = Integer.parseInt(a[6]);
                        x.lossless = "1".equals(a[7]);
                        x.day = dayOf(x.ts);
                        out.add(x);
                    } catch (NumberFormatException ignored) { }
                }
            } finally {
                r.close();
            }
        } catch (Exception ignored) { }
        return out;
    }

    static long total(Context c) { return p(c).getLong("tot", 0); }

    static int plays(Context c) { return p(c).getInt("ptot", 0); }

    static synchronized void clear(Context c) {
        p(c).edit().clear().apply();
        histFile(c).delete();
    }

    /** Canciones más escuchadas (por tiempo), hasta max. */
    static ArrayList<Row> topSongs(Context c, int max) {
        SharedPreferences sp = p(c);
        ArrayList<Row> out = new ArrayList<>();
        for (Map.Entry<String, ?> en : sp.getAll().entrySet()) {
            String k = en.getKey();
            if (!k.startsWith("t:") || !(en.getValue() instanceof Long)) continue;
            String id = k.substring(2);
            Row r = new Row();
            r.ms = (Long) en.getValue();
            r.plays = sp.getInt("p:" + id, 0);
            String n = sp.getString("n:" + id, "");
            int nl = n.indexOf('\n');
            r.name = nl > 0 ? n.substring(0, nl) : "Canción";
            r.sub = nl > 0 ? n.substring(nl + 1) : "";
            out.add(r);
        }
        Collections.sort(out, BY_TIME);
        return new ArrayList<>(out.subList(0, Math.min(max, out.size())));
    }

    static ArrayList<Row> topArtists(Context c, int max) {
        ArrayList<Row> out = new ArrayList<>();
        for (Map.Entry<String, ?> en : p(c).getAll().entrySet()) {
            String k = en.getKey();
            if (!k.startsWith("a:") || !(en.getValue() instanceof Long)) continue;
            Row r = new Row();
            r.name = k.substring(2);
            r.ms = (Long) en.getValue();
            out.add(r);
        }
        Collections.sort(out, BY_TIME);
        return new ArrayList<>(out.subList(0, Math.min(max, out.size())));
    }

    private static final Comparator<Row> BY_TIME = (a, b) -> Long.compare(b.ms, a.ms);

    static String time(long ms) {
        long min = ms / 60000;
        if (min < 1) return ms / 1000 + " s";
        if (min < 60) return min + " min";
        return (min / 60) + " h " + (min % 60) + " min";
    }
}
