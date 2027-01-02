package com.caleb.mimusica;

import android.app.Activity;
import android.content.ContentUris;
import android.content.ContentValues;
import android.content.Context;
import android.database.Cursor;
import android.graphics.Bitmap;
import android.media.MediaMetadataRetriever;
import android.net.Uri;
import android.os.Bundle;
import android.provider.MediaStore;
import android.util.Log;
import android.view.View;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.Arrays;

/**
 * Prueba REAL en Android (emulador) de las carátulas incrustadas, con el mismo código de la app
 * (TagWriter, Art) sobre archivos de MediaStore.
 * fase 1: crea un M4A y un MP3 en Música/MiMusicaTest, escribe, reemplaza y quita la portada.
 * fase 2: (tras desinstalar y reinstalar la app) comprueba que la portada sigue en los archivos.
 */
public class SelfTestActivity extends Activity {
    static final String TAG = "SELFTEST";
    static final String[] NAMES = {"mm_test_a.m4a", "mm_test_b.mp3", "mm_test_c.m4a"};
    static final String[] MIMES = {"audio/mp4", "audio/mpeg", "audio/mp4"};
    static final String[] ASSETS = {"test_a.m4a", "test_b.mp3", "test_c.m4a"};   // c: M4A fragmentado con DOS cajas udta y una portada vieja en la segunda (como el archivo real de Caleb)
    int fails = 0;
    static boolean started;

    @Override
    protected void onCreate(Bundle b) {
        super.onCreate(b);
        if (getIntent().getIntExtra("phase", 1) == 3) {   // Java llama a Kotlin: malla 6x6 real con una portada de dos colores
            com.caleb.mimusica.nowplaying.BackdropHandle bh = com.caleb.mimusica.nowplaying.Backdrop.create(this);
            android.widget.FrameLayout f = new android.widget.FrameLayout(this);
            f.addView(bh.getView(), new android.widget.FrameLayout.LayoutParams(-1, -1));
            setContentView(f);
            Bitmap art = Bitmap.createBitmap(200, 200, Bitmap.Config.ARGB_8888);
            android.graphics.Canvas c = new android.graphics.Canvas(art);
            c.drawColor(0xFF00C000);                                             // arriba: verde
            android.graphics.Paint p = new android.graphics.Paint();
            p.setColor(0xFFD00000);
            c.drawRect(0, 100, 200, 200, p);                                     // abajo: rojo (el borde de abajo = fila 0 de la malla)
            bh.setSeam(300);                                                     // la malla empieza a 300 px
            bh.setStyle(getIntent().getIntExtra("style", 0));                    // 0 malla 6x6, 1 manchas de color
            View g = new View(this);                                             // vidrio esmerilado sobre el fondo
            g.setBackground(bh.glass(40f, 2f, 0));
            android.widget.FrameLayout.LayoutParams glp = new android.widget.FrameLayout.LayoutParams(160, 100);
            glp.leftMargin = 80; glp.topMargin = 380;
            f.addView(g, glp);
            bh.setArt(art, 1);
            Log.i(TAG, "COMPOSE malla puesta");
            return;
        }
        if (getIntent().getIntExtra("phase", 1) == 4) { bench(); return; }
        synchronized (SelfTestActivity.class) {          // Android a veces recrea la actividad al arrancar: que la prueba corra UNA sola vez
            if (started) return;
            started = true;
        }
        final int phase = getIntent().getIntExtra("phase", 1);
        new Thread(() -> {
            try {
                if (phase == 1) { provTest(); phase1(); } else phase2();
            } catch (Throwable t) {
                fails++;
                Log.e(TAG, "FAIL excepción: " + Log.getStackTraceString(t));
            }
            Log.i(TAG, "DONE phase=" + phase + " " + (fails == 0 ? "PASS" : "FAIL (" + fails + ")"));
            runOnUiThread(this::finish);
        }).start();
    }

    void check(String name, boolean ok) {
        if (!ok) fails++;
        Log.i(TAG, (ok ? "PASS " : "FAIL ") + name);
    }

    byte[] asset(String n) throws Exception {
        try (InputStream in = getAssets().open(n)) {
            return readAll(in);
        }
    }

