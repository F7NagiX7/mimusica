package com.caleb.mimusica;

import android.content.Context;
import android.content.SharedPreferences;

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
        e.apply();
    }

    static long total(Context c) { return p(c).getLong("tot", 0); }

    static int plays(Context c) { return p(c).getInt("ptot", 0); }

    static void clear(Context c) { p(c).edit().clear().apply(); }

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
