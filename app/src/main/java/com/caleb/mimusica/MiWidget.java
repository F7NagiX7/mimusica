package com.caleb.mimusica;

import android.app.PendingIntent;
import android.appwidget.AppWidgetManager;
import android.appwidget.AppWidgetProvider;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.graphics.BitmapFactory;
import android.graphics.Canvas;
import android.graphics.Paint;
import android.graphics.RectF;
import android.graphics.Shader;
import android.graphics.BitmapShader;
import android.widget.RemoteViews;

import java.io.File;
import java.io.FileOutputStream;

/** Widget de la pantalla de inicio: portada, título, controles y barra de progreso. */
public class MiWidget extends AppWidgetProvider {
    private static Bitmap lastSrc, lastRound, lastColorSrc;
    private static int lastColor = 0xFF2A3A4A;

    /** Color medio de la carátula (de una versión diminuta). */
    private static int dominant(Bitmap art) {
        if (art == null) return 0xFF2A3A4A;
        if (art == lastColorSrc) return lastColor;
        int col = 0xFF2A3A4A;
        try {
            Bitmap s = Bitmap.createScaledBitmap(art, 8, 8, true);
            long r = 0, g = 0, b = 0;
            for (int y = 0; y < 8; y++) {
                for (int x = 0; x < 8; x++) {
                    int p = s.getPixel(x, y);
                    r += (p >> 16) & 255;
                    g += (p >> 8) & 255;
                    b += p & 255;
                }
            }
            col = 0xFF000000 | ((int) (r / 64) << 16) | ((int) (g / 64) << 8) | (int) (b / 64);
        } catch (Throwable ignored) {
        }
        lastColorSrc = art;
        lastColor = col;
        return col;
    }

    /** Fondo en forma de píldora con degradado, con el color de la carátula (oscuro a la izquierda, más vivo a la derecha). */
    private static Bitmap pill(int base) {
        float[] hsv = new float[3];
        android.graphics.Color.colorToHSV(base, hsv);
        float s = Math.max(0.35f, Math.min(0.75f, hsv[1] + 0.15f));
        float h2 = (hsv[0] + 12) % 360f;
        int left = android.graphics.Color.HSVToColor(new float[]{hsv[0], s, 0.30f});
        int right = android.graphics.Color.HSVToColor(new float[]{h2, Math.max(0.3f, s - 0.1f), 0.58f});
        int w = 800, h = 160;
        Bitmap b = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
        Canvas cv = new Canvas(b);
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        p.setShader(new android.graphics.LinearGradient(0, 0, w, 0, left, right, Shader.TileMode.CLAMP));
        cv.drawRoundRect(new RectF(0, 0, w, h), h / 2f, h / 2f, p);
        return b;
    }
    private static String lastKey = "";

    private static SharedPreferences sp(Context c) {
        return c.getSharedPreferences("mimusica_widget", Context.MODE_PRIVATE);
    }

