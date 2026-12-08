package com.caleb.mimusica;

import android.app.PendingIntent;
import android.appwidget.AppWidgetManager;
import android.appwidget.AppWidgetProvider;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.Path;
import android.graphics.RectF;
import android.widget.RemoteViews;

/** Widget de la pantalla de inicio: título y artista con el color de la carátula, tres botones y una línea de progreso. */
public class MiWidget extends AppWidgetProvider {
    private static final int DEFAULT_ACCENT = 0xFFFFD54F;
    private static Bitmap lastArt;
    private static int lastAccent = DEFAULT_ACCENT;
    private static String lastKey = "";

    private static SharedPreferences sp(Context c) {
        return c.getSharedPreferences("mimusica_widget", Context.MODE_PRIVATE);
    }

    /** Color vivo sacado de la carátula (el píxel más colorido de una versión diminuta). */
    private static int accent(Bitmap art) {
        if (art == null) return DEFAULT_ACCENT;
        if (art == lastArt) return lastAccent;
        int best = DEFAULT_ACCENT;
        try {
            Bitmap s = Bitmap.createScaledBitmap(art, 16, 16, true);
            float bestScore = -1;
            float[] hsv = new float[3];
            for (int y = 0; y < 16; y++) {
                for (int x = 0; x < 16; x++) {
                    Color.colorToHSV(s.getPixel(x, y), hsv);
                    float score = hsv[1] * Math.min(1f, hsv[2] * 1.3f);
                    if (score > bestScore) {
                        bestScore = score;
                        best = s.getPixel(x, y);
                    }
                }
            }
            Color.colorToHSV(best, hsv);
            hsv[1] = Math.min(1f, Math.max(0.35f, hsv[1]));
            hsv[2] = Math.max(0.85f, hsv[2]);     // que se vea clarito sobre el fondo oscuro
            best = Color.HSVToColor(hsv);
        } catch (Throwable ignored) {
        }
        lastArt = art;
        lastAccent = best;
        return best;
    }

    private static final int GLYPH = 0xFF1C1C1E;

    /** Dibuja un botón redondo: kind 0 = anterior, 1 = reproducir, 2 = pausa, 3 = siguiente. */
    private static Bitmap button(int kind, int accent) {
        int n = 120;
        Bitmap b = Bitmap.createBitmap(n, n, Bitmap.Config.ARGB_8888);
        Canvas cv = new Canvas(b);
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        boolean filled = kind == 1 || kind == 2;
        if (filled) {
            p.setStyle(Paint.Style.FILL);
            p.setColor(accent);
            cv.drawCircle(n / 2f, n / 2f, n / 2f - 2, p);
        } else {
            p.setStyle(Paint.Style.STROKE);
            p.setStrokeWidth(5);
            p.setColor(accent);
            cv.drawCircle(n / 2f, n / 2f, n / 2f - 4, p);
        }
        p.setStyle(Paint.Style.FILL);
        p.setColor(filled ? GLYPH : accent);
        Path g = new Path();
        float c = n / 2f;
        if (kind == 1) {
            g.moveTo(c - 13, c - 22);
            g.lineTo(c - 13, c + 22);
            g.lineTo(c + 24, c);
            g.close();
        } else if (kind == 2) {
            cv.drawRoundRect(new RectF(c - 20, c - 22, c - 6, c + 22), 4, 4, p);
            cv.drawRoundRect(new RectF(c + 6, c - 22, c + 20, c + 22), 4, 4, p);
        } else if (kind == 0) {
            cv.drawRect(c - 21, c - 18, c - 15, c + 18, p);
            g.moveTo(c + 19, c - 18);
            g.lineTo(c + 19, c + 18);
            g.lineTo(c - 12, c);
            g.close();
        } else {
            cv.drawRect(c + 15, c - 18, c + 21, c + 18, p);
            g.moveTo(c - 19, c - 18);
            g.lineTo(c - 19, c + 18);
            g.lineTo(c + 12, c);
            g.close();
        }
        cv.drawPath(g, p);
        return b;
    }

