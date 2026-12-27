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
        Result r = ttml == null ? null : fromTtml(ttml);
        if (r == null) {
            String lrc = get(BASE + "/s/" + isrc + ".lrc");
            if (lrc == null || !lrc.contains("[")) {
                note = "la tiene sin tiempos";
                return null;
            }
            r = new Result();
            r.lrc = lrc;
            note = "solo tiene tiempos por línea";
        } else if (r.words == null) {
            note = "solo tiene tiempos por línea";
        }
        r.isrc = isrc;
        return r;
    }

    /* ---------- TTML ---------- */

    private static long time(String s) {
        if (s == null) return -1;
        s = s.trim();
        try {
            if (s.endsWith("ms")) return Math.round(Double.parseDouble(s.substring(0, s.length() - 2)));
            if (s.endsWith("s")) return Math.round(Double.parseDouble(s.substring(0, s.length() - 1)) * 1000);
            String[] p = s.split(":");
            double v = 0;
            for (String x : p) v = v * 60 + Double.parseDouble(x);
            return Math.round(v * 1000);
        } catch (Exception e) {
            return -1;
        }
    }

    private static String stamp(long ms) {
        long m = ms / 60000, sec = (ms / 1000) % 60, cs = (ms % 1000) / 10;
        return String.format(Locale.US, "[%02d:%02d.%02d]", m, sec, cs);
    }

    private static final class Line {
        long begin = -1;
        final StringBuilder text = new StringBuilder();
        final ArrayList<long[]> w = new ArrayList<>();
        final StringBuilder cur = new StringBuilder();
        long cs = -1, ce = -1;
        boolean timed = true;

        void flush() {
            if (cur.length() == 0) return;
            if (text.length() > 0) text.append(' ');
            text.append(cur);
            if (cs < 0 || ce < 0) timed = false;
            w.add(new long[]{cs, ce});
            cur.setLength(0);
            cs = -1;
            ce = -1;
        }
    }

    static Result fromTtml(String xml) {
        try {
            XmlPullParser p = Xml.newPullParser();
            p.setInput(new ByteArrayInputStream(xml.getBytes(StandardCharsets.UTF_8)), "UTF-8");
            ArrayList<Line> lines = new ArrayList<>();
            Line cur = null;
            int spanDepth = 0;
            long[] spanT = new long[2];
            boolean spanBg = false;
            int ev = p.getEventType();
            while (ev != XmlPullParser.END_DOCUMENT) {
                if (ev == XmlPullParser.START_TAG) {
                    String n = p.getName();
                    if ("p".equals(n)) {
                        cur = new Line();
                        cur.begin = time(p.getAttributeValue(null, "begin"));
                    } else if ("span".equals(n) && cur != null) {
                        spanDepth++;
                        String b = p.getAttributeValue(null, "begin"), e = p.getAttributeValue(null, "end");
                        if (b != null && e != null) {
                            spanT[0] = time(b);
                            spanT[1] = time(e);
                        }
                    } else if ("br".equals(n) && cur != null) {
                        cur.flush();
                    }
                } else if (ev == XmlPullParser.TEXT && cur != null) {
                    String t = p.getText();
                    if (t != null && !t.isEmpty()) {
                        if (spanDepth == 0) {
                            if (t.trim().isEmpty() || Character.isWhitespace(t.charAt(0))) cur.flush();
                        } else {
                            if (Character.isWhitespace(t.charAt(0))) cur.flush();
                            String tr = t.trim();
                            if (!tr.isEmpty()) {
                                if (cur.cs < 0) cur.cs = spanT[0];
                                cur.ce = spanT[1];
                                cur.cur.append(tr);
                            }
                            if (Character.isWhitespace(t.charAt(t.length() - 1))) cur.flush();
                        }
                    }
                } else if (ev == XmlPullParser.END_TAG) {
                    String n = p.getName();
                    if ("span".equals(n) && cur != null && spanDepth > 0) {
                        spanDepth--;
                    } else if ("p".equals(n) && cur != null) {
                        cur.flush();
                        if (cur.text.length() > 0 && cur.begin >= 0) lines.add(cur);
                        cur = null;
                        spanDepth = 0;
                    }
                }
                ev = p.next();
            }
            if (lines.size() < 2) return null;
            StringBuilder lrc = new StringBuilder(), words = new StringBuilder();
            boolean any = false;
            for (int i = 0; i < lines.size(); i++) {
                Line l = lines.get(i);
                // si los tiempos de las palabras vienen relativos al inicio de la línea, se pasan a absolutos
                if (l.timed && !l.w.isEmpty() && l.begin > 1500 && l.w.get(0)[0] < l.begin - 1000) {
                    for (long[] x : l.w) {
                        x[0] += l.begin;
                        x[1] += l.begin;
                    }
                }
                lrc.append(stamp(l.begin)).append(l.text).append('\n');
                if (i > 0) words.append('\n');
                if (l.timed && !l.w.isEmpty()) {
                    any = true;
                    for (int k = 0; k < l.w.size(); k++) {
                        if (k > 0) words.append(';');
                        words.append(l.w.get(k)[0]).append(',').append(l.w.get(k)[1]);
                    }
                }
            }
            Result r = new Result();
            r.lrc = lrc.toString();
            r.words = any ? words.toString() : null;
            return r;
        } catch (Exception e) {
            return null;
        }
    }
}
