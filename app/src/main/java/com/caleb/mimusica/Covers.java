package com.caleb.mimusica;

import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.net.Uri;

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

    /** Deezer da 1000×1000 en cover_xl, pero acepta pedir hasta 1900×1900. */
    private static String big(String u) {
        return u == null ? "" : u.replace("/1000x1000-", "/1900x1900-");
    }

    /** Si la versión más grande no existe, se vuelve a la anterior. */
    private static String fallback(String u) {
        if (u.contains("3000x3000bb")) return u.replace("3000x3000bb", "1000x1000bb");
        if (u.contains("/1900x1900-")) return u.replace("/1900x1900-", "/1000x1000-");
        return null;
    }

    private static boolean isJpeg(byte[] b) {
        return b.length > 3 && (b[0] & 0xFF) == 0xFF && (b[1] & 0xFF) == 0xD8 && (b[2] & 0xFF) == 0xFF;
    }

    private static boolean isPng(byte[] b) {
        return b.length > 8 && (b[0] & 0xFF) == 0x89 && b[1] == 'P' && b[2] == 'N' && b[3] == 'G';
    }

    /**
     * Guarda la imagen TAL CUAL llegó (sin reducir ni volver a comprimir) si es JPEG o PNG: máxima calidad.
     * Otros formatos (WebP, GIF…) se pasan a JPEG con calidad 100 a su tamaño original.
     */
    static String saveRaw(byte[] b, File dst) {
        try {
            BitmapFactory.Options o = new BitmapFactory.Options();
            o.inJustDecodeBounds = true;
            BitmapFactory.decodeByteArray(b, 0, b.length, o);
            if (o.outWidth <= 0) return "La imagen no es válida.";
            File tmp = new File(dst.getParentFile(), dst.getName() + ".tmp");
            if ((isJpeg(b) || isPng(b)) && b.length <= 12 * 1024 * 1024) {
                try (FileOutputStream fo = new FileOutputStream(tmp)) {
                    fo.write(b);
                }
            } else {
                Bitmap bm = BitmapFactory.decodeByteArray(b, 0, b.length);
                if (bm == null) return "La imagen no es válida.";
                try (FileOutputStream fo = new FileOutputStream(tmp)) {
                    bm.compress(Bitmap.CompressFormat.JPEG, b.length > 12 * 1024 * 1024 ? 95 : 100, fo);
                }
            }
            if (dst.exists()) dst.delete();
            return tmp.renameTo(dst) ? null : "No se pudo guardar la imagen.";
        } catch (Throwable e) {
            return "No se pudo guardar la imagen.";
        }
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
                        add(out, seen, o.optString("cover_medium"), big(o.optString("cover_xl")),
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
                    add(out, seen, al.optString("cover_medium"), big(al.optString("cover_xl")),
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
                    add(out, seen, u, u.replace("100x100bb", "3000x3000bb"),
                            o.optString("collectionName") + " · " + o.optString("artistName"));
                }
            }
        } catch (Exception ignored) {
        }
        return out;
    }

    /** Fotos posibles de un artista (Deezer). */
    static String plain(String s) {
        return java.text.Normalizer.normalize(s, java.text.Normalizer.Form.NFD).replaceAll("\\p{M}+", "");
    }

    static ArrayList<Cand> artistCandidates(String name) {
        ArrayList<Cand> out = new ArrayList<>();
        HashSet<String> seen = new HashSet<>();
        String[] variants = plain(name).equals(name) ? new String[]{name} : new String[]{name, plain(name)};
        for (String q : variants) {
            try {
                String r = json("https://api.deezer.com/search/artist?limit=10&q=" + enc(q));
                if (r != null) {
                    JSONArray d = new JSONObject(r).optJSONArray("data");
                    for (int i = 0; d != null && i < d.length(); i++) {
                        JSONObject o = d.getJSONObject(i);
                        add(out, seen, o.optString("picture_medium"), o.optString("picture_xl"), o.optString("name") + " · Deezer");
                    }
                }
            } catch (Exception ignored) {
            }
        }
        // TheAudioDB: tiene muchos artistas que Deezer no
        for (String q : variants) {
            try {
                String r = json("https://www.theaudiodb.com/api/v1/json/2/search.php?s=" + enc(q));
                if (r == null) continue;
                JSONArray d = new JSONObject(r).optJSONArray("artists");
                for (int i = 0; d != null && i < d.length(); i++) {
                    JSONObject o = d.getJSONObject(i);
                    String nm = o.optString("strArtist");
                    for (String key : new String[]{"strArtistThumb", "strArtistFanart", "strArtistFanart2", "strArtistLogo"}) {
                        String u = o.optString(key);
                        if (u.startsWith("http")) add(out, seen, u + "/preview", u, nm + " · TheAudioDB");
                    }
                }
            } catch (Exception ignored) {
            }
        }
        // Wikipedia (español e inglés): foto principal de la página del artista
        for (String lang : new String[]{"es", "en"}) {
            try {
                String r = json("https://" + lang + ".wikipedia.org/w/api.php?action=query&format=json&generator=search&gsrlimit=5"
                        + "&prop=pageimages&piprop=thumbnail&pithumbsize=900&gsrsearch=" + enc(name + " banda OR cantante OR músico OR band"));
                if (r == null) continue;
                JSONObject q = new JSONObject(r).optJSONObject("query");
                JSONObject pages = q == null ? null : q.optJSONObject("pages");
                if (pages == null) continue;
                java.util.Iterator<String> it = pages.keys();
                while (it.hasNext()) {
                    JSONObject p = pages.getJSONObject(it.next());
                    JSONObject th = p.optJSONObject("thumbnail");
                    if (th == null) continue;
                    String u = th.optString("source");
                    add(out, seen, u, u, p.optString("title") + " · Wikipedia");
                }
            } catch (Exception ignored) {
            }
        }
        return out;
    }

    /** Guarda una imagen elegida de la galería del teléfono (máx. 1000 px). null si salió bien. */
    static String saveUri(Context c, Uri uri, File dst) {
        try {
            byte[] b;
            try (InputStream in = c.getContentResolver().openInputStream(uri)) {
                if (in == null) return "No pude abrir esa imagen.";
                ByteArrayOutputStream bo = new ByteArrayOutputStream();
                byte[] buf = new byte[16384];
                int n;
                while ((n = in.read(buf)) > 0) {
                    bo.write(buf, 0, n);
                    if (bo.size() > 40 * 1024 * 1024) return "Esa imagen es demasiado grande.";
                }
                b = bo.toByteArray();
            }
            return saveRaw(b, dst);
        } catch (Exception e) {
            return "No se pudo guardar la imagen.";
        }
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
        byte[] b = get(url, 25 * 1024 * 1024);
        String fb = fallback(url);
        if (b == null && fb != null) b = get(fb, 25 * 1024 * 1024);      // la versión grande no existe: la de 1000
        if (b == null) return "No se pudo descargar la imagen. ¿Hay internet?";
        return saveRaw(b, dst);
    }

    static String key(String s) {
        return s == null ? "" : s.toLowerCase(Locale.ROOT).trim();
    }
}
