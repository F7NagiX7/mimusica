package com.caleb.mimusica;

import android.content.Context;
import android.content.SharedPreferences;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.File;
import java.util.ArrayList;

/** Playlists propias: nombre, foto y canciones. Se guardan en el teléfono (JSON) y funcionan sin internet. */
final class Playlists {
    private Playlists() { }

    static final class P {
        final long id;
        String name;
        final ArrayList<Long> ids = new ArrayList<>();

        P(long id, String name) {
            this.id = id;
            this.name = name;
        }
    }

    private static SharedPreferences prefs(Context c) {
        return c.getSharedPreferences("mimusica", Context.MODE_PRIVATE);
    }

    static ArrayList<P> all(Context c) {
        ArrayList<P> r = new ArrayList<>();
        try {
            JSONArray a = new JSONArray(prefs(c).getString("playlists", "[]"));
            for (int i = 0; i < a.length(); i++) {
                JSONObject o = a.getJSONObject(i);
                P p = new P(o.getLong("id"), o.getString("name"));
                JSONArray s = o.getJSONArray("ids");
                for (int j = 0; j < s.length(); j++) p.ids.add(s.getLong(j));
                r.add(p);
            }
        } catch (Exception ignored) { }
        return r;
    }

    static void save(Context c, ArrayList<P> list) {
        try {
            JSONArray a = new JSONArray();
            for (P p : list) {
                JSONObject o = new JSONObject();
                o.put("id", p.id);
                o.put("name", p.name);
                JSONArray s = new JSONArray();
                for (long id : p.ids) s.put(id);
                o.put("ids", s);
                a.put(o);
            }
            prefs(c).edit().putString("playlists", a.toString()).apply();
        } catch (Exception ignored) { }
    }

    static P create(Context c, String name) {
        ArrayList<P> l = all(c);
        P p = new P(System.currentTimeMillis(), name);
        l.add(p);
        save(c, l);
        return p;
    }

    static P get(Context c, long id) {
        for (P p : all(c)) if (p.id == id) return p;
        return null;
    }

    /** Guarda los cambios de una playlist que ya existe. */
    static void update(Context c, P np) {
        ArrayList<P> l = all(c);
        for (int i = 0; i < l.size(); i++) if (l.get(i).id == np.id) l.set(i, np);
        save(c, l);
    }

    static void delete(Context c, long id) {
        ArrayList<P> l = all(c);
        for (int i = l.size() - 1; i >= 0; i--) if (l.get(i).id == id) l.remove(i);
        save(c, l);
        coverFile(c, id).delete();
    }

    /** Agrega canciones sin repetir; devuelve cuántas eran nuevas. */
    static int add(Context c, long plId, java.util.Collection<Long> songs) {
        P p = get(c, plId);
        if (p == null) return 0;
        int n = 0;
        for (long s : songs) if (!p.ids.contains(s)) { p.ids.add(s); n++; }
        update(c, p);
        return n;
    }

    static void remove(Context c, long plId, long song) {
        P p = get(c, plId);
        if (p == null) return;
        p.ids.remove(Long.valueOf(song));
        update(c, p);
    }

    static void move(Context c, long plId, long song, int delta) {
        P p = get(c, plId);
        if (p == null) return;
        int i = p.ids.indexOf(song), j = i + delta;
        if (i < 0 || j < 0 || j >= p.ids.size()) return;
        p.ids.remove(i);
        p.ids.add(j, song);
        update(c, p);
    }

    static File coverFile(Context c, long id) {
        File d = new File(c.getFilesDir(), "pl");
        d.mkdirs();
        return new File(d, id + ".jpg");
    }
}
