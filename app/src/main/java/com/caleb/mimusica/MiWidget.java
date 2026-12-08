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
import java.util.Locale;

/** Widget de la pantalla de inicio: portada, título, controles y barra de progreso. */
public class MiWidget extends AppWidgetProvider {
    private static Bitmap lastSrc, lastRound;
    private static String lastKey = "";

    private static SharedPreferences sp(Context c) {
        return c.getSharedPreferences("mimusica_widget", Context.MODE_PRIVATE);
    }

    private static String fmt(int ms) {
        int s = Math.max(0, ms / 1000);
        return String.format(Locale.US, "%d:%02d", s / 60, s % 60);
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
        cv.drawRoundRect(new RectF(0, 0, n, n), 28, 28, p);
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

    private static RemoteViews full(Context c, String title, String artist, boolean playing, int pos, int dur, Bitmap art) {
        RemoteViews rv = new RemoteViews(c.getPackageName(), R.layout.widget_player);
        boolean idle = title == null || title.isEmpty();
        rv.setTextViewText(R.id.w_title, idle ? "Mi Música" : title);
        rv.setTextViewText(R.id.w_artist, idle ? "Toca para abrir" : artist);
        if (art != null) rv.setImageViewBitmap(R.id.w_art, round(art));
        else rv.setImageViewResource(R.id.w_art, R.drawable.ic_launcher);
        rv.setImageViewResource(R.id.w_play, playing ? R.drawable.ic_pause : R.drawable.ic_play);
        rv.setOnClickPendingIntent(R.id.w_root, open(c));
        rv.setOnClickPendingIntent(R.id.w_art, open(c));
        rv.setOnClickPendingIntent(R.id.w_prev, idle ? open(c) : service(c, PlayerService.A_PREV, 1));
        rv.setOnClickPendingIntent(R.id.w_play, idle ? open(c) : service(c, PlayerService.A_TOGGLE, 2));
        rv.setOnClickPendingIntent(R.id.w_next, idle ? open(c) : service(c, PlayerService.A_NEXT, 3));
        progress(rv, pos, dur);
        return rv;
    }

    private static void progress(RemoteViews rv, int pos, int dur) {
        rv.setProgressBar(R.id.w_bar, 1000, dur > 0 ? (int) Math.min(1000L, pos * 1000L / dur) : 0, false);
        rv.setTextViewText(R.id.w_cur, fmt(pos));
        rv.setTextViewText(R.id.w_dur, fmt(dur));
    }

    /** Lo llama el reproductor cada vez que cambia algo (y cada pocos segundos para la barra). */
    static void push(Context c, Track t, boolean playing, int pos, int dur, Bitmap art) {
        try {
            AppWidgetManager m = AppWidgetManager.getInstance(c);
            int[] ids = m.getAppWidgetIds(new ComponentName(c, MiWidget.class));
            if (ids == null || ids.length == 0) return;
            String title = t == null ? "" : t.title, artist = t == null ? "" : t.artist;
            String key = (t == null ? -1 : t.id) + "|" + playing + "|" + System.identityHashCode(art);
            SharedPreferences.Editor e = sp(c).edit();
            e.putString("title", title).putString("artist", artist).putBoolean("playing", playing)
                    .putInt("pos", pos).putInt("dur", dur).apply();
            if (!key.equals(lastKey)) {
                lastKey = key;
                if (art != null) saveArt(c, art);
                m.updateAppWidget(ids, full(c, title, artist, playing, pos, dur, art));
            } else {
                RemoteViews rv = new RemoteViews(c.getPackageName(), R.layout.widget_player);
                progress(rv, pos, dur);
                m.partiallyUpdateAppWidget(ids, rv);
            }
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
        m.updateAppWidget(ids, full(c, s.getString("title", ""), s.getString("artist", ""), false,
                s.getInt("pos", 0), s.getInt("dur", 0), art));
    }
}
