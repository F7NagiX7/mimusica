package com.caleb.mimusica;

import android.annotation.TargetApi;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.graphics.drawable.Icon;
import android.os.Build;
import android.service.quicksettings.Tile;
import android.service.quicksettings.TileService;

/** Botón de los ajustes rápidos (el panel que se baja de arriba): reproducir / pausar sin abrir la app. */
@TargetApi(24)
public class PlayerTile extends TileService {
    /** El servicio de música está vivo (hay algo cargado). */
    static volatile boolean alive = false;
    static volatile boolean playing = false;

    /** Lo llama PlayerService cada vez que cambia el estado; pide al sistema que redibuje el botón. */
    static void state(Context c, boolean isAlive, boolean isPlaying) {
        if (alive == isAlive && playing == isPlaying) return;
        alive = isAlive;
        playing = isPlaying;
        if (Build.VERSION.SDK_INT >= 24) {
            try {
                TileService.requestListeningState(c.getApplicationContext(), new ComponentName(c, PlayerTile.class));
            } catch (Throwable ignored) { }
        }
    }

    @Override
    public void onStartListening() {
        paint();
    }

    @Override
    public void onClick() {
        if (alive) {
            // el servicio ya está en marcha: se le manda reproducir/pausar y el botón cambia al instante
            try {
                startService(new Intent(this, PlayerService.class).setAction(PlayerService.A_TOGGLE));
                playing = !playing;
                paint();
                return;
            } catch (Throwable ignored) { }
        }
        // no hay nada cargado: se abre la app para elegir qué escuchar
        Intent open = new Intent(this, MainActivity.class).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
        if (Build.VERSION.SDK_INT >= 34) {
            startActivityAndCollapse(android.app.PendingIntent.getActivity(this, 0, open, android.app.PendingIntent.FLAG_IMMUTABLE));
        } else {
            startActivityAndCollapse(open);
        }
    }

    private void paint() {
        Tile t = getQsTile();
        if (t == null) return;
        t.setLabel("Mi Música");
        t.setIcon(Icon.createWithResource(this, playing ? R.drawable.ic_pause : R.drawable.ic_play));
        t.setState(!alive ? Tile.STATE_INACTIVE : playing ? Tile.STATE_ACTIVE : Tile.STATE_INACTIVE);
        if (Build.VERSION.SDK_INT >= 29) t.setSubtitle(!alive ? "Abrir" : playing ? "Pausar" : "Reproducir");
        t.updateTile();
    }
}
