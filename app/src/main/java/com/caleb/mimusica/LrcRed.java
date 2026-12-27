package com.caleb.mimusica;

import android.util.Xml;

import org.json.JSONArray;
import org.json.JSONObject;
import org.xmlpull.v1.XmlPullParser;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.text.Normalizer;
import java.util.ArrayList;
import java.util.Locale;

/**
 * Letras de lrc.red (https://lrc.red). Su API es gratis con dos condiciones: mandar un User-Agent que
 * identifique la app (con enlace y correo) y acreditar a lrc.red donde se muestren sus datos.
 * Devuelve la letra en formato LRC y, aparte, el tiempo real de cada palabra (del archivo TTML).
 */
final class LrcRed {
    private LrcRed() { }

    /** Correo de contacto que pide lrc.red en el User-Agent. */
    static volatile String contact = "";
    private static final String BASE = "https://lrc.red";

    static final class Result {
        String lrc;     // letra con tiempos por línea: [mm:ss.xx]texto
        String words;   // una línea de texto por cada línea de la letra: "ini,fin;ini,fin;…" en ms (vacía = sin tiempos por palabra)
        String isrc;
        int level;      // Ttml.LEVEL_*
        long lastMs;    // tiempo más tardío del archivo
    }

    /** Por qué no se usó lrc.red la última vez (para mostrarlo al usuario). */
    static volatile String note = "";

    private static String ua() {
        return "MiMusica/1.0 (+https://github.com/F7NagiX7/mimusica" + (contact == null || contact.isEmpty() ? "" : "; contact: " + contact) + ")";
    }

    private static String get(String url) throws IOException {
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        try {
            c.setConnectTimeout(8000);
            c.setReadTimeout(12000);
            c.setRequestProperty("User-Agent", ua());
            c.setRequestProperty("X-Client-ID", ua());
            int code = c.getResponseCode();
            if (code == 404) return null;
            if (code != 200) throw new IOException("HTTP " + code);
            InputStream in = c.getInputStream();
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] b = new byte[8192];
            int n;
            while ((n = in.read(b)) > 0) {
                out.write(b, 0, n);
                if (out.size() > 3_000_000) break;
            }
            return new String(out.toByteArray(), StandardCharsets.UTF_8);
        } finally {
            c.disconnect();
        }
    }

    private static String norm(String s) {
        if (s == null) return "";
        s = Normalizer.normalize(s, Normalizer.Form.NFD).replaceAll("\\p{M}+", "");
        return s.toLowerCase(Locale.ROOT).replaceAll("[^a-z0-9]+", " ").trim();
    }

    private static boolean like(String a, String b) {
        String x = norm(a), y = norm(b);
        if (x.isEmpty() || y.isEmpty()) return false;
        return x.equals(y) || (x.length() >= 3 && y.contains(x)) || (y.length() >= 3 && x.contains(y));
    }

    /** Busca la canción y devuelve su letra con tiempos (o null si lrc.red no la tiene). IOException si no hay internet. */
    static Result find(String title, String artist, double wantSec) throws IOException {
        note = "";
        String isrc = null;
        int total = 0;
        String[] queries = {(title + " " + artist).trim(), title.trim()};
        for (int qi = 0; qi < queries.length && isrc == null; qi++) {
            String q = queries[qi];
            if (q.isEmpty() || (qi == 1 && q.equals(queries[0]))) continue;
            String js = get(BASE + "/search.json?q=" + URLEncoder.encode(q, "UTF-8"));
            if (js == null) continue;
            double bestD = 1e9;
            try {
                JSONArray hits = new JSONObject(js).optJSONArray("hits");
                total += hits == null ? 0 : hits.length();
                for (int i = 0; hits != null && i < hits.length(); i++) {
                    JSONObject h = hits.getJSONObject(i);
                    if (!like(title, h.optString("title"))) continue;
                    double d = wantSec > 0 ? Math.abs(h.optDouble("duration", wantSec) - wantSec) : 0;
                    boolean art = artist.isEmpty() || like(artist, h.optString("artist"));
                    // con el mismo artista se tolera más diferencia de duración; sin él, casi exacta
                    if (d <= (art ? 12 : 3) && d < bestD) {
                        bestD = d;
                        isrc = h.optString("isrc");
                    }
                }
            } catch (Exception e) {
                note = "respuesta rara";
                return null;
            }
        }
        if (isrc == null || isrc.isEmpty()) {
            note = total == 0 ? "no la encontró" : "ninguna coincidió (título, artista o duración)";
            return null;
        }
        String ttml = get(BASE + "/s/" + isrc + ".ttml");
        Ttml.Parsed tp = ttml == null ? null : fromTtml(ttml);
        Result r = null;
        if (tp != null) {
            r = new Result();
            r.lrc = tp.lrc;
            r.words = tp.words;
            r.level = tp.level;
            r.lastMs = tp.lastMs;
        }
        if (r == null) {
            String lrc = get(BASE + "/s/" + isrc + ".lrc");
            if (lrc == null || !lrc.contains("[")) {
                note = "la tiene sin tiempos";
                return null;
            }
            r = new Result();
            r.lrc = lrc;
            r.level = Ttml.LEVEL_LINE;
            note = "solo tiene tiempos por línea";
        } else if (r.words == null) {
            note = "solo tiene tiempos por línea";
        }
        r.isrc = isrc;
        return r;
    }

    /* ---------- TTML ---------- */

    static Ttml.Parsed fromTtml(String xml) {
        return Ttml.parse(xml);
    }
}
