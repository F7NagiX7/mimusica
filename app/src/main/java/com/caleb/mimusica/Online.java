package com.caleb.mimusica;

import org.json.JSONArray;
import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;
import java.text.Normalizer;
import java.util.Locale;
import java.util.regex.Pattern;

/**
 * Busca la letra en varios servicios gratuitos y sin clave, uno tras otro:
 * LRCLIB (con tiempos), NetEase (con tiempos, muy completo en música latina y asiática)
 * y lyrics.ovh (solo texto, último recurso). Ningún servicio las tiene todas, por eso son varios.
 */
final class Online {
    private Online() { }

    private static final String LRC = "https://lrclib.net/api/";
    private static final Pattern STAMP = Pattern.compile("\\[\\d{1,3}:\\d{2}");

    /* ---------- Limpieza de nombres (los metadatos suelen venir sucios) ---------- */

    static String cleanTitle(String s) {
        if (s == null) return "";
        String o = s;
        s = s.replace('_', ' ');
        s = s.replaceFirst("^\\d{1,3}\\s*[-._)]\\s*", "");
        s = s.replaceAll("[\\(\\[\\{].*?[\\)\\]\\}]", " ");
        s = s.replaceAll("(?i)\\b(official|oficial|lyrics?|letra|videoclip|video clip|lyric video)\\b.*$", " ");
        s = s.replaceAll("(?i)\\s+(ft\\.?|feat\\.?|featuring)\\s+.*$", " ");
        s = s.replaceAll("(?i)www\\.\\S+|\\S+\\.(com|net|org|info)\\b", " ");
        s = s.replaceAll("\\s+", " ").trim();
        s = s.replaceAll("^[\\-–—\\s]+|[\\-–—\\s]+$", "");
        return s.isEmpty() ? o.trim() : s;
    }

    static String cleanArtist(String s) {
        if (s == null) return "";
        if (s.equals("<unknown>") || s.equals("Artista desconocido")) return "";
        s = s.replace('_', ' ');
        String[] p = s.split("(?i)\\s*(,|&|;|\\bfeat\\.?\\s|\\bft\\.?\\s|\\bx\\b|\\band\\b)\\s*");
        return p.length > 0 ? p[0].trim() : s.trim();
    }

    private static String norm(String s) {
        if (s == null) return "";
        String n = Normalizer.normalize(s, Normalizer.Form.NFD).replaceAll("\\p{M}", "");
        return n.toLowerCase(Locale.ROOT).replaceAll("[^\\p{L}\\p{N}]+", " ").trim();
    }

    private static boolean like(String a, String b) {
        String x = norm(a), y = norm(b);
        if (x.isEmpty() || y.isEmpty()) return true;
        return x.equals(y) || (x.length() >= 3 && y.contains(x)) || (y.length() >= 3 && x.contains(y));
    }

    private static boolean synced(String t) {
        return t != null && STAMP.matcher(t).find();
    }

    /* ---------- Búsqueda ---------- */

    /** Tiempos por palabra de la última búsqueda (solo si la letra vino de lrc.red); null si no hay. */
    static String lastWords, lastIsrc;
    /** De dónde salió la última letra ("lrc.red", "Better Lyrics" u otra) y con qué detalle de tiempos (Ttml.LEVEL_*). */
    static String lastSource = "";
    static int lastLevel = Ttml.LEVEL_NONE;

    private static String best; // letra sin tiempos de reserva (mientras se busca una con tiempos)

    /** Devuelve la letra (con tiempos si alguien la tiene) o null. Lanza IOException si no hubo internet. */
    static String find(String rawTitle, String rawArtist, long durMs) throws IOException {
        return find(rawTitle, rawArtist, "", durMs);
    }

    /** Los tiempos de la letra no pueden pasarse de la duración de la canción (si pasan, es otra versión). */
    private static boolean plausible(long lastMs, long durMs) {
        return durMs <= 0 || lastMs <= 0 || lastMs <= durMs + 6000;
    }