    static byte[] readAll(InputStream in) throws Exception {
        ByteArrayOutputStream bo = new ByteArrayOutputStream();
        byte[] buf = new byte[16384];
        int n;
        while ((n = in.read(buf)) > 0) bo.write(buf, 0, n);
        return bo.toByteArray();
    }

    Uri find(String name) {
        try (Cursor c = getContentResolver().query(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI,
                new String[]{MediaStore.Audio.Media._ID}, MediaStore.Audio.Media.DISPLAY_NAME + "=?", new String[]{name}, null)) {
            if (c != null && c.moveToFirst()) return ContentUris.withAppendedId(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, c.getLong(0));
        }
        return null;
    }

    Uri create(String name, String mime, byte[] data) throws Exception {
        Uri old = find(name);
        if (old != null) {
            try { getContentResolver().delete(old, null, null); } catch (Exception ignored) { }
        }
        ContentValues v = new ContentValues();
        v.put(MediaStore.Audio.Media.DISPLAY_NAME, name);
        v.put(MediaStore.Audio.Media.MIME_TYPE, mime);
        v.put(MediaStore.Audio.Media.RELATIVE_PATH, "Music/MiMusicaTest");
        v.put(MediaStore.Audio.Media.IS_PENDING, 1);
        Uri u = getContentResolver().insert(MediaStore.Audio.Media.EXTERNAL_CONTENT_URI, v);
        try (OutputStream o = getContentResolver().openOutputStream(u, "w")) {
            o.write(data);
        }
        v.clear();
        v.put(MediaStore.Audio.Media.IS_PENDING, 0);
        getContentResolver().update(u, v, null, null);
        return u;
    }

    Track track(Uri u) {
        return new Track(ContentUris.parseId(u), "t", "a", "b", 0, 0, 0, "");
    }

    String meta(Uri u, int key) {
        MediaMetadataRetriever m = new MediaMetadataRetriever();
        try {
            m.setDataSource(this, u);
            return m.extractMetadata(key);
        } catch (Exception e) {
            return null;
        } finally {
            try { m.release(); } catch (Exception ignored) { }
        }
    }

    void privateStorageClean(String when) {
        File cv = new File(getFilesDir(), "covers");
        String[] l = cv.list();
        check(when + ": sin carátulas en el almacenamiento privado (covers/)", l == null || l.length == 0);
        check(when + ": sin imagen temporal en la caché", !Art.coverTmp(this).exists());
    }

    /** Lectores de los formatos de los servicios de letras (los mismos que usa Bit Chord). */
    void provTest() throws Exception {
        Prov.Out q = Prov.parseContent("[1000,1000]Hel(1000,300)lo (1300,300)world(1600,400)\n[4000,500]Bye(4000,500)", "QRC");
        check("QRC palabras con sus tiempos", q != null && q.lrc.startsWith("[00:01.000]Hello world\n[00:04.000]Bye") && q.words.equals("1000,1600;1600,2000\n4000,4500"));
        Prov.Out y = Prov.parseContent("[2000,1000](2000,500,0)Hi (2500,500,0)there\n[4000,500](4000,500,0)Yo", "YRC");
        check("YRC palabras con sus tiempos", y != null && y.words.equals("2000,2500;2500,3000\n4000,4500"));
        Prov.Out e = Prov.parseContent("[00:01.00]<00:01.00>Hello <00:01.50>world <00:02.00>\n[00:03.00]<00:03.00>Bye", "ELRC");
        check("LRC mejorado: cada palabra hasta que empieza la siguiente", e != null && e.words.equals("1000,1500;1500,2000\n3000,3800"));
        Prov.Out p = Prov.parsePlus("{\"lyrics\":[{\"time\":1000,\"duration\":1000,\"syllabus\":[{\"time\":1000,\"duration\":300,\"text\":\"Hel\"},{\"time\":1300,\"duration\":300,\"text\":\"lo \"},{\"time\":1600,\"duration\":400,\"text\":\"world\"}]},{\"time\":3000,\"duration\":500,\"text\":\"Line only\"}]}", "LP");
        check("LyricsPlus sílabas a palabras y línea suelta", p != null && p.word() && p.lrc.contains("[00:01.000]Hello world") && p.lrc.contains("[00:03.000]Line only") && p.words.startsWith("1000,1600;1600,2000\n"));
        Prov.Out l = Prov.parseContent("{\"lyrics\":\"[00:01.00]Uno\\n[00:02.00]Dos\"}", "U");
        check("LRC por línea NO se hace pasar por palabra", l != null && !l.word() && l.lrc.startsWith("[00:01.000]Uno"));
        String tt = "<tt xmlns=\"http://www.w3.org/ns/ttml\"><body><div><p begin=\"0:10.000\" end=\"0:11.000\"><span begin=\"0:10.000\" end=\"0:10.500\">Hello </span><span begin=\"0:10.600\" end=\"0:11.000\">world</span></p><p begin=\"0:12.500\" end=\"0:13.000\"><span begin=\"0:12.500\" end=\"0:12.900\">Hi</span></p></div></body></tt>";
        Prov.Out t = Prov.parseContent(new org.json.JSONObject().put("ttml", tt).toString(), "BL");
        check("TTML dentro de JSON (BetterLyrics)", t != null && t.word() && t.words.startsWith("10000,10500;10600,11000"));
        check("Texto sin tiempos no sirve", Prov.parseContent("solo texto\nsin tiempos", "X") == null);
    }

