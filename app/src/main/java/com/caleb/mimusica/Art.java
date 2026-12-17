package com.caleb.mimusica;

import android.content.ContentUris;
import android.content.Context;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Color;
import android.graphics.drawable.GradientDrawable;
import android.media.MediaMetadataRetriever;
import android.net.Uri;
import android.os.Build;
import android.os.Handler;
import android.os.Looper;
import android.util.LruCache;
import android.util.Size;
import android.widget.ImageView;

import java.io.File;
import java.io.InputStream;
import java.util.Locale;
import java.util.HashSet;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Carga las portadas en segundo plano y las guarda en una caché pequeña (poca RAM). */
final class Art {
    private Art() { }

    private static final int[] PAL = {0xFF2B3A55, 0xFF3D2B55, 0xFF2B5547, 0xFF55402B, 0xFF552B3A, 0xFF2B4D55};
    private static final LruCache<Long, Bitmap> CACHE = new LruCache<Long, Bitmap>(
            (int) Math.max(16L * 1024 * 1024, Math.min(Runtime.getRuntime().maxMemory() / 6, 64L * 1024 * 1024))) {
        @Override
        protected int sizeOf(Long k, Bitmap b) {
            return b.getByteCount();
        }
    };
    private static final HashSet<Long> MISS = new HashSet<>();
    /** Cola «último en llegar, primero en salir»: al bajar rápido por la lista se cargan primero las portadas que se ven ahora. */
    private static final java.util.concurrent.LinkedBlockingDeque<Runnable> QUEUE = new java.util.concurrent.LinkedBlockingDeque<Runnable>() {
        @Override
        public boolean offer(Runnable r) {
            return offerFirst(r);
        }
    };
    private static final ExecutorService EX = new java.util.concurrent.ThreadPoolExecutor(3, 3, 30, java.util.concurrent.TimeUnit.SECONDS, QUEUE);
    private static volatile Context APP;
    private static final Handler MAIN = new Handler(Looper.getMainLooper());

    private static int bucket(int px) {
        return px <= 160 ? 0 : (px <= 400 ? 1 : 2);
    }

    /** Canciones cuya portada acaba de cambiar dentro del archivo: se lee del archivo, no de lo que Android tenga guardado. */
    private static final java.util.Map<Long, byte[]> FRESH = java.util.Collections.synchronizedMap(new java.util.HashMap<Long, byte[]>());

    /** La portada de esta canción acaba de cambiar dentro del archivo: se usa la imagen exacta que se escribió (vacía = se quitó). */
    static void fresh(Track t, byte[] written) {
        FRESH.put(t.id, written == null ? new byte[0] : written);
        dropThumbs(t.id);
        refreshAll();
    }

    private static long keyOf(Track t, int px) {
        long base = -t.id;                       // una portada por canción: cada archivo trae la suya (el «álbum» de Android puede juntar canciones sin álbum)
        return base * 3 + bucket(px);
    }

    /** Carátulas y fotos elegidas por el usuario (buscadas en internet): se guardan dentro de la app. */
    private static File dir(Context c) {
        File d = new File(c.getFilesDir(), "covers");
        if (!d.exists()) d.mkdirs();
        return d;
    }

    /** Archivo temporal para la imagen elegida mientras se escribe dentro del archivo de música (se borra enseguida). */
    static File coverTmp(Context c) {
        return new File(c.getCacheDir(), "cover_new.jpg");
    }

    /** Solo para leer copias de versiones anteriores de la app; ya no se crean. */
    static File coverFile(Context c, Track t) {
        return new File(dir(c), "c" + (t.albumId > 0 ? t.albumId : -t.id) + ".jpg");
    }

    static File artistFile(Context c, String name) {
        return new File(dir(c), "a" + Integer.toHexString(name.trim().toLowerCase(Locale.ROOT).hashCode()) + ".jpg");
    }

    /** Después de cambiar una imagen: olvida lo guardado en memoria para que se vuelva a cargar. */
    static void refreshAll() {
        CACHE.evictAll();
        MISS.clear();
        COLORS.evictAll();
    }

