package com.caleb.mimusica;

import android.content.Context;
import android.content.SharedPreferences;

import java.util.ArrayList;
import java.util.Collection;
import java.util.HashMap;
import java.util.HashSet;
import java.util.Locale;
import java.util.Set;

/** Guarda favoritas, recientes, veces que suena cada artista y qué carpetas cuentan como música. */
final class Store {
    private Store() { }

    /** Carpetas que casi nunca son música (chats, grabaciones, tonos): quedan apagadas por defecto. */
    private static final String[] JUNK = {"whatsapp", "telegram", "messenger", "viber", "wechat",
            "tiktok", "snapchat", "instagram", "facebook", "recorder", "recording", "voicenote",
            "ringtone", "notification", "alarm"};

    private static SharedPreferences prefs(Context c) {
        return c.getSharedPreferences("mimusica", Context.MODE_PRIVATE);
    }

    /* ---------- Ajustes ---------- */

    static boolean flag(Context c, String key, boolean def) { return prefs(c).getBoolean("s:" + key, def); }

    static void setFlag(Context c, String key, boolean v) { prefs(c).edit().putBoolean("s:" + key, v).apply(); }

    static int num(Context c, String key, int def) { return prefs(c).getInt("s:" + key, def); }

    static void setNum(Context c, String key, int v) { prefs(c).edit().putInt("s:" + key, v).apply(); }

    /** Borra todos los ajustes (los que empiezan con "s:") y la fuente elegida. */
    static void resetSettings(Context c) {
        SharedPreferences.Editor e = prefs(c).edit();
        for (String k : new ArrayList<>(prefs(c).getAll().keySet())) {
            if (k.startsWith("s:") || k.equals("fontfile") || k.equals("norm")) e.remove(k);
        }
        e.apply();
    }

    /* ---------- Favoritas ---------- */

    static Set<String> favs(Context c) {
        return new HashSet<>(prefs(c).getStringSet("favs", new HashSet<String>()));
    }

    static boolean isFav(Context c, long id) {
        return favs(c).contains(String.valueOf(id));
    }

    /** Devuelve true si quedó como favorita. */
    static boolean toggleFav(Context c, long id) {
        Set<String> s = favs(c);
        String k = String.valueOf(id);
        boolean now = !s.remove(k);
        if (now) s.add(k);
        prefs(c).edit().putStringSet("favs", s).apply();
        return now;
    }

    /* ---------- Recientes y artistas ---------- */

    static ArrayList<Long> recents(Context c) {
        ArrayList<Long> r = new ArrayList<>();
        String s = prefs(c).getString("recents", "");
        if (s.isEmpty()) return r;
        for (String p : s.split(",")) {
            try {
                r.add(Long.parseLong(p));
            } catch (Exception ignored) { }
        }
        return r;
    }

    static void played(Context c, Track t) {
        ArrayList<Long> r = recents(c);
        r.remove(Long.valueOf(t.id));
        r.add(0, t.id);
        while (r.size() > 20) r.remove(r.size() - 1);
        StringBuilder sb = new StringBuilder();
        for (Long l : r) {
            if (sb.length() > 0) sb.append(',');
            sb.append(l);
        }
        SharedPreferences p = prefs(c);
        p.edit()
                .putString("recents", sb.toString())
                .putInt("a:" + t.artist, p.getInt("a:" + t.artist, 0) + 1)
                .apply();
    }

    /* ---------- Letras corregidas por el usuario ---------- */