    /** Rendimiento de la subida de letras: mide cuánto tarda onDraw y los cuadros lentos, con 3 formas de dibujar. */
    void bench() {
        final android.widget.FrameLayout f = new android.widget.FrameLayout(this);
        f.setBackgroundColor(0xFF101820);
        setContentView(f);
        final MainActivity.LyrLine v = new MainActivity.LyrLine(this);
        v.setTextSize(android.util.TypedValue.COMPLEX_UNIT_SP, 28);
        v.setTypeface(android.graphics.Typeface.DEFAULT_BOLD);
        v.setTextColor(0xFFFFFFFF);
        v.setPadding(72, 33, 72, 33);
        String text = "Va suspirando por las alcobas y susurrando versos de trova";
        android.text.SpannableStringBuilder sb = new android.text.SpannableStringBuilder(text);
        java.util.ArrayList<MainActivity.LineSpan> sps = new java.util.ArrayList<>();
        java.util.ArrayList<Integer> wdl = new java.util.ArrayList<>(), csl = new java.util.ArrayList<>();
        java.util.regex.Matcher m = java.util.regex.Pattern.compile("\\S+").matcher(text);
        int w = 0;
        while (m.find()) {
            for (int c = m.start(); c < m.end(); c++) {
                MainActivity.LineSpan sp = new MainActivity.LineSpan(0xFFFFFFFF);
                sb.setSpan(sp, c, c + 1, android.text.Spanned.SPAN_EXCLUSIVE_EXCLUSIVE);
                sps.add(sp); wdl.add(w); csl.add(c);
            }
            w++;
        }
        final int nw = w, n = sps.size();
        v.sp = sps.toArray(new MainActivity.LineSpan[0]);
        v.wd = new int[n]; v.cs = new int[n];
        for (int i = 0; i < n; i++) { v.wd[i] = wdl.get(i); v.cs[i] = csl.get(i); }
        v.nw = nw;
        v.setText(sb);
        f.addView(v, new android.widget.FrameLayout.LayoutParams(-1, -2));
        final String[] names = {"calentamiento", "una pasada normal (sin subida)", "sin mezcla", "capas (anterior)", "opacidad por letra", "copias en imagen (nuevo)"};
        final int[] modes = {3, 3, 0, 1, 2, 4};
        final int FR = 300;
        final java.util.ArrayList<Double> frame = new java.util.ArrayList<>();
        android.view.Window win = getWindow();
        win.addOnFrameMetricsAvailableListener((wn, fm, dc) -> frame.add(fm.getMetric(android.view.FrameMetrics.TOTAL_DURATION) / 1e6),
                new android.os.Handler(android.os.Looper.getMainLooper()));
        final android.os.Handler h = new android.os.Handler(android.os.Looper.getMainLooper());
        final int[] st = {0, 0};   // modo, cuadro
        final Runnable[] loop = new Runnable[1];
        loop[0] = () -> {
            int mi = st[0];
            if (mi >= modes.length) {
                // foto: la misma línea a medio cantar con el dibujo normal y con las copias en imagen
                final android.os.Handler hh = new android.os.Handler(android.os.Looper.getMainLooper());
                for (int q = 0; q < n; q++) {
                    float t = Math.max(0f, Math.min(1f, 0.5f * nw - v.wd[q]));
                    v.sp[q].lin = t;
                    t = t * t * (3f - 2f * t);
                    v.sp[q].rise = getResources().getDisplayMetrics().density * 2f * t;
                    v.sp[q].color = t >= 1f ? 0xFFFFFFFF : ((int) (0x66 + (0xFF - 0x66) * t) << 24) | 0xFFFFFF;
                }
                MainActivity.LyrLine.mode = 0; v.invalidate();
                hh.postDelayed(() -> Log.i(TAG, "HOLD normal"), 1500);
                hh.postDelayed(() -> { MainActivity.LyrLine.mode = 4; v.ensureCache(); v.invalidate(); }, 5000);
                hh.postDelayed(() -> Log.i(TAG, "HOLD imagen"), 6500);
                hh.postDelayed(() -> { Log.i(TAG, "DONE phase=4 PASS"); finish(); }, 10000);
                return;
            }
            if (st[1] == 0) { MainActivity.LyrLine.mode = modes[mi]; if (modes[mi] == 4) v.ensureCache(); MainActivity.LyrLine.drawNs = 0; frame.clear(); }
            // una palabra larga: la subida avanza despacio (≈4 s para llegar a 2 dp), como en una nota alargada
            float p = st[1] / (float) FR;
            for (int i = 0; i < n; i++) {
                float t = Math.max(0f, Math.min(1f, p * nw - v.wd[i]));
                v.sp[i].lin = t;
                t = t * t * (3f - 2f * t);
                v.sp[i].rise = getResources().getDisplayMetrics().density * 2f * t;
                v.sp[i].color = t >= 1f ? 0xFFFFFFFF : 0x66FFFFFF;
            }
            v.invalidate();
            st[1]++;
            if (st[1] >= FR) {
                double ms = MainActivity.LyrLine.drawNs / 1e6 / FR;
                java.util.ArrayList<Double> sorted = new java.util.ArrayList<>(frame);
                java.util.Collections.sort(sorted);
                double p90 = sorted.isEmpty() ? -1 : sorted.get((int) (sorted.size() * 0.9));
                int slow = 0;
                for (double d : sorted) if (d > 16.7) slow++;
                Log.i(TAG, String.format(java.util.Locale.US, "BENCH %s: onDraw %.3f ms/cuadro | cuadros medidos %d, p90 %.1f ms, lentos(>16.7) %d", names[mi], ms, sorted.size(), p90, slow));
                st[0]++;
                st[1] = 0;
            }
            v.postOnAnimation(loop[0]);
        };
        v.postDelayed(loop[0], 1500);
    }