    private static Bitmap decodeFile(File f, int px) {
        try {
            BitmapFactory.Options o = new BitmapFactory.Options();
            o.inJustDecodeBounds = true;
            BitmapFactory.decodeFile(f.getPath(), o);
            o.inSampleSize = sample(o.outWidth, o.outHeight, px);
            o.inJustDecodeBounds = false;
            o.inPreferredConfig = Bitmap.Config.RGB_565;
            return BitmapFactory.decodeFile(f.getPath(), o);
        } catch (Exception e) {
            return null;
        }
    }

    private static long keyOfArtist(String name, int px) {
        return (1L << 40) + (name.trim().toLowerCase(Locale.ROOT).hashCode() & 0x7fffffffL) * 3 + bucket(px);
    }

    /** Foto de un artista: la que elegiste, o la portada de su primera canción si no hay. */
    static void bindArtist(Context ctx, ImageView iv, String name, Track t, int px) {
        bindImpl(ctx, iv, t, px, name);
    }

    static void bind(Context ctx, final ImageView iv, final Track t, final int px) {
        bindImpl(ctx, iv, t, px, null);
    }

    private static void bindImpl(Context ctx, final ImageView iv, final Track t, final int px, final String artist) {
        if (APP == null) APP = ctx.getApplicationContext();
        final long key = artist != null ? keyOfArtist(artist, px) : keyOf(t, px);
        iv.setTag(key);
        iv.setAlpha(1f);
        Bitmap b = CACHE.get(key);
        if (b != null) {
            show(iv, b);
            return;
        }
        placeholder(iv, t);
        if (MISS.contains(key)) return;
        final Context app = ctx.getApplicationContext();
        EX.execute(new Runnable() {
            @Override
            public void run() {
                Object cur = iv.getTag();
                if (!(cur instanceof Long) || ((Long) cur).longValue() != key) return;   // esa fila ya muestra otra canción (se bajó rápido): no se gasta en cargarla
                Bitmap rr = null;
                if (artist != null) {
                    File af = artistFile(app, artist);
                    if (af.exists()) rr = decodeFile(af, px);
                }
                final Bitmap r = rr != null ? rr : decode(app, t, px);
                MAIN.post(new Runnable() {
                    @Override
                    public void run() {
                        if (r != null) CACHE.put(key, r);
                        else MISS.add(key);
                        Object tag = iv.getTag();
                        if (r != null && tag instanceof Long && ((Long) tag).longValue() == key) {
                            show(iv, r);
                            iv.setAlpha(0f);
                            iv.animate().alpha(1f).setStartDelay(0).setDuration(220).start();
                        }
                    }
                });
            }
        });
    }

    private static void show(ImageView iv, Bitmap b) {
        iv.setBackground(null);
        iv.setScaleType(ImageView.ScaleType.CENTER_CROP);
        iv.setImageBitmap(b);
    }

    private static void placeholder(ImageView iv, Track t) {
        GradientDrawable g = new GradientDrawable();
        g.setColor(PAL[(t.album.hashCode() & 0x7fffffff) % PAL.length]);
        iv.setBackground(g);
        iv.setScaleType(ImageView.ScaleType.CENTER);
        iv.setImageResource(R.drawable.ic_note_ph);
    }

    /** Portada ya guardada en la caché (de cualquier tamaño), lista para usar; null si aún no está. */
    static Bitmap peek(Track t) {
        int[] sizes = {512, 320, 128};
        for (int px : sizes) {
            Bitmap b = CACHE.get(keyOf(t, px));
            if (b == null) continue;
            if (Build.VERSION.SDK_INT >= 26 && b.getConfig() == Bitmap.Config.HARDWARE) {
                try {
                    Bitmap s = b.copy(Bitmap.Config.ARGB_8888, false);
                    if (s != null) return s;
                } catch (Exception ignored) { }
                continue;
            }
            return b;
        }
        return null;
    }

    /** Para quien ya está en un hilo de fondo (por ejemplo la notificación). Siempre devuelve un bitmap normal. */
    static Bitmap decodeSync(Context c, Track t, int px) {
        try {
            Bitmap b = decode(c, t, px);
            if (b != null && Build.VERSION.SDK_INT >= 26 && b.getConfig() == Bitmap.Config.HARDWARE) {
                Bitmap s = b.copy(Bitmap.Config.ARGB_8888, false);
                if (s != null) b = s;
            }
            return b;
        } catch (Exception e) {
            return null;
        }
    }