    static synchronized String find(String rawTitle, String rawArtist, String album, long durMs) throws IOException {
        best = null;
        lastWords = null;
        lastIsrc = null;
        lastSource = "";
        lastLevel = Ttml.LEVEL_NONE;
        LrcRed.Result lineCand = null;
        BetterLyrics.Result lineCandB = null;
        BetterLyrics.note = "";
        String title = cleanTitle(rawTitle);
        String artist = cleanArtist(rawArtist);
        int dash = title.indexOf(" - ");               // "Artista - Título" metido en el título
        if (dash > 0 && dash < title.length() - 3) {
            String left = title.substring(0, dash).trim(), right = title.substring(dash + 3).trim();
            if (artist.isEmpty()) {
                artist = cleanArtist(left);
                title = right;
            } else if (like(left, artist)) {
                title = right;
            } else if (like(right, artist)) {   // "Título - Artista"
                title = left;
            }
        }
        double want = durMs / 1000.0;
        boolean answered = false;
        IOException last = null;
        String r;

        String[] steps = {"lrcred", "better", "lrcget", "lrcsearch", "netease", "ovh"};
        for (String step : steps) {
            try {
                switch (step) {
                    case "lrcred": {
                        LrcRed.Result lr = LrcRed.find(title, artist, want);
                        r = null;
                        if (lr != null && !plausible(lr.lastMs, durMs)) {
                            LrcRed.note = "sus tiempos pasan de la duración de la canción";
                            lr = null;
                        }
                        if (lr != null) {
                            if (lr.level >= Ttml.LEVEL_WORD) {   // palabra o sílaba: la mejor opción, se usa tal cual
                                lastWords = lr.words;
                                lastIsrc = lr.isrc;
                                lastSource = "lrc.red";
                                lastLevel = lr.level;
                                return lr.lrc;
                            }
                            lineCand = lr;   // solo por línea: antes se mira si Better Lyrics tiene algo más fino
                        }
                        break;
                    }
                    case "better": {
                        BetterLyrics.Result bl = BetterLyrics.find(title, artist, album == null ? "" : album, durMs);
                        r = null;
                        if (bl != null && !plausible(bl.lastMs, durMs)) {
                            BetterLyrics.note = "sus tiempos pasan de la duración de la canción";
                            bl = null;
                        }
                        if (bl != null) {
                            if (bl.level >= Ttml.LEVEL_WORD) {
                                lastWords = bl.words;
                                lastIsrc = null;
                                lastSource = "Better Lyrics";
                                lastLevel = bl.level;
                                return bl.lrc;
                            }
                            lineCandB = bl;
                        }
                        break;
                    }
                    case "lrcget":
                        r = lrcGet(rawTitle, rawArtist, want);
                        if (r == null && !artist.isEmpty()) r = lrcGet(title, artist, want);
                        break;
                    case "lrcsearch":
                        r = lrcSearch(title + " " + artist, title, artist, want, false);
                        if (r == null || !synced(r)) {
                            String r2 = lrcSearch(title, title, artist, want, true);
                            if (r2 != null && (r == null || synced(r2))) r = r2;
                        }
                        break;
                    case "netease":
                        r = netease(title + " " + artist, title, artist, want);
                        if (r == null) r = netease(title, title, artist, want);
                        break;
                    default:
                        r = artist.isEmpty() ? null : ovh(artist, title);
                        break;
                }
                answered = true;
            } catch (IOException e) {
                last = e;
                r = null;
                if (step.equals("lrcred")) LrcRed.note = "error " + e.getMessage();
                if (step.equals("better")) BetterLyrics.note = "error " + e.getMessage();
            }
            if (step.equals("better")) {   // ninguna de las dos tiene palabra por palabra: se queda la de línea (lrc.red primero)
                if (lineCand != null) {
                    lastWords = null;
                    lastIsrc = lineCand.isrc;
                    lastSource = "lrc.red";
                    lastLevel = Ttml.LEVEL_LINE;
                    return lineCand.lrc;
                }
                if (lineCandB != null) {
                    lastWords = null;
                    lastSource = "Better Lyrics";
                    lastLevel = Ttml.LEVEL_LINE;
                    return lineCandB.lrc;
                }
            }
            if (r != null) {
                if (synced(r)) {
                    lastSource = "otro servicio";
                    lastLevel = Ttml.LEVEL_LINE;
                    return r;
                }
                if (best == null) best = r;
            }
        }
        if (best != null) return best;
        if (!answered && last != null) throw last;
        return null;
    }

