package com.caleb.mimusica;

import android.util.Xml;

import org.xmlpull.v1.XmlPullParser;

import java.io.ByteArrayInputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Locale;

/**
 * Lector de TTML (el formato de lrc.red y de Better Lyrics). Conserva los tiempos originales tal cual vienen:
 * el de cada línea (p), el de cada palabra y, si el archivo los trae, el de cada sílaba (span con begin/end).
 * No inventa ni reparte tiempos: lo que no trae tiempo queda sin tiempo.
 */
final class Ttml {
    private Ttml() { }

    static final int LEVEL_NONE = 0, LEVEL_LINE = 1, LEVEL_WORD = 2, LEVEL_SYLLABLE = 3;

    static final class Parsed {
        String lrc;      // [mm:ss.xxx]texto (tiempo de cada línea, en milisegundos exactos)
        String words;    // una línea por cada línea de la letra; ver Lyrics.Doc.attachWords para el formato
        int level;       // LEVEL_*
        long lastMs;     // el tiempo más tardío que trae el archivo (para comprobar que es de esta canción)
    }

    static long time(String s) {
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

    static String stamp(long ms) {
        long m = ms / 60000, sec = (ms / 1000) % 60, r = ms % 1000;
        return String.format(Locale.US, "[%02d:%02d.%03d]", m, sec, r);
    }

    private static final class Word {
        long s = -1, e = -1;
        final StringBuilder text = new StringBuilder();
        final ArrayList<long[]> syl = new ArrayList<>();   // {inicio, fin, letras}
        boolean sylOk = true;
    }

    private static final class Line {
        long begin = -1;
        final StringBuilder text = new StringBuilder();
        final ArrayList<Word> w = new ArrayList<>();
        Word cur = new Word();
        boolean timed = true;

        void flush() {
            if (cur.text.length() == 0) return;
            if (text.length() > 0) text.append(' ');
            text.append(cur.text);
            if (cur.s < 0 || cur.e < 0 || cur.e < cur.s) timed = false;
            w.add(cur);
            cur = new Word();
        }
    }

    static Parsed parse(String xml) {
        try {
            XmlPullParser p = Xml.newPullParser();
            p.setInput(new ByteArrayInputStream(xml.getBytes(StandardCharsets.UTF_8)), "UTF-8");
            ArrayList<Line> lines = new ArrayList<>();
            Line cur = null;
            int spanDepth = 0;
            long[] spanT = new long[]{-1, -1};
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
                            String bare = t.trim();
                            if (!bare.isEmpty()) {   // texto de la línea sin tiempo propio: solo tiene el tiempo de la línea
                                cur.cur.text.append(bare);
                                cur.flush();
                            }
                        } else {
                            if (Character.isWhitespace(t.charAt(0))) cur.flush();
                            String tr = t.trim();
                            if (!tr.isEmpty()) {
                                Word w = cur.cur;
                                if (w.s < 0) w.s = spanT[0];
                                w.e = spanT[1];
                                w.text.append(tr);
                                int letters = 0;
                                boolean inner = false;
                                for (int k = 0; k < tr.length(); k++) {
                                    if (Character.isWhitespace(tr.charAt(k))) inner = true;
                                    else letters++;
                                }
                                if (inner || spanT[0] < 0 || spanT[1] < spanT[0]) w.sylOk = false;
                                else w.syl.add(new long[]{spanT[0], spanT[1], letters});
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
            boolean anyWord = false, anySyl = false;
            long last = 0;
            for (int i = 0; i < lines.size(); i++) {
                Line l = lines.get(i);
                // si los tiempos de las palabras vienen relativos al inicio de la línea, se pasan a absolutos
                boolean rel = l.timed && !l.w.isEmpty() && l.begin > 1500 && l.w.get(0).s < l.begin - 1000;
                if (rel) {
                    for (Word x : l.w) {
                        x.s += l.begin;
                        x.e += l.begin;
                        for (long[] y : x.syl) {
                            y[0] += l.begin;
                            y[1] += l.begin;
                        }
                    }
                }
                lrc.append(stamp(l.begin)).append(l.text).append('\n');
                last = Math.max(last, l.begin);
                if (i > 0) words.append('\n');
                if (l.timed && !l.w.isEmpty()) {
                    anyWord = true;
                    for (int k = 0; k < l.w.size(); k++) {
                        Word x = l.w.get(k);
                        if (k > 0) words.append(';');
                        words.append(x.s).append(',').append(x.e);
                        last = Math.max(last, x.e);
                        // sílabas: solo si hay más de una y sus letras suman las de la palabra
                        if (x.sylOk && x.syl.size() > 1) {
                            int sum = 0;
                            for (long[] y : x.syl) sum += y[2];
                            int wl = 0;
                            for (int c = 0; c < x.text.length(); c++) if (!Character.isWhitespace(x.text.charAt(c))) wl++;
                            if (sum == wl) {
                                anySyl = true;
                                for (long[] y : x.syl) words.append('~').append(y[0]).append(':').append(y[1]).append(':').append(y[2]);
                            }
                        }
                    }
                }
            }
            Parsed r = new Parsed();
            r.lrc = lrc.toString();
            r.words = anyWord ? words.toString() : null;
            r.level = anySyl ? LEVEL_SYLLABLE : anyWord ? LEVEL_WORD : LEVEL_LINE;
            r.lastMs = last;
            return r;
        } catch (Exception e) {
            return null;
        }
    }
}