    private static int sample(int w, int h, int px) {
        int s = 1;
        while (w / (s * 2) >= px && h / (s * 2) >= px) s *= 2;
        return s;
    }

    private static Bitmap decodeBytes(byte[] d, int px) {
        BitmapFactory.Options o = new BitmapFactory.Options();
        o.inJustDecodeBounds = true;
        BitmapFactory.decodeByteArray(d, 0, d.length, o);
        o.inSampleSize = sample(o.outWidth, o.outHeight, px);
        o.inJustDecodeBounds = false;
        o.inPreferredConfig = Bitmap.Config.RGB_565;
        return BitmapFactory.decodeByteArray(d, 0, d.length, o);
    }

    private static Bitmap decodeUri(Context c, Uri u, int px) {
        try {
            BitmapFactory.Options o = new BitmapFactory.Options();
            o.inJustDecodeBounds = true;
            InputStream in = c.getContentResolver().openInputStream(u);
            if (in == null) return null;
            try {
                BitmapFactory.decodeStream(in, null, o);
            } finally {
                in.close();
            }
            o.inSampleSize = sample(o.outWidth, o.outHeight, px);
            o.inJustDecodeBounds = false;
            o.inPreferredConfig = Bitmap.Config.RGB_565;
            in = c.getContentResolver().openInputStream(u);
            if (in == null) return null;
            try {
                return BitmapFactory.decodeStream(in, null, o);
            } finally {
                in.close();
            }
        } catch (Exception e) {
            return null;
        }
    }

    /** Portada incrustada en el archivo de música (la lee directamente del archivo). */
    static byte[] embedded(Context c, Track t) {
        MediaMetadataRetriever m = new MediaMetadataRetriever();
        try {
            m.setDataSource(c, t.uri());
            return m.getEmbeddedPicture();
        } catch (Exception e) {
            return null;
        } finally {
            try {
                m.release();
            } catch (Exception ignored) { }
        }
    }

    private static Bitmap decode(Context c, Track t, int px) {
        byte[] fr = FRESH.get(t.id);
        if (fr != null) return fr.length == 0 ? null : decodeBytes(fr, px);   // cambió en esta sesión: la imagen que se escribió en el archivo
        File thumb = px <= 400 ? thumbFile(c, t, px) : null;                     // miniatura de lista: se valida con el tamaño y la fecha del archivo
        if (thumb != null && thumb.exists()) {
            Bitmap tb = decodeFile(thumb, px);
            if (tb != null) return tb;
        }
        Bitmap res = decodeSource(c, t, px);
        if (res != null && thumb != null) saveThumb(thumb, res, t.id);
        return res;
    }

    /* ---------- Miniaturas de la lista (solo para ir rápido; la portada de verdad está en el archivo) ---------- */

    private static File thumbsDir(Context c) {
        File d = new File(c.getCacheDir(), "thumbs");
        if (!d.exists()) d.mkdirs();
        return d;
    }

    /** Nombre ligado a la canción, a su tamaño y fecha de modificación y al tamaño: si el archivo cambia, la miniatura vieja deja de valer. */
    private static File thumbFile(Context c, Track t, int px) {
        String stamp = "0";
        android.database.Cursor q = null;
        try {
            q = c.getContentResolver().query(t.uri(), new String[]{android.provider.MediaStore.MediaColumns.SIZE,
                    android.provider.MediaStore.MediaColumns.DATE_MODIFIED}, null, null, null);
            if (q != null && q.moveToFirst()) stamp = q.getLong(0) + "_" + q.getLong(1);
            else return null;
        } catch (Exception e) {
            return null;
        } finally {
            if (q != null) q.close();
        }
        return new File(thumbsDir(c), "t" + t.id + "_" + stamp + "_" + bucket(px) + ".jpg");
    }

    private static void saveThumb(File f, Bitmap b, long id) {
        try {
            File[] old = f.getParentFile().listFiles();
            String pre = "t" + id + "_", suf = "_" + f.getName().substring(f.getName().lastIndexOf('_') + 1);
            if (old != null) for (File o : old) if (o.getName().startsWith(pre) && o.getName().endsWith(suf) && !o.equals(f)) o.delete();
            java.io.FileOutputStream out = new java.io.FileOutputStream(f);
            try {
                b.compress(Bitmap.CompressFormat.JPEG, 90, out);
            } finally {
                out.close();
            }
        } catch (Exception ignored) { }
    }

