package com.caleb.mimusica;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Locale;
import java.util.concurrent.Callable;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.Future;
import java.util.concurrent.TimeUnit;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Los servicios con letra palabra por palabra que usa Bit Chord, en su mismo orden:
 * lrc.red, BiniLyrics, BetterLyrics, BetterLyrics Portato, LyricsPlus y Unison.
 * Se preguntan a la vez; gana el primero de la lista que traiga tiempos por palabra.
 * Si ninguno los trae, se queda con el primero que tenga tiempos por línea.
 * Los tiempos se guardan tal como los da cada servicio (nada se reparte ni se inventa).
 */
final class Prov {
    private Prov() { }

    static final class Out {
        String lrc;      // [mm:ss.xxx]texto, una por línea
        String words;    // "ini,fin;ini,fin" por línea de la letra (null = sin tiempos por palabra)
        String isrc;     // solo lrc.red
        String src;      // nombre del servicio
        long lastMs;     // el tiempo más tardío que trae

        boolean word() { return words != null && !words.isEmpty(); }
    }

    /** Se pudo hablar con algún servicio (distingue "no la tienen" de "no hay internet"). */
    static volatile boolean reached;

    private static final String UA = "MiMusica/1.0 (+https://github.com/F7NagiX7/mimusica)";

    static String get(String url) {
        HttpURLConnection c = null;
        try {
            c = (HttpURLConnection) new URL(url).openConnection();
            c.setConnectTimeout(4000);
            c.setReadTimeout(7000);
            c.setRequestProperty("User-Agent", UA);
            c.setRequestProperty("Accept", "application/json");
            int code = c.getResponseCode();
            reached = true;
            if (code < 200 || code > 299) return null;
            InputStream in = c.getInputStream();
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] b = new byte[8192];
            int n;
            while ((n = in.read(b)) > 0) {
                out.write(b, 0, n);
                if (out.size() > 4_000_000) break;
            }
            return new String(out.toByteArray(), StandardCharsets.UTF_8);
        } catch (Exception e) {
            return null;
        } finally {
            if (c != null) c.disconnect();
        }
    }

    private static String enc(String s) {
        try {
            return URLEncoder.encode(s == null ? "" : s, "UTF-8");
        } catch (Exception e) {
            return "";
        }
    }

    /* ---------- Tiempos por palabra a partir de trozos con tiempo (sílabas o palabras) ---------- */

    private static final class Run {
        final long s, e;
        final String t;
        Run(long s, long e, String t) { this.s = s; this.e = e; this.t = t; }
    }

    private static final class Ln {
        long t;
        final ArrayList<String> w = new ArrayList<>();
        final ArrayList<long[]> tm = new ArrayList<>();
        String plain;       // línea sin tiempos por palabra
        boolean timed;
    }

    /** Une trozos en palabras: un espacio (al final de uno o al principio del siguiente) separa palabras; sin espacio es la misma palabra. */
    private static void addRuns(Ln ln, List<Run> runs) {
        StringBuilder cur = new StringBuilder();
        long cs = -1, ce = -1;
        boolean inner = false;
        for (Run r : runs) {
            String t = r.t;
            if (t.isEmpty()) continue;
            if (Character.isWhitespace(t.charAt(0)) && cur.length() > 0) {
                ln.w.add(cur.toString());
                ln.tm.add(new long[]{cs, ce});
                cur.setLength(0);
                cs = -1;
            }
            String tr = t.trim();
            if (!tr.isEmpty()) {
                for (int k = 0; k < tr.length(); k++) if (Character.isWhitespace(tr.charAt(k))) inner = true;
                if (cs < 0) cs = r.s;
                ce = r.e;
                cur.append(tr);
            }
            if (Character.isWhitespace(t.charAt(t.length() - 1)) && cur.length() > 0) {
                ln.w.add(cur.toString());
                ln.tm.add(new long[]{cs, ce});
                cur.setLength(0);
                cs = -1;
            }
        }
        if (cur.length() > 0) {
            ln.w.add(cur.toString());
            ln.tm.add(new long[]{cs, ce});
        }
        boolean ok = !ln.w.isEmpty() && !inner;
        for (long[] x : ln.tm) if (x[0] < 0 || x[1] < x[0]) ok = false;
        ln.timed = ok;
    }

    private static Out build(List<Ln> lines, String src) {
        ArrayList<Ln> ls = new ArrayList<>();
        for (Ln l : lines) {
            if (l.timed) {
                long first = l.tm.get(0)[0];
                l.t = Math.min(l.t, first);
            }
            if (l.timed || (l.plain != null && !l.plain.isEmpty())) ls.add(l);
        }
        if (ls.size() < 2) return null;
        Collections.sort(ls, new Comparator<Ln>() {
            @Override public int compare(Ln a, Ln b) { return Long.compare(a.t, b.t); }
        });
        StringBuilder lrc = new StringBuilder(), words = new StringBuilder();
        boolean any = false;
        long last = 0;
        for (int i = 0; i < ls.size(); i++) {
            Ln l = ls.get(i);
            last = Math.max(last, l.t);
            StringBuilder text = new StringBuilder();
            if (i > 0) words.append('\n');
            if (l.timed) {
                any = true;
                for (int k = 0; k < l.w.size(); k++) {
                    if (k > 0) {
                        text.append(' ');
                        words.append(';');
                    }
                    text.append(l.w.get(k));
                    words.append(l.tm.get(k)[0]).append(',').append(l.tm.get(k)[1]);
                    last = Math.max(last, l.tm.get(k)[1]);
                }
            } else {
                text.append(l.plain);
            }
            lrc.append(stamp(l.t)).append(text).append('\n');
        }
        Out o = new Out();
        o.lrc = lrc.toString();
        o.words = any ? words.toString() : null;
        o.src = src;
        o.lastMs = last;
        return o;
    }

    static String stamp(long ms) {
        long m = ms / 60000, s = (ms / 1000) % 60, r = ms % 1000;
        return String.format(Locale.US, "[%02d:%02d.%03d]", m, s, r);
    }

    /* ---------- Formatos ---------- */

    private static final Pattern K_LINE = Pattern.compile("^\\[(\\d{1,8}),(\\d{1,8})\\](.*)$");
    private static final Pattern K_PRE = Pattern.compile("\\((\\d{1,8}),(\\d{1,8})(?:,\\d{1,8})?\\)([^()]*)");
    private static final Pattern K_SUF = Pattern.compile("([^()]*)\\((\\d{1,8}),(\\d{1,8})(?:,\\d{1,8})?\\)");
    private static final Pattern K_CONTENT = Pattern.compile("LyricContent\\s*=\\s*\"([^\"]*)\"", Pattern.CASE_INSENSITIVE);

    private static String decode(String t) {
        if (t.indexOf('&') < 0) return t;
        return t.replace("&apos;", "'").replace("&quot;", "\"").replace("&nbsp;", " ")
                .replace("&lt;", "<").replace("&gt;", ">").replace("&amp;", "&");
    }

    private static String karaokeContent(String raw) {
        Matcher m = K_CONTENT.matcher(raw);
        if (!m.find()) return raw;
        return m.group(1).replace("&quot;", "\"").replace("&apos;", "'").replace("&lt;", "<").replace("&gt;", ">").replace("&amp;", "&");
    }

    /** QQ (QRC) y NetEase (YRC): [inicio,duración] y cada trozo con su (inicio,duración). */
    static boolean looksKaraoke(String raw) {
        for (String line : karaokeContent(raw).split("\n")) {
            Matcher m = K_LINE.matcher(line.trim());
            if (m.matches() && (K_PRE.matcher(m.group(3)).find() || K_SUF.matcher(m.group(3)).find())) return true;
        }
        return false;
    }

    static Out parseKaraoke(String raw, String src) {
        ArrayList<Ln> out = new ArrayList<>();
        for (String line : karaokeContent(raw).split("\n")) {
            Matcher m = K_LINE.matcher(line.trim());
            if (!m.matches()) continue;
            long ls = Long.parseLong(m.group(1));
            String body = m.group(3);
            ArrayList<Run> pre = new ArrayList<>(), suf = new ArrayList<>();
            int pl = 0, sl = 0;
            Matcher p = K_PRE.matcher(body);
            while (p.find()) {
                long s = Long.parseLong(p.group(1));
                String t = decode(p.group(3));
                pre.add(new Run(s, s + Long.parseLong(p.group(2)), t));
                pl += t.length();
            }
            Matcher q = K_SUF.matcher(body);
            while (q.find()) {
                long s = Long.parseLong(q.group(2));
                String t = decode(q.group(1));
                suf.add(new Run(s, s + Long.parseLong(q.group(3)), t));
                sl += t.length();
            }
            Ln ln = new Ln();
            ln.t = ls;
            addRuns(ln, pl >= sl ? pre : suf);
            if (ln.w.isEmpty()) continue;
            out.add(ln);
        }
        return build(out, src);
    }

    private static final Pattern E_LINE = Pattern.compile("^\\[(\\d{1,3}):(\\d{2})[.:](\\d{2,3})\\](.*)$");
    private static final Pattern E_WORD = Pattern.compile("<(\\d{1,3}):(\\d{2})[.:](\\d{2,3})>([^<]*)");

    private static long stampMs(String m, String s, String f) {
        long fr = f.length() == 3 ? Long.parseLong(f) : Long.parseLong(f) * 10;
        return Long.parseLong(m) * 60000 + Long.parseLong(s) * 1000 + fr;
    }

    /** LRC "mejorado": [mm:ss.xx] <mm:ss.xx>palabra <mm:ss.xx>palabra. Devuelve null si no trae tiempos por palabra. */
    static Out parseEnhanced(String lrc, String src) {
        ArrayList<long[]> starts = new ArrayList<>();
        ArrayList<String> bodies = new ArrayList<>();
        boolean anyWord = false;
        for (String line : lrc.split("\n")) {
            Matcher m = E_LINE.matcher(line.trim());
            if (!m.matches()) continue;
            starts.add(new long[]{stampMs(m.group(1), m.group(2), m.group(3))});
            bodies.add(m.group(4));
            if (E_WORD.matcher(m.group(4)).find()) anyWord = true;
        }
        if (!anyWord) return null;
        ArrayList<Ln> out = new ArrayList<>();
        for (int i = 0; i < starts.size(); i++) {
            Ln ln = new Ln();
            ln.t = starts.get(i)[0];
            Matcher w = E_WORD.matcher(bodies.get(i));
            ArrayList<long[]> st = new ArrayList<>();
            ArrayList<String> tx = new ArrayList<>();
            while (w.find()) {
                st.add(new long[]{stampMs(w.group(1), w.group(2), w.group(3))});
                tx.add(decode(w.group(4)));
            }
            if (st.isEmpty()) {
                String plain = decode(bodies.get(i)).trim();
                if (plain.isEmpty()) continue;
                ln.plain = plain;
                out.add(ln);
                continue;
            }
            long lineEnd = i + 1 < starts.size() ? starts.get(i + 1)[0] : st.get(st.size() - 1)[0] + 800;
            ArrayList<Run> runs = new ArrayList<>();
            for (int k = 0; k < st.size(); k++) {
                long e = k + 1 < st.size() ? st.get(k + 1)[0] : lineEnd;
                runs.add(new Run(st.get(k)[0], e, tx.get(k)));
            }
            addRuns(ln, runs);
            if (ln.w.isEmpty()) continue;
            out.add(ln);
        }
        return build(out, src);
    }

    /** LRC normal: solo el tiempo de cada línea. */
    static Out parseLineLrc(String lrc, String src) {
        ArrayList<Ln> out = new ArrayList<>();
        for (String line : lrc.split("\n")) {
            Matcher m = E_LINE.matcher(line.trim());
            if (!m.matches()) continue;
            String t = decode(m.group(4)).trim();
            if (t.isEmpty()) continue;
            Ln ln = new Ln();
            ln.t = stampMs(m.group(1), m.group(2), m.group(3));
            ln.plain = t;
            out.add(ln);
        }
        return build(out, src);
    }

    /** LyricsPlus: {"lyrics":[{"time","duration","text","syllabus":[{"time","duration","text"}]}]}. */
    static Out parsePlus(String body, String src) {
        try {
            JSONArray a = new JSONObject(body).optJSONArray("lyrics");
            if (a == null) return null;
            ArrayList<Ln> out = new ArrayList<>();
            for (int i = 0; i < a.length(); i++) {
                JSONObject o = a.optJSONObject(i);
                if (o == null || !o.has("time")) continue;
                Ln ln = new Ln();
                ln.t = o.optLong("time");
                JSONArray sy = o.optJSONArray("syllabus");
                ArrayList<Run> runs = new ArrayList<>();
                if (sy != null) {
                    for (int k = 0; k < sy.length(); k++) {
                        JSONObject y = sy.optJSONObject(k);
                        if (y == null || !y.has("time") || y.isNull("text")) continue;
                        long s = y.optLong("time");
                        runs.add(new Run(s, s + y.optLong("duration", 0), y.optString("text")));
                    }
                }
                if (!runs.isEmpty()) {
                    addRuns(ln, runs);
                    if (ln.w.isEmpty()) continue;
                } else {
                    String t = o.isNull("text") ? "" : o.optString("text").trim();
                    if (t.isEmpty()) continue;
                    ln.plain = t;
                }
                out.add(ln);
            }
            return build(out, src);
        } catch (Exception e) {
            return null;
        }
    }

    private static final String[] KEYS = {"ttml", "ttmlContent", "lyrics", "lrc", "content", "text", "plainLyrics",
            "syncedLyrics", "line", "lines", "lyric", "data", "result", "response"};

    /** Algunos servicios envuelven la letra en uno o dos JSON: se saca el texto de dentro. */
    static String unwrap(String raw) {
        String v = raw.replace("\uFEFF", "").trim();
        if (v.isEmpty()) return null;
        // solo es un JSON si lo parece de punta a punta ("[1000,500]texto" de QRC o "[00:01.00]texto" de LRC no lo son)
        boolean obj = v.startsWith("{") && v.endsWith("}");
        boolean arr = v.startsWith("[") && v.endsWith("]") && v.length() > 1 && "{\"[".indexOf(v.substring(1).trim().charAt(0)) >= 0;
        if (!(obj || arr)) return v;
        try {
            Object j = v.startsWith("{") ? new JSONObject(v) : new JSONArray(v);
            String r = extract(j);
            return r == null || r.trim().isEmpty() ? null : r.trim();
        } catch (Exception e) {
            return v;
        }
    }

    private static String extract(Object o) {
        if (o instanceof String) {
            String t = ((String) o).trim();
            if (t.startsWith("{") || t.startsWith("[")) {
                try {
                    String n = extract(t.startsWith("{") ? new JSONObject(t) : new JSONArray(t));
                    if (n != null) return n;
                } catch (Exception ignored) { }
            }
            return t;
        }
        if (o instanceof JSONArray) {
            JSONArray a = (JSONArray) o;
            StringBuilder sb = new StringBuilder();
            for (int i = 0; i < a.length(); i++) {
                String x = extract(a.opt(i));
                if (x != null && !x.isEmpty()) sb.append(sb.length() > 0 ? "\n" : "").append(x);
            }
            return sb.length() == 0 ? null : sb.toString();
        }
        if (o instanceof JSONObject) {
            JSONObject j = (JSONObject) o;
            if (j.optBoolean("isError", false) || (j.has("ok") && !j.optBoolean("ok", true))) return null;
            if (j.has("error") && !j.isNull("error") && !"false".equals(String.valueOf(j.opt("error"))) && !String.valueOf(j.opt("error")).isEmpty()) return null;
            for (String k : KEYS) {
                if (!j.has(k) || j.isNull(k)) continue;
                String x = extract(j.opt(k));
                if (x != null) return x;
            }
        }
        return null;
    }

    /** Lee lo que devuelva un servicio sea cual sea su formato (TTML, QRC/YRC, LRC mejorado, LRC por línea). */
    static Out parseContent(String raw, String src) {
        String c = unwrap(raw);
        if (c == null) return null;
        if (c.contains("&lt;tt")) c = c.replace("&lt;", "<").replace("&gt;", ">").replace("&quot;", "\"").replace("&#39;", "'").replace("&apos;", "'").replace("&amp;", "&");
        Out o;
        if (Pattern.compile("<tt(\\s|>)", Pattern.CASE_INSENSITIVE).matcher(c).find() || c.toLowerCase(Locale.ROOT).contains("http://www.w3.org/ns/ttml")) {
            LrcRed.Result r = LrcRed.fromTtml(c);
            if (r == null) return null;
            o = new Out();
            o.lrc = r.lrc;
            o.words = r.words == null || r.words.replace("\n", "").replace(";", "").replace(",", "").trim().isEmpty() ? null : r.words;
            o.src = src;
            o.lastMs = lastOf(r.lrc);
            return o;
        }
        if (looksKaraoke(c)) return parseKaraoke(c, src);
        if (c.trim().startsWith("<")) return null;
        o = parseEnhanced(c, src);
        if (o != null) return o;
        return parseLineLrc(c, src);
    }

    private static long lastOf(String lrc) {
        long last = 0;
        Matcher m = Pattern.compile("^\\[(\\d{1,3}):(\\d{2})[.:](\\d{2,3})\\]", Pattern.MULTILINE).matcher(lrc);
        while (m.find()) last = Math.max(last, stampMs(m.group(1), m.group(2), m.group(3)));
        return last;
    }

    /* ---------- Servicios ---------- */

    private static String norm(String s) {
        return s == null ? "" : s.toLowerCase(Locale.ROOT).replaceAll("[^\\p{L}\\p{N}]+", "");
    }

    private static boolean like(String a, String b) {
        String x = norm(a), y = norm(b);
        if (x.isEmpty() || y.isEmpty()) return true;
        return x.equals(y) || (x.length() >= 3 && y.contains(x)) || (y.length() >= 3 && x.contains(y));
    }

    static Out bini(String title, String artist, String album, long durMs) {
        String u = "https://lyrics-api.binimum.org/?track=" + enc(title) + "&artist=" + enc(artist)
                + (album != null && !album.isEmpty() ? "&album=" + enc(album) : "")
                + (durMs >= 1000 ? "&duration=" + (durMs / 1000) : "");
        String body = get(u);
        if (body == null) return null;
        try {
            JSONArray a = new JSONObject(body).optJSONArray("results");
            if (a == null) return null;
            for (int i = 0; i < a.length() && i < 10; i++) {
                JSONObject h = a.optJSONObject(i);
                if (h == null || h.optString("lyricsUrl").isEmpty()) continue;
                if (!like(title, h.optString("track_name")) || !like(artist, h.optString("artist_name"))) continue;
                int d = h.optInt("duration", 0);
                if (d > 0 && durMs > 0 && Math.abs(d - durMs / 1000.0) > 4) continue;
                String ttml = get(h.optString("lyricsUrl"));
                if (ttml == null) continue;
                Out o = parseContent(ttml, "BiniLyrics");
                if (o != null) return o;
            }
        } catch (Exception ignored) { }
        return null;
    }

    static Out better(String title, String artist, String album, long durMs, boolean qq) {
        String u = "https://lyrics-api.boidu.dev/" + (qq ? "qq/" : "") + "getLyrics?s=" + enc(title) + "&a=" + enc(artist)
                + (durMs >= 1000 ? "&d=" + (durMs / 1000) : "")
                + (album != null && !album.isEmpty() ? "&al=" + enc(album) : "");
        String body = get(u);
        return body == null ? null : parseContent(body, qq ? "BetterLyrics Portato" : "BetterLyrics");
    }

    private static final String[] PLUS = {"https://lyricsplus.prjktla.my.id", "https://lyricsplus.atomix.one",
            "https://lyricsplus.binimum.org", "https://lyricsplus.prjktla.workers.dev",
            "https://lyricsplus-seven.vercel.app", "https://lyrics-plus-backend.vercel.app"};

    static Out plus(final String title, final String artist, final String album, final long durMs) {
        final String q = "/v2/lyrics/get?title=" + enc(title) + "&artist=" + enc(artist)
                + (durMs >= 1000 ? "&duration=" + (durMs / 1000) : "")
                + (album != null && !album.isEmpty() ? "&album=" + enc(album) : "");
        ExecutorService ex = Executors.newFixedThreadPool(PLUS.length);
        try {
            ArrayList<Future<Out>> fs = new ArrayList<>();
            for (final String host : PLUS) {
                fs.add(ex.submit(new Callable<Out>() {
                    @Override public Out call() {
                        String b = get(host + q);
                        return b == null ? null : parsePlus(b, "LyricsPlus");
                    }
                }));
            }
            long deadline = System.currentTimeMillis() + 9000;
            boolean[] done = new boolean[fs.size()];
            int left = fs.size();
            while (left > 0 && System.currentTimeMillis() < deadline) {   // el primero que conteste con algo útil
                for (int i = 0; i < fs.size(); i++) {
                    if (done[i] || !fs.get(i).isDone()) continue;
                    done[i] = true;
                    left--;
                    try {
                        Out o = fs.get(i).get();
                        if (o != null) return o;
                    } catch (Exception ignored) { }
                }
                try { Thread.sleep(40); } catch (InterruptedException e) { break; }
            }
            return null;
        } finally {
            ex.shutdownNow();
        }
    }

    static Out unison(String title, String artist, String album, long durMs) {
        String u = "https://unison.boidu.dev/lyrics?song=" + enc(title) + "&artist=" + enc(artist)
                + (album != null && !album.isEmpty() ? "&album=" + enc(album) : "")
                + (durMs >= 1000 ? "&duration=" + (durMs / 1000) : "");
        String body = get(u);
        if (body == null) return null;
        try {
            JSONObject j = new JSONObject(body);
            if (!j.optBoolean("success", false)) return null;
            JSONObject d = j.optJSONObject("data");
            if (d == null) return null;
            if ("plain".equalsIgnoreCase(d.optString("syncType"))) return null;   // sin tiempos
            String text = d.optString("lyrics", "");
            if (text.trim().isEmpty()) return null;
            return parseContent(text, "Unison");
        } catch (Exception e) {
            return null;
        }
    }

    /** Los tiempos de la letra no pueden pasarse de la duración de la canción (si se pasan, es otra versión). */
    private static boolean plausible(Out o, long durMs) {
        return durMs <= 0 || o.lastMs <= 0 || o.lastMs <= durMs + 6000;
    }

    /** KuGou (como en BitChord): busca la canción por nombre, pide candidatos de letra por su huella y baja el LRC por líneas. */
    static Out kugou(String title, String artist, String album, long durMs) {
        try {
            String kw = strip(title) + " - " + strip(artist) + (album != null && !album.isEmpty() ? " " + album : "");
            int secs = (int) (durMs / 1000);
            String body = get("https://mobileservice.kugou.com/api/v3/search/song?version=9108&plat=0&pagesize=8&showtype=0&keyword=" + enc(kw));
            String id = null, key = null;
            if (body != null) {
                JSONArray info = new JSONObject(body).optJSONObject("data") == null ? null : new JSONObject(body).getJSONObject("data").optJSONArray("info");
                ArrayList<JSONObject> c = new ArrayList<>();
                for (int i = 0; info != null && i < info.length(); i++) {
                    JSONObject o = info.optJSONObject(i);
                    if (o != null && (secs <= 0 || Math.abs(o.optInt("duration", -1) - secs) <= 8)) c.add(o);
                }
                final int fs = secs;
                java.util.Collections.sort(c, new java.util.Comparator<JSONObject>() {
                    @Override public int compare(JSONObject x, JSONObject y) {
                        return Integer.compare(Math.abs(x.optInt("duration") - fs), Math.abs(y.optInt("duration") - fs));
                    }
                });
                for (JSONObject o : c) {
                    String lb = get("https://lyrics.kugou.com/search?ver=1&man=yes&client=pc&hash=" + enc(o.optString("hash")));
                    JSONArray cs = lb == null ? null : new JSONObject(lb).optJSONArray("candidates");
                    if (cs != null && cs.length() > 0) { id = cs.getJSONObject(0).optString("id"); key = cs.getJSONObject(0).optString("accesskey"); break; }
                }
            }
            if (id == null) {
                String lb = get("https://lyrics.kugou.com/search?ver=1&man=yes&client=pc&keyword=" + enc(kw) + (secs > 0 ? "&duration=" + (secs * 1000L) : ""));
                JSONArray cs = lb == null ? null : new JSONObject(lb).optJSONArray("candidates");
                if (cs == null || cs.length() == 0) return null;
                id = cs.getJSONObject(0).optString("id");
                key = cs.getJSONObject(0).optString("accesskey");
            }
            String dl = get("https://lyrics.kugou.com/download?fmt=lrc&charset=utf8&client=pc&ver=1&id=" + enc(id) + "&accesskey=" + enc(key));
            if (dl == null) return null;
            String content = new JSONObject(dl).optString("content", "");
            if (content.isEmpty()) return null;
            String lrc = new String(android.util.Base64.decode(content, android.util.Base64.DEFAULT), "UTF-8");
            lrc = stripCredits(lrc.replace("\r", ""));
            if (lrc.isEmpty() || lrc.contains("纯音乐")) return null;      // "música pura, disfrútala": no es letra
            return parseLineLrc(lrc, "KuGou");
        } catch (Exception e) {
            return null;
        }
    }

    private static String strip(String s) {
        String r = s.replaceAll("[(（].*?[)）]", "").trim();
        return r.isEmpty() ? s : r;
    }

    private static final Pattern K_STAMPED = Pattern.compile("^\\[\\d{2}:\\d{2}\\.\\d{2,3}\\].*$");
    private static final Pattern K_CREDIT = Pattern.compile("^.+\\][^\\[]+[:：].+$");

    /** KuGou abre y cierra con líneas de créditos (compositor, letrista…) con tiempo real: se cortan como hace BitChord. */
    private static String stripCredits(String lrc) {
        ArrayList<String> l = new ArrayList<>();
        for (String x : lrc.split("\n")) if (K_STAMPED.matcher(x).matches()) l.add(x);
        if (l.isEmpty()) return "";
        int headLimit = Math.min(30, l.size() - 1), headCut = 0;
        for (int i = headLimit; i >= 0; i--) if (K_CREDIT.matcher(l.get(i)).matches()) { headCut = i + 1; break; }
        ArrayList<String> body = new ArrayList<>(l.subList(headCut, l.size()));
        int tailLimit = Math.min(30, body.size() - 1), tailCut = 0;
        for (int i = 0; i <= tailLimit; i++) if (K_CREDIT.matcher(body.get(body.size() - 1 - i)).matches()) { tailCut = i + 1; break; }
        StringBuilder sb = new StringBuilder();
        for (int i = 0; i < body.size() - tailCut; i++) sb.append(body.get(i)).append('\n');
        return sb.toString();
    }

    static volatile List<String> cur = new ArrayList<>(java.util.Arrays.asList("lrcred", "bini", "better", "portato", "plus", "unison", "kugou"));
    static final String[] PKEYS = {"lrcred", "bini", "better", "portato", "plus", "unison", "kugou"};
    static final String[] NAMES = {"lrc.red", "BiniLyrics", "BetterLyrics", "BetterLyrics Portato", "LyricsPlus", "Unison", "KuGou"};

    /** Orden guardado (como en los Ajustes de BitChord); lo que falte se añade al final en el orden de fábrica. */
    static ArrayList<String> order(android.content.Context c) {
        ArrayList<String> o = new ArrayList<>();
        String sv = c.getSharedPreferences("mimusica", android.content.Context.MODE_PRIVATE).getString("provorder", "");
        for (String k : sv.split(",")) {
            for (String d : PKEYS) if (d.equals(k) && !o.contains(k)) o.add(k);
        }
        for (String d : PKEYS) if (!o.contains(d)) o.add(d);
        return o;
    }

    static String nameOf(String key) {
        for (int i = 0; i < PKEYS.length; i++) if (PKEYS[i].equals(key)) return NAMES[i];
        return key;
    }

    /**
     * Como BitChord: los siete servicios se preguntan a la vez, pero las respuestas se toman EN ORDEN de prioridad.
     * Gana el primero de la lista con tiempos por palabra; si ninguno, el primero con tiempos por línea.
     */
    static Out race(final String title, final String artist, final String album, final long durMs, Callable<Out> lrcred, List<String> order) {
        reached = false;
        ExecutorService ex = Executors.newFixedThreadPool(7);
        try {
            java.util.HashMap<String, Future<Out>> fs = new java.util.HashMap<>();
            fs.put("lrcred", ex.submit(safe(lrcred)));
            fs.put("bini", ex.submit(safe(new Callable<Out>() { @Override public Out call() { return bini(title, artist, album, durMs); } })));
            fs.put("better", ex.submit(safe(new Callable<Out>() { @Override public Out call() { return better(title, artist, album, durMs, false); } })));
            fs.put("portato", ex.submit(safe(new Callable<Out>() { @Override public Out call() { return better(title, artist, album, durMs, true); } })));
            fs.put("plus", ex.submit(safe(new Callable<Out>() { @Override public Out call() { return plus(title, artist, album, durMs); } })));
            fs.put("unison", ex.submit(safe(new Callable<Out>() { @Override public Out call() { return unison(title, artist, album, durMs); } })));
            fs.put("kugou", ex.submit(safe(new Callable<Out>() { @Override public Out call() { return kugou(title, artist, album, durMs); } })));
            long deadline = System.currentTimeMillis() + 14000;
            Out line = null;
            for (String k : order) {
                Future<Out> f = fs.get(k);
                if (f == null) continue;
                Out o = null;
                try {
                    o = f.get(Math.max(1, deadline - System.currentTimeMillis()), TimeUnit.MILLISECONDS);
                } catch (Exception ignored) { }
                if (o == null || !plausible(o, durMs)) continue;
                if (o.word()) return o;
                if (line == null) line = o;
            }
            return line;
        } finally {
            ex.shutdownNow();
        }
    }

    private static Callable<Out> safe(final Callable<Out> c) {
        return new Callable<Out>() {
            @Override public Out call() {
                try {
                    return c.call();
                } catch (Throwable t) {
                    return null;
                }
            }
        };
    }
}
