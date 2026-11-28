package com.caleb.mimusica;

import android.content.Context;
import android.content.SharedPreferences;
import android.media.MediaCodec;
import android.media.MediaExtractor;
import android.media.MediaFormat;
import android.media.MediaPlayer;
import android.media.audiofx.LoudnessEnhancer;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;

/**
 * Normaliza el volumen: mide qué tan fuerte suena un tramo de cada canción y le aplica una ganancia
 * para que todas suenen parecido. La medida se guarda, así cada canción se analiza una sola vez.
 */
final class Normalizer {
    private static final float TARGET_DB = -17f;   // nivel medio al que se lleva cada canción
    private static final float MAX_CUT = -12f, MAX_BOOST = 6f;
    private static final long SAMPLE_US = 14_000_000L;

    private LoudnessEnhancer boost;

    private static SharedPreferences prefs(Context c) {
        return c.getSharedPreferences("mimusica", Context.MODE_PRIVATE);
    }

    static boolean enabled(Context c) { return prefs(c).getBoolean("norm", true); }

    static void setEnabled(Context c, boolean on) { prefs(c).edit().putBoolean("norm", on).apply(); }

    /** Ganancia guardada en dB, o NaN si esa canción aún no se midió. */
    static float cached(Context c, long id) {
        SharedPreferences p = prefs(c);
        return p.contains("ng:" + id) ? p.getFloat("ng:" + id, 0f) : Float.NaN;
    }

    /** Mide la canción (lento: llamar fuera del hilo principal). Devuelve la ganancia en dB. */
    static float measure(Context c, Track t) {
        float g = cached(c, t.id);
        if (!Float.isNaN(g)) return g;
        float db = analyze(c, t);
        g = Float.isNaN(db) ? 0f : Math.max(MAX_CUT, Math.min(MAX_BOOST, TARGET_DB - db));
        prefs(c).edit().putFloat("ng:" + t.id, g).apply();
        return g;
    }

    /** Nivel medio (RMS, dBFS) de un tramo de la canción; NaN si no se pudo leer. */
    private static float analyze(Context c, Track t) {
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
            if (track < 0) return Float.NaN;
            ex.selectTrack(track);
            long dur = fmt.containsKey(MediaFormat.KEY_DURATION) ? fmt.getLong(MediaFormat.KEY_DURATION) : 0;
            if (dur > SAMPLE_US * 2) ex.seekTo(dur / 3, MediaExtractor.SEEK_TO_CLOSEST_SYNC);
            long startUs = ex.getSampleTime();
            codec = MediaCodec.createDecoderByType(fmt.getString(MediaFormat.KEY_MIME));
            codec.configure(fmt, null, null, 0);
            codec.start();
            MediaCodec.BufferInfo info = new MediaCodec.BufferInfo();
            double sum = 0;
            long count = 0;
            boolean inDone = false, outDone = false;
            int spins = 0;
            while (!outDone && spins < 4000) {
                if (!inDone) {
                    int ii = codec.dequeueInputBuffer(5000);
                    if (ii >= 0) {
                        ByteBuffer ib = codec.getInputBuffer(ii);
                        int n = ib == null ? -1 : ex.readSampleData(ib, 0);
                        long ts = ex.getSampleTime();
                        if (n < 0 || (ts >= 0 && ts - startUs > SAMPLE_US)) {
                            codec.queueInputBuffer(ii, 0, 0, 0, MediaCodec.BUFFER_FLAG_END_OF_STREAM);
                            inDone = true;
                        } else {
                            codec.queueInputBuffer(ii, 0, n, ts, 0);
                            ex.advance();
                        }
                    }
                }
                int oi = codec.dequeueOutputBuffer(info, 5000);
                if (oi >= 0) {
                    ByteBuffer ob = codec.getOutputBuffer(oi);
                    if (ob != null && info.size > 0) {
                        ob.position(info.offset);
                        ob.limit(info.offset + info.size);
                        java.nio.ShortBuffer sb = ob.order(ByteOrder.nativeOrder()).asShortBuffer();
                        while (sb.hasRemaining()) {
                            float s = sb.get() / 32768f;
                            sum += (double) s * s;
                            count++;
                        }
                    }
                    codec.releaseOutputBuffer(oi, false);
                    if ((info.flags & MediaCodec.BUFFER_FLAG_END_OF_STREAM) != 0) outDone = true;
                } else {
                    spins++;
                }
            }
            if (count < 44100) return Float.NaN;
            double rms = Math.sqrt(sum / count);
            if (rms < 1e-5) return Float.NaN;
            return (float) (20 * Math.log10(rms));
        } catch (Exception e) {
            return Float.NaN;
        } finally {
            try { if (codec != null) { codec.stop(); codec.release(); } } catch (Exception ignored) { }
            ex.release();
        }
    }

    /** Aplica la ganancia al reproductor actual: bajar con volumen, subir con LoudnessEnhancer. */
    void apply(MediaPlayer mp, float gainDb) {
        try {
            if (gainDb < 0) {
                float v = (float) Math.pow(10, gainDb / 20.0);
                mp.setVolume(v, v);
                setBoost(mp, 0);
            } else {
                mp.setVolume(1f, 1f);
                setBoost(mp, Math.round(gainDb * 100));
            }
        } catch (Exception ignored) {
        }
    }

    /** Quita cualquier ajuste (normalización desactivada). */
    void clear(MediaPlayer mp) {
        try {
            mp.setVolume(1f, 1f);
            setBoost(mp, 0);
        } catch (Exception ignored) {
        }
    }

    private void setBoost(MediaPlayer mp, int mB) {
        try {
            if (boost == null) {
                if (mB == 0) return;
                boost = new LoudnessEnhancer(mp.getAudioSessionId());
            }
            boost.setTargetGain(mB);
            boost.setEnabled(mB != 0);
        } catch (Exception ignored) {
        }
    }

    /** Suelta el efecto (al cambiar de MediaPlayer, que tiene otra sesión de audio). */
    void release() {
        try { if (boost != null) boost.release(); } catch (Exception ignored) { }
        boost = null;
    }
}
