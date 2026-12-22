package com.caleb.mimusica;

import android.content.Context;
import android.media.MediaCodec;
import android.media.MediaExtractor;
import android.media.MediaFormat;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.ShortBuffer;

/**
 * Sincronía palabra por palabra a partir del propio audio.
 * 1) envelope(): decodifica la canción una sola vez y guarda cuánta "energía de voz" hay cada 20 ms.
 * 2) align(): dentro de cada línea de la letra busca dónde empieza y termina de cantarse y reparte las palabras
 *    siguiendo los golpes de voz, en vez de repartirlas por igual.
 */
final class Sync {
    private Sync() { }

    static final int HOP_MS = 20;

    private static File file(Context c, long id) {
        File d = new File(c.getFilesDir(), "env");
        if (!d.exists()) d.mkdirs();
        return new File(d, id + ".env");
    }

    /** Energía guardada de esa canción (un byte por 20 ms) o null si aún no se analizó. */
    static byte[] cached(Context c, long id) {
        File f = file(c, id);
        if (!f.exists() || f.length() < 100) return null;
        try (java.io.FileInputStream in = new java.io.FileInputStream(f)) {
            byte[] b = new byte[(int) f.length()];
            int off = 0;
            while (off < b.length) {
                int n = in.read(b, off, b.length - off);
                if (n < 0) break;
                off += n;
            }
            return off == b.length ? b : null;
        } catch (IOException e) {
            return null;
        }
    }