    private static void dropThumbs(long id) {
        Context c = APP;
        if (c == null) return;
        File[] fs = thumbsDir(c).listFiles();
        if (fs != null) for (File f : fs) if (f.getName().startsWith("t" + id + "_")) f.delete();
    }

    private static Bitmap decodeSource(Context c, Track t, int px) {
        byte[] emb = embedded(c, t);                       // PRIMERO lo que trae el propio archivo (Android guarda miniaturas viejas y no siempre las actualiza)
        if (emb != null) {
            Bitmap b = decodeBytes(emb, px);
            if (b != null) return b;
        }
        if (Build.VERSION.SDK_INT >= 29) {
            try {
                Bitmap b = c.getContentResolver().loadThumbnail(t.uri(), new Size(px, px), null);
                if (b != null) return b;
            } catch (Exception ignored) { }
        } else if (t.albumId > 0) {
            Uri u = ContentUris.withAppendedId(Uri.parse("content://media/external/audio/albumart"), t.albumId);
            Bitmap b = decodeUri(c, u, px);
            if (b != null) return b;
        }
        MediaMetadataRetriever m = new MediaMetadataRetriever();
        try {
            m.setDataSource(c, t.uri());
            byte[] d = m.getEmbeddedPicture();
            if (d != null) return decodeBytes(d, px);
        } catch (Exception ignored) {
        } finally {
            try {
                m.release();
            } catch (Exception ignored) { }
        }
        return null;                                       // las copias antiguas de la app ya no se usan: valía una por álbum y mezclaba canciones
    }

    /* ---------- Color más vivo de la portada (para el degradado y el acento) ---------- */

    interface ColorCb {
        void done(int color);
    }

    private static final LruCache<Long, Integer> COLORS = new LruCache<>(128);

    private static long colorKey(Track t) {
        return -t.id;
    }

    /** Lo calcula una sola vez por álbum y lo recuerda. Devuelve 0 si no hay portada o es gris. */
    static void color(Context ctx, final Track t, final ColorCb cb) {
        final long key = colorKey(t);
        Integer c = COLORS.get(key);
        if (c != null) {
            cb.done(c);
            return;
        }
        final Context app = ctx.getApplicationContext();
        EX.execute(new Runnable() {
            @Override
            public void run() {
                int col = 0;
                try {
                    Bitmap b = decode(app, t, 96);
                    if (b != null) col = vivid(b);
                } catch (Exception ignored) { }
                final int res = col;
                MAIN.post(new Runnable() {
                    @Override
                    public void run() {
                        COLORS.put(key, res);
                        cb.done(res);
                    }
                });
            }
        });
    }

    private static int vivid(Bitmap src) {
        Bitmap b = src;
        if (Build.VERSION.SDK_INT >= 26 && b.getConfig() == Bitmap.Config.HARDWARE) {
            b = b.copy(Bitmap.Config.ARGB_8888, false);
            if (b == null) return 0;
        }
        Bitmap s = Bitmap.createScaledBitmap(b, 12, 12, true);
        int[] px = new int[144];
        s.getPixels(px, 0, 12, 0, 0, 12, 12);
        float[] hsv = new float[3];
        float[] ws = new float[12], hh = new float[12], ss = new float[12], vv = new float[12];
        for (int p : px) {
            Color.colorToHSV(p, hsv);
            if (hsv[2] < 0.15f) continue;
            float w = hsv[1] * hsv[2] + 0.02f;
            int k = Math.min(11, (int) (hsv[0] / 30f));
            ws[k] += w;
            hh[k] += hsv[0] * w;
            ss[k] += hsv[1] * w;
            vv[k] += hsv[2] * w;
        }
        int best = 0;
        for (int k = 1; k < 12; k++) {
            if (ws[k] > ws[best]) best = k;
        }
        if (ws[best] <= 0f) return 0;
        hsv[0] = hh[best] / ws[best];
        hsv[1] = ss[best] / ws[best];
        hsv[2] = vv[best] / ws[best];
        return Color.HSVToColor(hsv);
    }
}
