package com.caleb.mimusica;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.Locale;

/** Busca en internet la carátula original de una canción y la foto de un artista (Deezer e iTunes, sin claves). */
final class Covers {
    private Covers() { }

    static final class Cand {
        String thumb, full, label;
    }

    private static byte[] get(String url, int max) {
        HttpURLConnection c = null;
        try {
            c = (HttpURLConnection) new URL(url).openConnection();
            c.setConnectTimeout(8000);
            c.setReadTimeout(12000);
            c.setRequestProperty("User-Agent", "MiMusica/1.0");
            if (c.getResponseCode() != 200) return null;
            try (InputStream in = c.getInputStream()) {
                ByteArrayOutputStream bo = new ByteArrayOutputStream();
                byte[] buf = new byte[16384];
                int n;
                while ((n = in.read(buf)) > 0) {
                    bo.write(buf, 0, n);
                    if (bo.size() > max) return null;
                }
                return bo.toByteArray();
            }
        } catch (Exception e) {
            return null;
        } finally {
            if (c != null) c.disconnect();
        }
    }

    private static String json(String url) {
        byte[] b = get(url, 2 * 1024 * 1024);
        try {
            return b == null ? null : new String(b, "UTF-8");
        } catch (Exception e) {
            return null;
        }
    }

    private static String enc(String s) {
        try {
            return URLEncoder.encode(s, "UTF-8");
        } catch (Exception e) {
            return s;
        }
    }

    private static String an(JSONObject o) {
        JSONObject a = o.optJSONObject("artist");
        return a == null ? "" : a.optString("name");
    }

    /** Deezer devuelve una dirección con "//" cuando no tiene imagen. */
    private static boolean real(String u) {
        return u != null && !u.isEmpty() && !u.contains("/cover//") && !u.contains("/artist//");
    }

    private static void add(ArrayList<Cand> out, HashSet<String> seen, String thumb, String full, String label) {
        if (!real(full) || !seen.add(full)) return;
        Cand c = new Cand();
        c.thumb = real(thumb) ? thumb : full;
        c.full = full;
        c.label = label;
        out.add(c);
    }

    /** Carátulas posibles para una canción: primero las del álbum, luego las de la canción y iTunes. */
    static ArrayList<Cand> coverCandidates(String title, String artist, String album) {
        ArrayList<Cand> out = new ArrayList<>();
        HashSet<String> seen = new HashSet<>();
        try {
            if (album != null && !album.trim().isEmpty() && !album.equalsIgnoreCase("<unknown>")) {
                String q = (artist.isEmpty() ? "" : "artist:\"" + artist + "\" ") + "album:\"" + album + "\"";
                String r = json("https://api.deezer.com/search/album?limit=6&q=" + enc(q));
                if (r != null) {
                    JSONArray d = new JSONObject(r).optJSONArray("data");
                    for (int i = 0; d != null && i < d.length(); i++) {
                        JSONObject o = d.getJSONObject(i);
                        add(out, seen, o.optString("cover_medium"), o.optString("cover_xl"),
                                o.optString("title") + " · " + an(o));
                    }
                }
            }
            String q2 = (artist.isEmpty() ? "" : "artist:\"" + artist + "\" ") + "track:\"" + title + "\"";
            String r2 = json("https://api.deezer.com/search?limit=8&q=" + enc(q2));
            if (r2 != null) {
                JSONArray d = new JSONObject(r2).optJSONArray("data");
                for (int i = 0; d != null && i < d.length(); i++) {
                    JSONObject o = d.getJSONObject(i);
                    JSONObject al = o.optJSONObject("album");
                    if (al == null) continue;
                    add(out, seen, al.optString("cover_medium"), al.optString("cover_xl"),
                            al.optString("title") + " · " + an(o));
                }
            }
        } catch (Exception ignored) {
        }
        try {
            String r3 = json("https://itunes.apple.com/search?media=music&entity=song&limit=8&term=" + enc((artist + " " + title).trim()));
            if (r3 != null) {
                JSONArray d = new JSONObject(r3).optJSONArray("results");
                for (int i = 0; d != null && i < d.length(); i++) {
                    JSONObject o = d.getJSONObject(i);
                    String u = o.optString("artworkUrl100");
                    if (u.isEmpty()) continue;
                    add(out, seen, u, u.replace("100x100bb", "1000x1000bb"),
                            o.optString("collectionName") + " · " + o.optString("artistName"));
                }
            }
        } catch (Exception ignored) {
        }
        return out;
    }

    /** Fotos posibles de un artista (Deezer). */
    static ArrayList<Cand> artistCandidates(String name) {
        ArrayList<Cand> out = new ArrayList<>();
        HashSet<String> seen = new HashSet<>();
        try {
            String r = json("https://api.deezer.com/search/artist?limit=10&q=" + enc(name));
            if (r != null) {
                JSONArray d = new JSONObject(r).optJSONArray("data");
                for (int i = 0; d != null && i < d.length(); i++) {
                    JSONObject o = d.getJSONObject(i);
                    add(out, seen, o.optString("picture_medium"), o.optString("picture_xl"), o.optString("name"));
                }
            }
        } catch (Exception ignored) {
        }
        return out;
    }

    /** Baja una miniatura para mostrarla en la lista de opciones. */
    static Bitmap thumb(String url) {
        byte[] b = get(url, 3 * 1024 * 1024);
        if (b == null) return null;
        BitmapFactory.Options o = new BitmapFactory.Options();
        o.inJustDecodeBounds = true;
        BitmapFactory.decodeByteArray(b, 0, b.length, o);
        int s = 1;
        while (o.outWidth / (s * 2) >= 300) s *= 2;
        o.inSampleSize = s;
        o.inJustDecodeBounds = false;
        return BitmapFactory.decodeByteArray(b, 0, b.length, o);
    }

    /** Baja la imagen elegida y la guarda (máx. 1000 px). Devuelve null si salió bien o el motivo si no. */
    static String save(String url, File dst) {
        byte[] b = get(url, 8 * 1024 * 1024);
        if (b == null) return "No se pudo descargar la imagen. ¿Hay internet?";
        try {
            BitmapFactory.Options o = new BitmapFactory.Options();
            o.inJustDecodeBounds = true;
            BitmapFactory.decodeByteArray(b, 0, b.length, o);
            if (o.outWidth <= 0) return "La imagen no es válida.";
            int s = 1;
            while (o.outWidth / (s * 2) >= 1000 && o.outHeight / (s * 2) >= 1000) s *= 2;
            o.inSampleSize = s;
            o.inJustDecodeBounds = false;
            Bitmap bm = BitmapFactory.decodeByteArray(b, 0, b.length, o);
            if (bm == null) return "La imagen no es válida.";
            File tmp = new File(dst.getParentFile(), dst.getName() + ".tmp");
            try (FileOutputStream fo = new FileOutputStream(tmp)) {
                bm.compress(Bitmap.CompressFormat.JPEG, 92, fo);
            }
            if (dst.exists()) dst.delete();
            if (!tmp.renameTo(dst)) return "No se pudo guardar la imagen.";
            return null;
        } catch (Exception e) {
            return "No se pudo guardar la imagen.";
        }
    }

    static String key(String s) {
        return s == null ? "" : s.toLowerCase(Locale.ROOT).trim();
    }
}
