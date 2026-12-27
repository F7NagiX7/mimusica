package com.caleb.mimusica;

import org.json.JSONObject;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.net.HttpURLConnection;
import java.net.URL;
import java.net.URLEncoder;
import java.nio.charset.StandardCharsets;

/**
 * Better Lyrics (https://better-lyrics.boidu.dev): segunda fuente, después de lrc.red.
 * Su API (api.betterlyrics.org/getLyrics) devuelve JSON con un campo "ttml" con tiempo de inicio y fin por sílaba.
 * Piden poner un enlace a Better Lyrics donde se usen sus datos (se hace en la pantalla de la letra).
 */
final class BetterLyrics {
    private BetterLyrics() { }

    private static final String BASE = "https://api.betterlyrics.org/getLyrics";

    static final class Result {
        String lrc, words;
        int level;
        long lastMs;
    }

    /** Por qué no se usó la última vez (se muestra al usuario). */
    static volatile String note = "";

    private static String get(String url) throws IOException {
        HttpURLConnection c = (HttpURLConnection) new URL(url).openConnection();
        try {
            c.setConnectTimeout(8000);
            c.setReadTimeout(15000);
            c.setRequestProperty("User-Agent", "MiMusica/1.0 (+https://github.com/F7NagiX7/mimusica)");
            c.setRequestProperty("Accept", "application/json");
            int code = c.getResponseCode();
            if (code == 404 || code == 401 || code == 422 || code == 429) {
                note = code == 404 ? "no la tiene" : "HTTP " + code;
                return null;
            }
            if (code != 200) throw new IOException("HTTP " + code);
            InputStream in = c.getInputStream();
            ByteArrayOutputStream out = new ByteArrayOutputStream();
            byte[] b = new byte[8192];
            int n;
            while ((n = in.read(b)) > 0) {
                out.write(b, 0, n);
                if (out.size() > 4_000_000) break;
            }
            return new String(out.toByteArray(), StandardCharsets.UTF_8);
        } finally {
            c.disconnect();
        }
    }

    private static String enc(String s) throws IOException {
        return URLEncoder.encode(s == null ? "" : s, "UTF-8");
    }

    /** Busca la letra con título, artista, álbum y duración (como pide su documentación). null si no la tiene. IOException si no hay internet. */
    static Result find(String title, String artist, String album, long durMs) throws IOException {
        note = "";
        if (title == null || title.trim().isEmpty()) {
            note = "sin título";
            return null;
        }
        String url = BASE + "?s=" + enc(title) + "&a=" + enc(artist) + "&al=" + enc(album)
                + (durMs > 0 ? "&d=" + Math.round(durMs / 1000.0) : "");
        String body = get(url);
        if (body == null) {
            if (note.isEmpty()) note = "no la tiene";
            return null;
        }
        String ttml;
        try {
            ttml = new JSONObject(body).optString("ttml", "");
        } catch (Exception e) {
            note = "respuesta rara";
            return null;
        }
        if (ttml.isEmpty()) {
            note = "sin tiempos";
            return null;
        }
        Ttml.Parsed p = Ttml.parse(ttml);
        if (p == null) {
            note = "no se pudo leer";
            return null;
        }
        Result r = new Result();
        r.lrc = p.lrc;
        r.words = p.words;
        r.level = p.level;
        r.lastMs = p.lastMs;
        return r;
    }
}