    static String str(Context c, String k, String def) { return prefs(c).getString("s:" + k, def); }
    static void setStr(Context c, String k, String v) { prefs(c).edit().putString("s:" + k, v).apply(); }
    static String lyrText(Context c, long id) { return prefs(c).getString("ly:" + id, null); }
    static void saveLyr(Context c, long id, String t) { prefs(c).edit().putString("ly:" + id, t).remove("lw:" + id).remove("li:" + id).apply(); }
    static void saveWords(Context c, long id, String w, String isrc) { prefs(c).edit().putString("lw:" + id, w).putString("li:" + id, isrc == null ? "" : isrc).apply(); }
    static String words(Context c, long id) { return prefs(c).getString("lw:" + id, null); }
    static String isrc(Context c, long id) { String v = prefs(c).getString("li:" + id, null); return v == null || v.isEmpty() ? null : v; }
    /** Servicio del que salió la letra con tiempos ("lrc.red", "Better Lyrics", …); null si no se sabe. */
    static String lyrSrc(Context c, long id) { return prefs(c).getString("ls:" + id, null); }
    static void setLyrSrc(Context c, long id, String src) {
        SharedPreferences.Editor e = prefs(c).edit();
        if (src == null || src.isEmpty()) e.remove("ls:" + id); else e.putString("ls:" + id, src);
        e.apply();
    }
    static boolean fromLrcRed(Context c, long id) { return prefs(c).contains("li:" + id); }
    static void clearLyr(Context c, long id) { prefs(c).edit().remove("ly:" + id).remove("lw:" + id).remove("li:" + id).remove("ls:" + id).apply(); }
    static int lyrOffset(Context c, long id) { return prefs(c).getInt("lo:" + id, 0); }

    static void setLyrOffset(Context c, long id, int ms) {
        SharedPreferences.Editor e = prefs(c).edit();
        if (ms == 0) e.remove("lo:" + id);
        else e.putInt("lo:" + id, ms);
        e.apply();
    }

    /* ---------- Última reproducción (para continuar donde se quedó) ---------- */

    static void saveQueue(Context c, ArrayList<Track> q, String src) {
        StringBuilder sb = new StringBuilder();
        for (Track t : q) {
            if (sb.length() > 0) sb.append(',');
            sb.append(t.id);
        }
        prefs(c).edit().putString("q", sb.toString()).putString("qs", src).apply();
    }

    static void savePos(Context c, long id, int pos, boolean shuffle, int repeat) {
        prefs(c).edit().putLong("qid", id).putInt("qp", Math.max(pos, 0))
                .putBoolean("qsh", shuffle).putInt("qr", repeat).apply();
    }

    static ArrayList<Long> queueIds(Context c) {
        ArrayList<Long> r = new ArrayList<>();
        String s = prefs(c).getString("q", "");
        if (s.isEmpty()) return r;
        for (String p : s.split(",")) {
            try {
                r.add(Long.parseLong(p));
            } catch (Exception ignored) { }
        }
        return r;
    }

    static long lastId(Context c) { return prefs(c).getLong("qid", -1); }
    static int lastPos(Context c) { return prefs(c).getInt("qp", 0); }
    static String lastSrc(Context c) { return prefs(c).getString("qs", "Mi música"); }
    static boolean lastShuffle(Context c) { return prefs(c).getBoolean("qsh", false); }
    static int lastRepeat(Context c) { return prefs(c).getInt("qr", 0); }

    static int plays(Context c, String artist) {
        return prefs(c).getInt("a:" + artist, 0);
    }

    /* ---------- Carpetas ---------- */

    static boolean junk(String folder) {
        String n = folder.toLowerCase(Locale.ROOT).replaceAll("[ _\\-]", "");
        for (String j : JUNK) {
            if (n.contains(j)) return true;
        }
        return false;
    }

    /** Lo que eligió el usuario; si no eligió nada, todas las carpetas menos las de chats/grabaciones/tonos. */
    static HashMap<String, Boolean> folderStates(Context c, Collection<String> folders) {
        SharedPreferences p = prefs(c);
        Set<String> on = p.getStringSet("fon", new HashSet<String>());
        Set<String> off = p.getStringSet("foff", new HashSet<String>());
        HashMap<String, Boolean> m = new HashMap<>();
        for (String f : folders) {
            boolean v;
            if (on.contains(f)) v = true;
            else if (off.contains(f)) v = false;
            else v = !junk(f);
            m.put(f, v);
        }
        return m;
    }

    static void setFolders(Context c, ArrayList<String> folders, boolean[] checked) {
        SharedPreferences p = prefs(c);
        Set<String> on = new HashSet<>(p.getStringSet("fon", new HashSet<String>()));
        Set<String> off = new HashSet<>(p.getStringSet("foff", new HashSet<String>()));
        for (int i = 0; i < folders.size(); i++) {
            String f = folders.get(i);
            if (checked[i]) {
                on.add(f);
                off.remove(f);
            } else {
                off.add(f);
                on.remove(f);
            }
        }
        p.edit().putStringSet("fon", on).putStringSet("foff", off).apply();
    }
}