    /** Analiza la canción completa (lento: fuera del hilo principal) y guarda el resultado. */
    static byte[] envelope(Context c, Track t) {
        byte[] have = cached(c, t.id);
        if (have != null) return have;
        MediaExtractor ex = new MediaExtractor();
        MediaCodec codec = null;
        try {
            ex.setDataSource(c, t.uri(), null);
            int track = -1;
            MediaFormat fmt = null;
            for (int i = 0; i < ex.getTrackCount(); i++) {
                MediaFormat f = ex.getTrackFormat(i);
                String mime = f.getString(MediaFormat.KEY_MIME);
                if (mime != null && mime.startsWith("audio/")) {
                    track = i;
                    fmt = f;
                    break;
                }
            }
            if (track < 0) return null;
            ex.selectTrack(track);
            int rate = fmt.containsKey(MediaFormat.KEY_SAMPLE_RATE) ? fmt.getInteger(MediaFormat.KEY_SAMPLE_RATE) : 44100;
            int ch = fmt.containsKey(MediaFormat.KEY_CHANNEL_COUNT) ? fmt.getInteger(MediaFormat.KEY_CHANNEL_COUNT) : 2;
            codec = MediaCodec.createDecoderByType(fmt.getString(MediaFormat.KEY_MIME));
            codec.configure(fmt, null, null, 0);
            codec.start();
            MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
            ByteArrayOutputStream out = new ByteArrayOutputStream(16384);
            double sum = 0;
            int inFrame = 0;
            float prev = 0;
            boolean inDone = false, outDone = false;
            int spins = 0;
            long guard = 0;
            while (!outDone && spins < 20000 && guard++ < 4_000_000L) {
                if (!inDone) {
                    int ii = codec.dequeueInputBuffer(5000);
                    if (ii >= 0) {
                        ByteBuffer ib = codec.getInputBuffer(ii);
                        int n = ib == null ? -1 : ex.readSampleData(ib, 0);
                        if (n < 0) {
                            codec.queueInputBuffer(ii, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM);
                            inDone = true;
                        } else {
                            codec.queueInputBuffer(ii, 0, n, ex.getSampleTime(), 0);
                            ex.advance();
                        }
                    }
                }
                int oi = codec.dequeueOutputBuffer(info, 5000);
                if (oi == MediaCodec.INFO_OUTPUT_FORMAT_CHANGED) {
                    MediaFormat of = codec.getOutputFormat();
                    if (of.containsKey(MediaFormat.KEY_SAMPLE_RATE)) rate = of.getInteger(MediaFormat.KEY_SAMPLE_RATE);
                    if (of.containsKey(MediaFormat.KEY_CHANNEL_COUNT)) ch = of.getInteger(MediaFormat.KEY_CHANNEL_COUNT);
                } else if (oi >= 0) {
                    ByteBuffer ob = codec.getOutputBuffer(oi);
                    if (ob != null && info.size > 0) {
                        ob.position(info.offset);
                        ob.limit(info.offset + info.size);
                        ShortBuffer sb = ob.order(ByteOrder.nativeOrder()).asShortBuffer();
                        int hop = Math.max(1, rate * HOP_MS / 1000);
                        int chs = Math.max(1, ch);
                        while (sb.remaining() >= chs) {
                            float m = 0;
                            for (int k = 0; k < chs; k++) m += sb.get();
                            m = m / chs / 32768f;
                            float hp = m - 0.95f * prev;      // quita graves (bombo, bajo): queda lo que más se parece a la voz
                            prev = m;
                            sum += (double) hp * hp;
                            if (++inFrame >= hop) {
                                double rms = Math.sqrt(sum / inFrame);
                                double db = 20 * Math.log10(Math.max(rms, 1e-6));
                                int v = (int) Math.round((db + 70) / 70.0 * 255.0);   // -70 dB..0 dB → 0..255
                                out.write(Math.max(0, Math.min(255, v)));
                                sum = 0;
                                inFrame = 0;
                            }
                        }
                    }
                    codec.releaseOutputBuffer(oi, false);
                    if ((info.flags & MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) outDone = true;
                } else {
                    spins++;
                }
            }
            byte[] env = out.toByteArray();
            if (env.length < 500) return null;
            try (FileOutputStream fo = new FileOutputStream(file(c, t.id))) {
                fo.write(env);
            }
            return env;
        } catch (Exception e) {
            return null;
        } finally {
            try { if (codec != null) { codec.stop(); codec.release(); } } catch (Exception ignored) { }
            ex.release();
        }
    }

    /**
     * Reparte las palabras de una línea usando el audio.
     * a[k], b[k]: dónde empieza y termina cada palabra (0..1) dentro de lo que dura el canto, según sílabas y pausas.
     * t0: inicio de la línea; tNext: inicio de la siguiente; maxFill: lo más que puede durar el canto según el texto.
     * Devuelve {inicios, fines} en ms, o null si el audio no alcanza para decidir.
     */
    static long[][] align(byte[] env, float[] a, float[] b, long t0, long tNext, long maxFill) {
        int n = a.length;
        if (env == null || n == 0) return null;
        int f0 = (int) Math.max(0, (t0 - 150) / HOP_MS);
        int f1 = (int) Math.min(env.length - 1, Math.min(tNext, t0 + 10000) / HOP_MS);
        if (f1 - f0 < 12) return null;
        int len = f1 - f0 + 1;
        float[] e = new float[len];
        for (int i = 0; i < len; i++) {            // suavizado de 3 cuadros
            float s = 0;
            int c = 0;
            for (int k = -1; k <= 1; k++) {
                int j = f0 + i + k;
                if (j >= 0 && j < env.length) {
                    s += env[j] & 0xFF;
                    c++;
                }
            }
            e[i] = s / c;
        }
        float[] sorted = e.clone();
        java.util.Arrays.sort(sorted);
        float lo = sorted[(int) (len * 0.10f)], hi = sorted[(int) (len * 0.90f)];
        if (hi - lo < 6f) return null;             // sin contraste no hay nada que seguir
        float thr = lo + 0.30f * (hi - lo);

        // dónde empieza a cantarse: primer cuadro fuerte cerca del inicio de la línea
        int s0 = (int) ((t0 - 150) / HOP_MS) - f0;
        int vs = -1;
        for (int i = Math.max(0, s0); i < Math.min(len, s0 + 40); i++) {
            if (e[i] > thr) {
                vs = i;
                break;
            }
        }
        long start = vs < 0 ? t0 : Math.max(t0 - 100, (long) (f0 + vs) * HOP_MS);
        // dónde termina: último cuadro fuerte antes de la siguiente línea, sin pasar de lo que dice el texto
        long capEnd = Math.min(tNext - 60, start + Math.max(500L, maxFill));
        int ve = -1;
        int endIdx = (int) Math.min(len - 1, capEnd / HOP_MS - f0);
        for (int i = endIdx; i >= 0; i--) {
            if (e[i] > thr) {
                ve = i;
                break;
            }
        }
        long end = ve < 0 ? capEnd : Math.min(capEnd, (long) (f0 + ve + 1) * HOP_MS);
        if (end < start + 300) end = Math.min(capEnd, start + 300);
        if (end <= start) return null;

        // golpes de voz (subidas de energía) dentro del canto: masa acumulada
        int i0 = (int) (start / HOP_MS) - f0, i1 = (int) (end / HOP_MS) - f0;
        i0 = Math.max(1, i0);
        i1 = Math.min(len - 1, i1);
        if (i1 - i0 < 6) return null;
        float[] mass = new float[i1 - i0 + 2];
        float tot = 0;
        for (int i = i0; i <= i1; i++) {
            float d = Math.max(0, e[i] - e[i - 1]);
            tot += d;
            mass[i - i0 + 1] = tot;
        }
        long span = end - start;
        long[] st = new long[n], en = new long[n];
        final float alpha = tot > 4f ? 0.45f : 0f;
        for (int k = 0; k < n; k++) {
            st[k] = at(a[k], start, span, mass, tot, alpha, i0, f0);
            en[k] = at(b[k], start, span, mass, tot, alpha, i0, f0);
        }
        for (int k = 0; k < n; k++) {              // orden y duración mínima
            if (k > 0 && st[k] < st[k - 1]) st[k] = st[k - 1];
            if (en[k] < st[k] + 90) en[k] = st[k] + 90;
        }
        return new long[][]{st, en};
    }

    private static long at(float f, long start, long span, float[] mass, float tot, float alpha, int i0, int f0) {
        long lin = start + (long) (f * span);
        if (alpha <= 0f || f <= 0.001f || f >= 0.999f) return lin;   // el inicio y el final del canto no se mueven
        float target = f * tot;
        int j = 0;
        while (j < mass.length - 1 && mass[j] < target) j++;
        long on = (long) (f0 + i0 + j - 1) * HOP_MS;
        return (long) ((1 - alpha) * lin + alpha * Math.max(start, Math.min(start + span, on)));
    }
}