    private static String pick(JSONObject o) {
        String sy = o.isNull("syncedLyrics") ? "" : o.optString("syncedLyrics", "");
        if (!sy.trim().isEmpty()) return sy;
        String pl = o.isNull("plainLyrics") ? "" : o.optString("plainLyrics", "");
        return pl.trim().isEmpty() ? null : pl;
    }

    private static String lrcGet(String title, String artist, double want) throws IOException {
        if (artist == null || artist.isEmpty() || title == null || title.isEmpty()) return null;
        String u = LRC + "get?track_name=" + enc(title) + "&artist_name=" + enc(artist)
                + (want > 0 ? "&duration=" + Math.round(want) : "");
        String body = get(u, null);
        if (body == null) return null;
        try {
            return pick(new JSONObject(body));
        } catch (Exception e) {
            return null;
        }
    }

    private static String lrcSearch(String q, String title, String artist, double want, boolean strictArtist) throws IOException {
        String body = get(LRC + "search?q=" + enc(q.trim()), null);
        if (body == null) return null;
        try {
            JSONArray a = new JSONArray(body);
            String bs = null, bp = null;
            double bsd = 1e9, bpd = 1e9;
            for (int i = 0; i < a.length() && i < 20; i++) {
                JSONObject o = a.getJSONObject(i);
                if (!like(o.optString("trackName", ""), title)) continue;
                if (!artist.isEmpty() && !like(o.optString("artistName", ""), artist)) continue;
                double d = o.optDouble("duration", 0);
                double diff = (want > 0 && d > 0) ? Math.abs(d - want) : 0;
                if (diff > 12) continue;
                String sy = o.isNull("syncedLyrics") ? "" : o.optString("syncedLyrics", "");
                String pl = o.isNull("plainLyrics") ? "" : o.optString("plainLyrics", "");
                if (!sy.trim().isEmpty() && diff < bsd) { bs = sy; bsd = diff; }
                if (!pl.trim().isEmpty() && diff < bpd) { bp = pl; bpd = diff; }
            }
            return bs != null ? bs : bp;
        } catch (Exception e) {
            return null;
        }
    }

    private static String netease(String q, String title, String artist, double want) throws IOException {
        String body = get("https://music.163.com/api/search/get/web?csrf_token=&hlpretag=&hlposttag=&type=1&offset=0&total=true&limit=8&s="
                + enc(q.trim()), "https://music.163.com");
        if (body == null) return null;
        try {
            JSONObject res = new JSONObject(body).optJSONObject("result");
            if (res == null) return null;
            JSONArray songs = res.optJSONArray("songs");
            if (songs == null) return null;
            long bestId = -1;
            double bestDiff = 1e9;
            for (int i = 0; i < songs.length(); i++) {
                JSONObject s = songs.getJSONObject(i);
                if (!like(s.optString("name", ""), title)) continue;
                if (!artist.isEmpty()) {
                    boolean ok = false;
                    JSONArray ars = s.optJSONArray("artists");
                    for (int k = 0; ars != null && k < ars.length(); k++) {
                        if (like(ars.getJSONObject(k).optString("name", ""), artist)) ok = true;
                    }
                    if (!ok) continue;
                }
                double d = s.optDouble("duration", 0) / 1000.0;
                double diff = (want > 0 && d > 0) ? Math.abs(d - want) : 0;
                if (diff > 12) continue;
                if (diff < bestDiff) {
                    bestDiff = diff;
                    bestId = s.optLong("id", -1);
                }
            }
            if (bestId < 0) return null;
            String lb = get("https://music.163.com/api/song/lyric?lv=1&kv=1&tv=-1&id=" + bestId, "https://music.163.com");
            if (lb == null) return null;
            JSONObject lo = new JSONObject(lb).optJSONObject("lrc");
            String lrc = lo == null ? "" : lo.optString("lyric", "");
            return lrc.trim().length() > 40 ? lrc : null;
        } catch (Exception e) {
            return null;
        }
    }