    private static Bitmap bar(int accent, float frac) {
        int w = 480, h = 8;
        Bitmap b = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888);
        Canvas cv = new Canvas(b);
        Paint p = new Paint(Paint.ANTI_ALIAS_FLAG);
        p.setColor(0x33FFFFFF);
        cv.drawRoundRect(new RectF(0, 0, w, h), 4, 4, p);
        p.setColor(accent);
        float x = Math.max(h, Math.min(1f, frac) * w);
        if (frac > 0) cv.drawRoundRect(new RectF(0, 0, x, h), 4, 4, p);
        return b;
    }

    private static PendingIntent service(Context c, String action, int code) {
        return PendingIntent.getService(c, 100 + code, new Intent(c, PlayerService.class).setAction(action),
                PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
    }

    private static PendingIntent open(Context c) {
        return PendingIntent.getActivity(c, 100, new Intent(c, MainActivity.class).setFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
                PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
    }

    private static RemoteViews build(Context c, String title, String artist, boolean playing, int pos, int dur, int accent) {
        RemoteViews rv = new RemoteViews(c.getPackageName(), R.layout.widget_player);
        boolean idle = title == null || title.isEmpty();
        rv.setTextViewText(R.id.w_title, idle ? "Mi Música" : title);
        rv.setTextViewText(R.id.w_artist, idle ? "Toca para abrir" : artist);
        rv.setTextColor(R.id.w_title, accent);
        rv.setImageViewBitmap(R.id.w_prev, button(0, accent));
        rv.setImageViewBitmap(R.id.w_play, button(playing ? 2 : 1, accent));
        rv.setImageViewBitmap(R.id.w_next, button(3, accent));
        rv.setImageViewBitmap(R.id.w_bar, bar(accent, dur > 0 ? pos / (float) dur : 0f));
        rv.setOnClickPendingIntent(R.id.w_root, open(c));
        rv.setOnClickPendingIntent(R.id.w_prev, idle ? open(c) : service(c, PlayerService.A_PREV, 1));
        rv.setOnClickPendingIntent(R.id.w_play, idle ? open(c) : service(c, PlayerService.A_TOGGLE, 2));
        rv.setOnClickPendingIntent(R.id.w_next, idle ? open(c) : service(c, PlayerService.A_NEXT, 3));
        return rv;
    }

    /** Lo llama el reproductor cada vez que cambia algo y cada pocos segundos para la línea de progreso. */
    static void push(Context c, Track t, boolean playing, int pos, int dur, Bitmap art) {
        try {
            AppWidgetManager m = AppWidgetManager.getInstance(c);
            int[] ids = m.getAppWidgetIds(new ComponentName(c, MiWidget.class));
            if (ids == null || ids.length == 0) return;
            String title = t == null ? "" : t.title, artist = t == null ? "" : t.artist;
            String key = (t == null ? -1 : t.id) + "|" + playing + "|" + System.identityHashCode(art) + "|" + (pos / 2500);
            if (key.equals(lastKey)) return;
            lastKey = key;
            int ac = accent(art);
            sp(c).edit().putString("title", title).putString("artist", artist).putInt("accent", ac)
                    .putInt("pos", pos).putInt("dur", dur).apply();
            m.updateAppWidget(ids, build(c, title, artist, playing, pos, dur, ac));
        } catch (Throwable ignored) {
        }
    }

    @Override
    public void onUpdate(Context c, AppWidgetManager m, int[] ids) {
        SharedPreferences s = sp(c);
        lastKey = "";
        m.updateAppWidget(ids, build(c, s.getString("title", ""), s.getString("artist", ""), false,
                s.getInt("pos", 0), s.getInt("dur", 0), s.getInt("accent", DEFAULT_ACCENT)));
    }
}