    private static Bitmap round(Bitmap src) {
        if (src == lastSrc && lastRound != null) return lastRound;
        int n = 168;
        Bitmap out = Bitmap.createBitmap(n, n, Bitmap.Config.ARGB_8888);
        Canvas cv = new Canvas(out);
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG | Paint.FILTER_BITMAP_FLAG);
        int side = Math.min(src.getWidth(), src.getHeight());
        Bitmap sq = Bitmap.createBitmap(src, (src.getWidth() - side) / 2, (src.getHeight() - side) / 2, side, side);
        Bitmap sc = Bitmap.createScaledBitmap(sq, n, n, true);
        p.setShader(new BitmapShader(sc, Shader.TileMode.CLAMP, Shader.TileMode.CLAMP));
        cv.drawCircle(n / 2f, n / 2f, n / 2f, p);
        lastSrc = src;
        lastRound = out;
        return out;
    }

    private static PendingIntent service(Context c, String action, int code) {
        return PendingIntent.getService(c, 100 + code, new Intent(c, PlayerService.class).setAction(action),
                PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
    }

    private static PendingIntent open(Context c) {
        return PendingIntent.getActivity(c, 100, new Intent(c, MainActivity.class).setFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
                PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
    }

    private static RemoteViews full(Context c, String title, String artist, boolean playing, boolean fav, boolean shuf, Bitmap art) {
        RemoteViews rv = new RemoteViews(c.getPackageName(), R.layout.widget_player);
        boolean idle = title == null || title.isEmpty();
        rv.setTextViewText(R.id.w_title, idle ? "Mi Música · Toca para abrir" : title + " - " + artist);
        if (art != null) rv.setImageViewBitmap(R.id.w_art, round(art));
        else rv.setImageViewResource(R.id.w_art, R.drawable.ic_launcher);
        rv.setImageViewResource(R.id.w_play, playing ? R.drawable.ic_pause : R.drawable.ic_play);
        rv.setImageViewResource(R.id.w_shuf, shuf ? R.drawable.ic_shuffle_on : R.drawable.ic_shuffle);
        rv.setImageViewBitmap(R.id.w_bg, pill(dominant(art)));
        rv.setOnClickPendingIntent(R.id.w_root, open(c));
        rv.setOnClickPendingIntent(R.id.w_art, open(c));
        rv.setOnClickPendingIntent(R.id.w_title, open(c));
        rv.setOnClickPendingIntent(R.id.w_prev, idle ? open(c) : service(c, PlayerService.A_PREV, 1));
        rv.setOnClickPendingIntent(R.id.w_play, idle ? open(c) : service(c, PlayerService.A_TOGGLE, 2));
        rv.setOnClickPendingIntent(R.id.w_next, idle ? open(c) : service(c, PlayerService.A_NEXT, 3));
        rv.setOnClickPendingIntent(R.id.w_shuf, idle ? open(c) : service(c, PlayerService.A_SHUF, 5));
        return rv;
    }

    /** Lo llama el reproductor cada vez que cambia algo. */
    static void push(Context c, Track t, boolean playing, boolean fav, boolean shuf, Bitmap art) {
        if (android.os.Build.VERSION.SDK_INT >= 24) PlayerTile.state(c, t != null, playing);   // el botón de ajustes rápidos sigue el mismo estado
        try {
            AppWidgetManager m = AppWidgetManager.getInstance(c);
            int[] ids = m.getAppWidgetIds(new ComponentName(c, MiWidget.class));
            if (ids == null || ids.length == 0) return;
            String title = t == null ? "" : t.title, artist = t == null ? "" : t.artist;
            String key = (t == null ? -1 : t.id) + "|" + playing + "|" + fav + "|" + shuf + "|" + System.identityHashCode(art);
            if (key.equals(lastKey)) return;
            lastKey = key;
            sp(c).edit().putString("title", title).putString("artist", artist).apply();
            if (art != null) saveArt(c, art);
            m.updateAppWidget(ids, full(c, title, artist, playing, fav, shuf, art));
        } catch (Throwable ignored) {
        }
    }

    private static void saveArt(Context c, Bitmap art) {
        try (FileOutputStream fo = new FileOutputStream(new File(c.getFilesDir(), "widget_art.png"))) {
            round(art).compress(Bitmap.CompressFormat.PNG, 100, fo);
        } catch (Exception ignored) {
        }
    }

    @Override
    public void onUpdate(Context c, AppWidgetManager m, int[] ids) {
        SharedPreferences s = sp(c);
        Bitmap art = null;
        File f = new File(c.getFilesDir(), "widget_art.png");
        if (f.exists()) art = BitmapFactory.decodeFile(f.getPath());
        lastKey = "";
        m.updateAppWidget(ids, full(c, s.getString("title", ""), s.getString("artist", ""), false, false, false, art));
    }
}