    private static String ovh(String artist, String title) throws IOException {
        String u = "https://api.lyrics.ovh/v1/" + enc(artist).replace("+", "%20") + "/" + enc(title).replace("+", "%20");
        String body = get(u, null);
        if (body == null) return null;
        try {
            String l = new JSONObject(body).optString("lyrics", "");
            return l.trim().length() > 40 ? l : null;
        } catch (Exception e) {
            return null;
        }
    }

    /** Busca el género de una canción en iTunes por título y artista. Devuelve null si no hay un resultado que coincida. */
    static String genre(String rawTitle, String rawArtist) throws IOException {
        String title = cleanTitle(rawTitle), artist = cleanArtist(rawArtist);
        if (title.isEmpty()) return null;
        IOException fail = null;
        String g = null;
        try { g = genreBrainz(title, artist); } catch (IOException e) { fail = e; }          // el más específico (indie pop, bedroom pop…)
        if (g == null) try { g = genreItunes(title, artist); } catch (IOException e) { fail = e; }
        if (g == null) try { g = genreDeezer(title, artist); } catch (IOException e) { fail = e; }
        if (g == null && fail != null) throw fail;   // si todas fallaron por falta de conexión, se avisa
        return g;
    }

    /** Deezer: la canción trae su álbum y el álbum trae el género. */
    private static String genreDeezer(String title, String artist) throws IOException {
        String body = get("https://api.deezer.com/search?limit=8&q=" + enc((artist.isEmpty() ? "" : "artist:\"" + artist + "\" ") + "track:\"" + title + "\""), null);
        if (body == null) return null;
        try {
            JSONArray rs = new JSONObject(body).optJSONArray("data");
            if (rs == null) return null;
            for (int i = 0; i < rs.length(); i++) {
                JSONObject o = rs.getJSONObject(i);
                if (!like(title, o.optString("title"))) continue;
                JSONObject ar = o.optJSONObject("artist");
                if (!artist.isEmpty() && ar != null && !like(artist, ar.optString("name"))) continue;
                JSONObject al = o.optJSONObject("album");
                if (al == null || al.optLong("id", 0) == 0) continue;
                String ab = get("https://api.deezer.com/album/" + al.optLong("id"), null);
                if (ab == null) continue;
                JSONObject gs = new JSONObject(ab).optJSONObject("genres");
                JSONArray ga = gs == null ? null : gs.optJSONArray("data");
                if (ga != null && ga.length() > 0) {
                    String n = ga.getJSONObject(0).optString("name", "").trim();
                    if (!n.isEmpty()) return n;
                }
            }
        } catch (org.json.JSONException e) {
            return null;
        }
        return null;
    }