    void phase1() throws Exception {
        byte[] A = asset("cover_a.jpg"), B = asset("cover_b.png");
        for (int i = 0; i < NAMES.length; i++) {
            String tag = NAMES[i];
            byte[] data = asset(ASSETS[i]);
            Uri u = create(NAMES[i], MIMES[i], data);
            Track t = track(u);
            Log.i(TAG, "--- " + tag + " uri=" + u + " bytes=" + data.length);
            String ti = meta(u, MediaMetadataRetriever.METADATA_KEY_TITLE);
            String ar = meta(u, MediaMetadataRetriever.METADATA_KEY_ARTIST);
            String al = meta(u, MediaMetadataRetriever.METADATA_KEY_ALBUM);
            String du = meta(u, MediaMetadataRetriever.METADATA_KEY_DURATION);
            boolean pre = NAMES[i].equals("mm_test_c.m4a");
            check(tag + (pre ? ": archivo de partida CON una portada vieja en la segunda caja" : ": archivo de partida sin portada"), pre ? Art.embedded(this, t) != null : Art.embedded(this, t) == null);
            check(tag + ": archivo de partida con etiquetas (" + ti + " / " + ar + " / " + al + ")", ti != null && ar != null);

            TagWriter.Edits e = new TagWriter.Edits();
            e.cover = A;
            int rc = TagWriter.write(this, u, e, getCacheDir());
            check(tag + ": escribir portada JPEG vía MediaStore (rc=" + rc + " " + TagWriter.why + ")", rc == TagWriter.OK);
            byte[] got = Art.embedded(this, t);
            check(tag + ": la portada leída del archivo es idéntica a la escrita (JPEG " + A.length + " B)", got != null && Arrays.equals(got, A));
            Bitmap bm = Art.decodeSync(this, t, 512);
            check(tag + ": la app decodifica la portada del archivo", bm != null && bm.getWidth() > 0);

            e = new TagWriter.Edits();
            e.cover = B;
            rc = TagWriter.write(this, u, e, getCacheDir());
            check(tag + ": reemplazar por otra portada PNG (rc=" + rc + " " + TagWriter.why + ")", rc == TagWriter.OK);
            got = Art.embedded(this, t);
            check(tag + ": ahora el archivo trae la nueva (PNG " + B.length + " B) y no la anterior", got != null && Arrays.equals(got, B) && !Arrays.equals(got, A));

            check(tag + ": título/artista/álbum intactos", eq(ti, meta(u, MediaMetadataRetriever.METADATA_KEY_TITLE))
                    && eq(ar, meta(u, MediaMetadataRetriever.METADATA_KEY_ARTIST)) && eq(al, meta(u, MediaMetadataRetriever.METADATA_KEY_ALBUM)));
            long d0 = du == null ? 0 : Long.parseLong(du), d1 = Long.parseLong(meta(u, MediaMetadataRetriever.METADATA_KEY_DURATION));
            check(tag + ": duración intacta (" + d0 + " → " + d1 + " ms)", Math.abs(d0 - d1) < 60);

            e = new TagWriter.Edits();
            e.lyrics = "[00:01.00]hola\n[00:02.00]mundo";
            rc = TagWriter.write(this, u, e, getCacheDir());
            check(tag + ": escribir letra (rc=" + rc + " " + TagWriter.why + ")", rc == TagWriter.OK);
            try (InputStream in = getContentResolver().openInputStream(u)) {
                String ly = Lyrics.read(in);
                check(tag + ": la letra se lee del archivo", ly != null && ly.contains("mundo"));
            }
            e = new TagWriter.Edits();
            e.lyrics = "[00:01.00]hola corregida\n[00:02.00]mundo corregido\n[00:03.00]tercera línea con ñ y acentos áéí";
            rc = TagWriter.write(this, u, e, getCacheDir());
            check(tag + ": reemplazar una letra que ya existía (rc=" + rc + " " + TagWriter.why + ")", rc == TagWriter.OK);
            try (InputStream in = getContentResolver().openInputStream(u)) {
                String ly = Lyrics.read(in);
                check(tag + ": el archivo trae la letra corregida y no la anterior", ly != null && ly.contains("mundo corregido") && ly.contains("áéí") && !ly.contains("[00:02.00]mundo\n"));
            }
            got = Art.embedded(this, t);
            check(tag + ": al escribir la letra la portada sigue", got != null && Arrays.equals(got, B));

            e = new TagWriter.Edits();
            e.cover = new byte[0];
            rc = TagWriter.write(this, u, e, getCacheDir());
            check(tag + ": quitar portada (rc=" + rc + " " + TagWriter.why + ")", rc == TagWriter.OK);
            check(tag + ": el archivo ya no trae portada", Art.embedded(this, t) == null);

            e = new TagWriter.Edits();
            e.cover = B;
            rc = TagWriter.write(this, u, e, getCacheDir());
            check(tag + ": dejar la portada final para la fase 2 (rc=" + rc + ")", rc == TagWriter.OK);
            check(tag + ": portada final en el archivo", Arrays.equals(Art.embedded(this, t), B));
            privateStorageClean(tag);
        }
    }

    static boolean eq(String a, String b) {
        return a == null ? b == null : a.equals(b);
    }

    void phase2() throws Exception {
        byte[] B = asset("cover_b.png");
        for (int i = 0; i < NAMES.length; i++) {
            String tag = NAMES[i];
            Uri u = find(NAMES[i]);
            check(tag + ": el archivo sigue en MediaStore tras reinstalar", u != null);
            if (u == null) continue;
            Track t = track(u);
            byte[] got = Art.embedded(this, t);
            check(tag + ": tras reinstalar, la portada se lee directamente del archivo (PNG " + B.length + " B)", got != null && Arrays.equals(got, B));
            Bitmap bm = Art.decodeSync(this, t, 512);
            check(tag + ": la app la muestra (decodifica " + (bm == null ? "null" : bm.getWidth() + "x" + bm.getHeight()) + ")", bm != null);
            privateStorageClean(tag);
        }
    }
}