    /** MusicBrainz: etiquetas que la comunidad le pone a la canción o al artista (la más votada). */
    private static String genreBrainz(String title, String artist) throws IOException {
        String q = "recording:\"" + title + "\"" + (artist.isEmpty() ? "" : " AND artist:\"" + artist + "\"");
        String body = get("https://musicbrainz.org/ws/2/recording/?fmt=json&limit=5&query=" + enc(q), null);
        if (body == null) return null;
        try {
            JSONArray rs = new JSONObject(body).optJSONArray("recordings");
            if (rs == null) return null;
            for (int i = 0; i < rs.length(); i++) {
                JSONObject o = rs.getJSONObject(i);
                if (!like(title, o.optString("title"))) continue;
                String best = null;
                int bc = -1;
                JSONArray ac = o.optJSONArray("artist-credit");           // primero los géneros del artista (más precisos)
                String aid = ac != null && ac.length() > 0 && ac.getJSONObject(0).optJSONObject("artist") != null
                        ? ac.getJSONObject(0).getJSONObject("artist").optString("id", "") : "";
                if (!aid.isEmpty() && (artist.isEmpty() || like(artist, ac.getJSONObject(0).optString("name")))) {
                    try { Thread.sleep(1100); } catch (InterruptedException ignored) { }   // MusicBrainz pide máximo 1 consulta por segundo
                    String ab = get("https://musicbrainz.org/ws/2/artist/" + aid + "?inc=genres&fmt=json", null);
                    if (ab != null) {
                        JSONArray ga = new JSONObject(ab).optJSONArray("genres");
                        if (ga != null) for (int k = 0; k < ga.length(); k++) {
                            JSONObject x = ga.getJSONObject(k);
                            if (x.optInt("count", 0) > bc) {
                                bc = x.optInt("count", 0);
                                best = x.optString("name", "");
                            }
                        }
                    }
                }
                if (best != null && !best.isEmpty()) return best.substring(0, 1).toUpperCase(Locale.ROOT) + best.substring(1);
                bc = -1;
                JSONArray tg = o.optJSONArray("tags");
                if (tg != null) for (int k = 0; k < tg.length(); k++) {
                    JSONObject x = tg.getJSONObject(k);
                    if (x.optInt("count", 0) > bc) {
                        bc = x.optInt("count", 0);
                        best = x.optString("name", "");
                    }
                }
                if (best != null && !best.isEmpty()) return best.substring(0, 1).toUpperCase(Locale.ROOT) + best.substring(1);
            }
        } catch (org.json.JSONException e) {
            return null;
        }
        return null;
    }

    private static String genreItunes(String title, String artist) throws IOException {
        String body = get("https://itunes.apple.com/search?media=music&entity=song&limit=10&lang=es_es&term="
                + enc((artist + " " + title).trim()), null);
        if (body == null) return null;
        try {
            JSONArray rs = new JSONObject(body).optJSONArray("results");
            if (rs == null) return null;
            String fallback = null;
            for (int i = 0; i < rs.length(); i++) {
                JSONObject o = rs.getJSONObject(i);
                String g = o.optString("primaryGenreName", "").trim();
                if (g.isEmpty()) continue;
                boolean t = norm(o.optString("trackName")).equals(norm(title)) || like(title, o.optString("trackName"));
                boolean a = artist.isEmpty() || like(artist, o.optString("artistName"));
                if (t && a) return g;
                if (fallback == null && t) fallback = g;
            }
            return artist.isEmpty() ? fallback : null;
        } catch (org.json.JSONException e) {
            return null;
        }
    }

    private static String enc(String s) throws IOException {
        return URLEncoder.encode(s, "UTF-8");
    }

    /** GET que devuelve el cuerpo, o null si no hay (404). Lanza IOException si no hay conexión. */
    private static String get(String url, String referer) throws IOException {
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        try {
            c.setConnectTimeout(8000);
            c.setReadTimeout(10000);
            c.setRequestProperty("User-Agent", "Mozilla/5.0 (Linux; Android 12) MiMusica/1.0");
            if (referer != null) c.setRequestProperty("Referer", referer);
            int code = c.getResponseCode();
            if (code == 404) return null;
            if (code != 200) throw new IOException("HTTP " + code);
            InputStream in = c.getInputStream();
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] b = new byte[8192];
            int n;
            while ((n = in.read(b)) > 0) {
                out.write(b, 0, n);
                if (out.size() > 2_000_000) break;
            }
            return new String(out.toByteArray(), StandardCharsets.UTF_8);
        } finally {
            c.disconnect();
        }
    }
}
