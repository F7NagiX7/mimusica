package com.caleb.mimusica;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Service;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.ServiceInfo;
import android.database.ContentObserver;
import android.graphics.Bitmap;
import android.graphics.Canvas;
import android.graphics.drawable.Drawable;
import android.media.AudioAttributes;
import android.media.AudioFocusRequest;
import android.media.AudioDeviceCallback;
import android.media.AudioDeviceInfo;
import android.media.AudioManager;
import android.media.MediaMetadata;
import android.media.MediaPlayer;
import android.media.session.MediaSession;
import android.media.session.PlaybackState;
import android.os.Binder;
import android.os.Bundle;
import android.os.Build;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.os.PowerManager;
import android.provider.Settings;

import java.util.ArrayList;
import java.util.Random;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

/** Reproduce la música en segundo plano, con notificación y botones de la pantalla de bloqueo. */
public class PlayerService extends Service
        implements MediaPlayer.OnCompletionListener, MediaPlayer.OnErrorListener,
        AudioManager.OnAudioFocusChangeListener {

    static final String CH = "mimusica";
    static final String A_INIT = "init", A_TOGGLE = "toggle", A_NEXT = "next", A_PREV = "prev", A_STOP = "stop", A_FAV = "wfav", A_SHUF = "wshuf";
    static final int NID = 7;
    static final String CA_SHUF = "shuffle", CA_FAV = "fav";

    class LocalBinder extends Binder {
        PlayerService get() {
            return PlayerService.this;
        }
    }

    private final IBinder binder = new LocalBinder();
    private final Handler h = new Handler(Looper.getMainLooper());
    private final Random rnd = new Random();
    private final AudioAttributes attrs = new AudioAttributes.Builder()
            .setUsage(AudioAttributes.USAGE_MEDIA)
            .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
            .build();

    Runnable onChange;
    boolean shuffle;
    int repeat; // 0 = no repetir, 1 = toda la lista, 2 = una canción
    String source = "Mi música";

    private ArrayList<Track> queue = new ArrayList<>();
    private int idx = -1;
    private MediaPlayer mp;
    private int prefOut = 0;                       // salida elegida por el usuario (0 = automática)

    /** Elige por dónde suena la música (teléfono o audífonos); null = que decida Android. */
    void setOutput(android.media.AudioDeviceInfo d) {
        prefOut = d == null ? 0 : d.getId();
        applyOut();
    }

    private void applyOut() {
        if (android.os.Build.VERSION.SDK_INT < 28 || mp == null) return;
        try {
            android.media.AudioDeviceInfo t = null;
            if (prefOut != 0) {
                android.media.AudioManager am = (android.media.AudioManager) getSystemService(AUDIO_SERVICE);
                for (android.media.AudioDeviceInfo d : am.getDevices(android.media.AudioManager.GET_DEVICES_OUTPUTS)) {
                    if (d.getId() == prefOut) t = d;
                }
            }
            mp.setPreferredDevice(t);
        } catch (Throwable ignored) { }
    }

    /** ¿El usuario eligió «Este teléfono» y está conectado? */
    boolean phoneForced() {
        if (prefOut == 0) return false;
        try {
            android.media.AudioManager am = (android.media.AudioManager) getSystemService(AUDIO_SERVICE);
            for (android.media.AudioDeviceInfo d : am.getDevices(android.media.AudioManager.GET_DEVICES_OUTPUTS)) {
                if (d.getId() == prefOut) return d.getType() == android.media.AudioDeviceInfo.TYPE_BUILTIN_SPEAKER
                        || d.getType() == android.media.AudioDeviceInfo.TYPE_BUILTIN_EARPIECE;
            }
        } catch (Throwable ignored) { }
        return false;
    }
    private final Normalizer norm = new Normalizer();
    private final java.util.concurrent.ExecutorService normEx = java.util.concurrent.Executors.newSingleThreadExecutor();

    /** Normaliza el volumen de la canción que acaba de abrirse (la medida se guarda por canción). */
    private void applyNorm(final MediaPlayer m, final Track t) {
        norm.release();
        if (m == null || t == null) return;
        if (!Normalizer.enabled(this)) {
            norm.clear(m);
            return;
        }
        float g = Normalizer.cached(this, t.id);
        if (!Float.isNaN(g)) {
            norm.apply(m, g);
            prefetchNorm();
            return;
        }
        normEx.execute(() -> {
            final float gg = Normalizer.measure(this, t);
            h.post(() -> {
                if (mp == m && Normalizer.enabled(this)) norm.apply(m, gg);
                prefetchNorm();
            });
        });
    }

    /** Mide por adelantado la canción que sigue para que ya esté lista cuando llegue. */
    private void prefetchNorm() {
        if (!Normalizer.enabled(this) || idx < 0 || idx + 1 >= queue.size()) return;
        final Track nx = queue.get(idx + 1);
        if (!Float.isNaN(Normalizer.cached(this, nx.id))) return;
        normEx.execute(() -> Normalizer.measure(this, nx));
    }
    private boolean prepared, fg, resumeOnFocus;
    private int fails;
    private MediaSession session;
    private AudioManager am;
    private AudioFocusRequest focusReq;
    private NotificationManager nm;
    private Bitmap art;
    private long artFor = -1;
    private final ExecutorService artEx = Executors.newSingleThreadExecutor();
    private int lastVol = -1;
    private boolean pausedByVol;
    private ContentObserver volObs;
    long stopAfterId = -1;
    private boolean quiet; // restaurada al abrir: sin notificación hasta que suene
    private final Runnable saver = new Runnable() {
        @Override
        public void run() {
            savePos();
            countStats();
            pushWidget();
            if (isPlaying()) h.postDelayed(this, 3000);
        }
    };

    private long statId = -1, statAcc, statLast;
    private boolean statCounted;

    /** Suma el tiempo que se lleva escuchando; a los 30 s seguidos de una canción cuenta como una reproducción. */
    private void countStats() {
        if (!isPlaying()) {
            statLast = 0;
            return;
        }
        Track t = current();
        if (t == null) return;
        long now = android.os.SystemClock.elapsedRealtime();
        long d = statLast > 0 ? Math.min(now - statLast, 4000) : 0;
        statLast = now;
        if (t.id != statId) {
            statId = t.id;
            statAcc = 0;
            statCounted = false;
        }
        statAcc += d;
        int plays = 0;
        if (!statCounted && statAcc >= 30000) {
            statCounted = true;
            plays = 1;
        }
        Stats.add(this, t, d, plays);
        if (plays > 0) logPlay(t);
    }

    /** Guarda la reproducción en el historial con su género y calidad (se lee del archivo en segundo plano). */
    private void logPlay(final Track t) {
        final Context app = getApplicationContext();
        new Thread(() -> {
            String genre = "";
            int kbps = 0;
            boolean lossless = false;
            android.media.MediaMetadataRetriever m = new android.media.MediaMetadataRetriever();
            try {
                m.setDataSource(app, t.uri());
                String g = m.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_GENRE);
                if (g != null) genre = g.trim();
                String b = m.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_BITRATE);
                if (b != null) kbps = Integer.parseInt(b.trim()) / 1000;
                String mt = m.extractMetadata(android.media.MediaMetadataRetriever.METADATA_KEY_MIMETYPE);
                if (mt != null) {
                    mt = mt.toLowerCase(java.util.Locale.ROOT);
                    lossless = mt.contains("flac") || mt.contains("wav") || mt.contains("alac") || mt.contains("aiff") || mt.contains("ape");
                }
            } catch (Exception ignored) {
            } finally {
                try { m.release(); } catch (Exception ignored) { }
            }
            Stats.addPlay(app, t, genre, kbps, lossless);
        }).start();
    }
    private BroadcastReceiver volRx;

    /** Audífonos o bocina Bluetooth desconectados: muchos teléfonos no avisan con ACTION_AUDIO_BECOMING_NOISY, esto sí. */
    private Object devCb;   // AudioDeviceCallback (solo existe desde Android 6)

    @android.annotation.TargetApi(23)
    private AudioDeviceCallback makeDevCb() {
        return new AudioDeviceCallback() {
        @Override
        public void onAudioDevicesRemoved(AudioDeviceInfo[] removed) {
            for (AudioDeviceInfo d : removed) {
                if (!d.isSink()) continue;
                switch (d.getType()) {
                    case 3: case 4: case 7: case 8: case 11: case 22: case 23: case 26: case 27: case 30:
                        if (isPlaying() && Store.flag(PlayerService.this, "hp", true)) pause();
                        return;
                    default:
                        break;
                }
            }
        }
        };
    }

    private final BroadcastReceiver noisy = new BroadcastReceiver() {
        @Override
        public void onReceive(Context c, Intent i) {
            // ACTION_HEADSET_PLUG trae state 0 al desconectar el cable; el otro aviso no trae nada
            if (Intent.ACTION_HEADSET_PLUG.equals(i.getAction()) && i.getIntExtra("state", 1) != 0) return;
            if (Store.flag(PlayerService.this, "hp", true)) pause(); // se desconectaron los audífonos
        }
    };

    @Override
    public void onCreate() {
        super.onCreate();
        am = (AudioManager) getSystemService(AUDIO_SERVICE);
        nm = (NotificationManager) getSystemService(NOTIFICATION_SERVICE);
        if (Build.VERSION.SDK_INT >= 26) {
            nm.createNotificationChannel(
                    new NotificationChannel(CH, "Reproducción", NotificationManager.IMPORTANCE_LOW));
        }
        session = new MediaSession(this, "MiMusica");
        session.setCallback(new MediaSession.Callback() {
            @Override public void onPlay() { if (!isPlaying()) toggle(); }
            @Override public void onPause() { pause(); }
            @Override public void onSkipToNext() { next(false); }
            @Override public void onSkipToPrevious() { prev(); }
            @Override public void onSeekTo(long p) { seekTo((int) p); }
            @Override public void onCustomAction(String action, Bundle extras) {
                if (CA_SHUF.equals(action)) toggleShuffle();
                else if (CA_FAV.equals(action)) toggleFavorite();
            }
        });
        session.setSessionActivity(PendingIntent.getActivity(this, 0,
                new Intent(this, MainActivity.class).setFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
                PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT));
        session.setActive(true);
        registerReceiver(noisy, new IntentFilter(AudioManager.ACTION_AUDIO_BECOMING_NOISY));
        registerReceiver(noisy, new IntentFilter(Intent.ACTION_HEADSET_PLUG));
        if (Build.VERSION.SDK_INT >= 23) {
            devCb = makeDevCb();
            am.registerAudioDeviceCallback((AudioDeviceCallback) devCb, h);
        }
        watchVolume();
    }

    @Override
    public IBinder onBind(Intent i) {
        return binder;
    }

    @Override
    public int onStartCommand(Intent i, int flags, int startId) {
        String a = i == null ? null : i.getAction();
        if (A_STOP.equals(a)) {
            stopAll();
            return START_NOT_STICKY;
        }
        if (A_TOGGLE.equals(a)) toggle();
        else if (A_NEXT.equals(a)) next(false);
        else if (A_PREV.equals(a)) prev();
        else if (A_FAV.equals(a)) toggleFavorite();
        else if (A_SHUF.equals(a)) toggleShuffle();
        if (A_INIT.equals(a) && !fg) goForeground();
        return START_NOT_STICKY;
    }

    @Override
    public void onTaskRemoved(Intent rootIntent) {
        savePos();
        if (!isPlaying()) stopAll();
    }

    @Override
    public void onDestroy() {
        MiWidget.push(this, null, false, false, false, null);
        norm.release();
        normEx.shutdownNow();
        savePos();
        h.removeCallbacks(saver);
        if (Build.VERSION.SDK_INT >= 23 && devCb != null) {
            try { am.unregisterAudioDeviceCallback((AudioDeviceCallback) devCb); } catch (Throwable ignored) { }
        }
        try { unregisterReceiver(noisy); } catch (Exception ignored) { }
        if (volRx != null) {
            try { unregisterReceiver(volRx); } catch (Exception ignored) { }
        }
        if (volObs != null) getContentResolver().unregisterContentObserver(volObs);
        artEx.shutdownNow();
        try { if (mp != null) mp.release(); } catch (Exception ignored) { }
        mp = null;
        abandonFocus();
        session.release();
        super.onDestroy();
    }

    /* ---------- Estado que lee la pantalla ---------- */

    Track current() {
        return idx >= 0 && idx < queue.size() ? queue.get(idx) : null;
    }

    boolean isPlaying() {
        try { return mp != null && prepared && mp.isPlaying(); } catch (Exception e) { return false; }
    }

    int pos() {
        try { return mp != null && prepared ? mp.getCurrentPosition() : 0; } catch (Exception e) { return 0; }
    }

    private int pxRaw = -1, pxOut = 0;
    private long pxAt = 0;

    /**
     * Posición para animar la letra: la real del reproductor, entre actualización y actualización de MediaPlayer
     * (que se mueve a saltos de decenas de ms) se avanza con el reloj, sin adelantarse más de 250 ms.
     * Al pausar, buscar en la pista o cambiar de canción vuelve a la posición real.
     */
    int posExact() {
        int raw = pos();
        long now = android.os.SystemClock.uptimeMillis();
        if (!isPlaying() || pxRaw < 0) {
            pxRaw = raw;
            pxAt = now;
            pxOut = raw;
            return raw;
        }
        if (raw != pxRaw) {
            boolean jump = Math.abs(raw - pxOut) > 400;   // buscar en la pista
            pxRaw = raw;
            pxAt = now;
            pxOut = jump ? raw : Math.max(raw, pxOut);
            return pxOut;
        }
        int out = pxRaw + (int) Math.min(now - pxAt, 250);
        pxOut = Math.max(pxOut, out);
        return pxOut;
    }

    /** Olvida lo anterior (seek, canción nueva): la próxima lectura es la real. */
    void resetPosExact() {
        pxRaw = -1;
    }

    int dur() {
        try { return mp != null && prepared ? mp.getDuration() : 0; } catch (Exception e) { return 0; }
    }

    /* ---------- Control ---------- */

    void playQueue(ArrayList<Track> q, int pos, String src) {
        queue = q;
        source = src;
        Store.saveQueue(this, q, src);
        start(pos);
    }

    /** Hace que suene justo después de la canción actual. */
    void playNext(Track t) {
        if (queue.isEmpty() || idx < 0) {
            ArrayList<Track> q = new ArrayList<>();
            q.add(t);
            playQueue(q, 0, "Mi música");
            return;
        }
        Track cur = current();
        if (cur != null && cur.id == t.id) return;
        for (int i = queue.size() - 1; i >= 0; i--) {
            if (queue.get(i).id == t.id) {
                queue.remove(i);
                if (i < idx) idx--;
            }
        }
        queue.add(Math.min(idx + 1, queue.size()), t);
        Store.saveQueue(this, queue, source);
        afterChange();
    }

    boolean inQueue(long id) {
        for (Track t : queue) if (t.id == id) return true;
        return false;
    }

    /** Quita una canción de la cola actual (si es la que suena, pasa a la siguiente). */
    void removeFromQueue(long id) {
        int at = -1;
        for (int i = 0; i < queue.size(); i++) if (queue.get(i).id == id) at = i;
        if (at < 0) return;
        boolean was = isPlaying();
        boolean cur = at == idx;
        queue.remove(at);
        if (stopAfterId == id) stopAfterId = -1;
        if (cur) {
            if (queue.isEmpty()) {
                idx = -1;
                stopAll();
                return;
            }
            idx = Math.min(at, queue.size() - 1);
            if (was) {
                Store.saveQueue(this, queue, source);
                start(idx);
                return;
            }
            try { if (mp != null) mp.release(); } catch (Exception ignored) { }
            mp = null;
            prepared = false;
        } else if (at < idx) {
            idx--;
        }
        Store.saveQueue(this, queue, source);
        afterChange();
    }

    /** Cambia los datos de pantalla de las canciones de la cola tras editar etiquetas. */
    void refreshTracks(java.util.Map<Long, Track> fresh) {
        boolean ch = false;
        for (int i = 0; i < queue.size(); i++) {
            Track n = fresh.get(queue.get(i).id);
            if (n != null && n != queue.get(i)) {
                queue.set(i, n);
                ch = true;
            }
        }
        if (ch) {
            sessionMeta();
            if (idx >= 0 && !quiet) afterChange();
            else if (onChange != null) onChange.run();
        }
    }

    /** Suelta el archivo un momento (para poder reescribir su etiqueta). Devuelve {posición, sonaba}. */
    int[] detach() {
        int p = pos();
        boolean was = isPlaying();
        h.removeCallbacks(saver);
        try { if (mp != null) { if (mp.isPlaying()) mp.pause(); mp.release(); } } catch (Exception ignored) { }
        mp = null;
        prepared = false;
        return new int[]{p, was ? 1 : 0};
    }

    /** Vuelve a abrir la misma canción en el mismo punto (y la sigue si sonaba). */
    void attach(int posMs, boolean play) {
        Track t = current();
        if (t == null) return;
        try {
            mp = new MediaPlayer();
            mp.setAudioAttributes(attrs);
            applyOut();
            mp.setWakeMode(this, PowerManager.PARTIAL_WAKE_LOCK);
            mp.setOnCompletionListener(this);
            mp.setOnErrorListener(this);
            mp.setDataSource(this, t.uri());
            mp.prepare();
            prepared = true;
            applyNorm(mp, t);
            mp.seekTo(Math.max(0, Math.min(posMs, mp.getDuration() - 300)));
        } catch (Exception e) {
            prepared = false;
            try { if (mp != null) mp.release(); } catch (Exception ignored) { }
            mp = null;
            afterChange();
            return;
        }
        if (play) resume(); else afterChange();
    }

    /** Guarda en qué canción y en qué milisegundo va (para seguir ahí al volver a abrir la app). */
    void savePos() {
        Track t = current();
        if (t == null || mp == null || !prepared) return;
        Store.savePos(this, t.id, pos(), shuffle, repeat);
    }

    /** Deja lista la última canción en su minuto exacto, en pausa y sin notificación. */
    void restore(ArrayList<Track> q, int i, int posMs, String src, boolean sh, int rep) {
        if (current() != null || i < 0 || i >= q.size()) return;
        queue = q;
        source = src;
        shuffle = sh;
        repeat = rep;
        idx = i;
        pausedByVol = false;
        prepared = false;
        try {
            mp = new MediaPlayer();
            mp.setAudioAttributes(attrs);
            applyOut();
            mp.setWakeMode(this, PowerManager.PARTIAL_WAKE_LOCK);
            mp.setOnCompletionListener(this);
            mp.setOnErrorListener(this);
            mp.setDataSource(this, q.get(i).uri());
            mp.prepare();
            prepared = true;
            applyNorm(mp, q.get(i));
            int d = mp.getDuration();
            mp.seekTo(Math.max(0, Math.min(posMs, d - 500)));
            quiet = true;
        } catch (Exception e) {
            prepared = false;
            try { if (mp != null) mp.release(); } catch (Exception ignored) { }
            mp = null;
            idx = -1;
            return;
        }
        loadArt(q.get(i));
        sessionMeta();
        sessionState();
        if (onChange != null) onChange.run();
    }

    /** Canción que sigue, o null si no se puede saber (aleatorio) o es la última. */
    Track nextTrack() {
        if (shuffle || queue.isEmpty() || idx < 0) return null;
        if (idx + 1 < queue.size()) return queue.get(idx + 1);
        return repeat == 1 ? queue.get(0) : null;
    }

    void toggleShuffle() {
        shuffle = !shuffle;
        savePos();
        afterChange();
    }

    void cycleRepeat() {
        repeat = (repeat + 1) % 3;
        savePos();
        afterChange();
    }

    void toggleFavorite() {
        Track t = current();
        if (t == null) return;
        Store.toggleFav(this, t.id);
        afterChange();
    }

    /** La pantalla cambió algo (por ejemplo el corazón): refresca los botones de la notificación. */
    void syncSession() {
        sessionState();
    }

    /* ---------- Volumen: en 0 se pausa, al subirlo sigue ---------- */

    private void watchVolume() {
        lastVol = am.getStreamVolume(AudioManager.STREAM_MUSIC);
        volRx = new BroadcastReceiver() {
            @Override
            public void onReceive(Context c, Intent i) {
                checkVolume();
            }
        };
        try {
            IntentFilter vf = new IntentFilter("android.media.VOLUME_CHANGED_ACTION");
            if (Build.VERSION.SDK_INT >= 33) registerReceiver(volRx, vf, Context.RECEIVER_EXPORTED);
            else registerReceiver(volRx, vf);
        } catch (Exception e) {
            volRx = null;
        }
        volObs = new ContentObserver(h) {
            @Override
            public void onChange(boolean selfChange) {
                checkVolume();
            }
        };
        getContentResolver().registerContentObserver(Settings.System.CONTENT_URI, true, volObs);
    }

    /** Lee el volumen real (no confía en el aviso), así que un aviso falso no hace nada. */
    private void checkVolume() {
        int v = am.getStreamVolume(AudioManager.STREAM_MUSIC);
        int prev = lastVol;
        lastVol = v;
        if (prev < 0 || v == prev) return;
        if (!Store.flag(this, "volp", true)) return;
        if (v == 0) {
            if (isPlaying()) {
                pause(true);
                pausedByVol = true;
            }
        } else if (prev == 0 && pausedByVol) {
            pausedByVol = false;
            resume();
        }
    }

    /* ---------- Portada para la notificación y la pantalla de bloqueo ---------- */

    private Bitmap ph;

    /** Portada de relleno (nota musical): así nunca se queda la portada de la canción anterior. */
    private Bitmap placeholder() {
        if (ph == null) {
            ph = Bitmap.createBitmap(512, 512, Bitmap.Config.ARGB_8888);
            Canvas cv = new Canvas(ph);
            cv.drawColor(0xFF2B3A55);
            Drawable d = getDrawable(R.drawable.ic_note_ph);
            if (d != null) {
                d.setBounds(156, 156, 356, 356);
                d.draw(cv);
            }
        }
        return ph;
    }

    /** La carátula cambió: vuelve a cargarla para la notificación y la pantalla de bloqueo. */
    void artChanged() {
        Track t = current();
        if (t == null) return;
        artFor = -1;
        loadArt(t);
    }

    private void loadArt(final Track t) {
        if (t.id == artFor) return;
        artFor = t.id;
        Bitmap quick = Art.peek(t);          // si ya estaba en la caché, sale al instante
        art = quick != null ? quick : placeholder();
        final Context app = getApplicationContext();
        artEx.execute(() -> {
            Track c0 = current();
            if (c0 == null || c0.id != t.id) return;   // ya pasó a otra canción: no se gasta en decodificar
            Bitmap got = Art.decodeSync(app, t, 512);
            for (int tries = 0; got == null && tries < 3; tries++) {   // la tarjeta SD a veces tarda en responder: se reintenta antes de dejar el icono de nota
                try { Thread.sleep(1500); } catch (InterruptedException e) { break; }
                Track c1 = current();
                if (c1 == null || c1.id != t.id) return;
                got = Art.decodeSync(app, t, 512);
            }
            final Bitmap b = got;
            h.post(() -> {
                Track c = current();
                if (c == null || c.id != t.id) return;
                if (b != null) art = b;
                sessionMeta();
                if (idx >= 0 && !quiet) nm.notify(NID, buildNotification());
            });
        });
    }

    private void start(int i) {
        resetPosExact();
        if (i < 0 || i >= queue.size()) return;
        idx = i;
        pausedByVol = false;
        quiet = false;
        prepared = false;
        try {
            if (mp != null) mp.release(); // una sola canción en memoria a la vez
            mp = new MediaPlayer();
            mp.setAudioAttributes(attrs);
            applyOut();
            mp.setWakeMode(this, PowerManager.PARTIAL_WAKE_LOCK);
            mp.setOnCompletionListener(this);
            mp.setOnErrorListener(this);
            mp.setDataSource(this, queue.get(i).uri());
            mp.prepare();
            prepared = true;
            applyNorm(mp, queue.get(i));
            if (requestFocus()) {
                mp.start();
                Store.played(this, queue.get(i));
                fails = 0;
                resumeOnFocus = false;
                if (!fg) goForeground();
                h.removeCallbacks(saver);
                h.postDelayed(saver, 3000);
            }
        } catch (Exception e) {
            prepared = false;
            if (++fails < 5 && queue.size() > 1) {
                h.post(() -> next(true));
                return;
            }
        }
        loadArt(queue.get(i));
        sessionMeta();
        savePos();
        afterChange();
    }

    void toggle() {
        pausedByVol = false;
        if (mp == null || !prepared) {
            if (!queue.isEmpty()) start(idx < 0 ? 0 : idx);
            return;
        }
        if (isPlaying()) pause(); else resume();
    }

    private void resume() {
        if (mp == null || !prepared || !requestFocus()) return;
        quiet = false;
        mp.start();
        if (!fg) goForeground();
        h.removeCallbacks(saver);
        h.postDelayed(saver, 3000);
        afterChange();
    }

    void pause() {
        pause(false);
    }

    private void pause(boolean keepForeground) {
        if (mp == null || !prepared) return;
        try { if (mp.isPlaying()) mp.pause(); } catch (Exception ignored) { }
        savePos();
        if (fg && !keepForeground) {
            stopForeground(false);
            fg = false;
        }
        afterChange();
    }

    void next(boolean auto) {
        int n = queue.size();
        if (n == 0) return;
        if (auto && repeat == 2) { start(idx); return; }
        if (shuffle && n > 1) {
            int r;
            do { r = rnd.nextInt(n); } while (r == idx);
            start(r);
            return;
        }
        if (idx + 1 < n) start(idx + 1);
        else if (repeat == 1 || !auto) start(0);
        else { pause(); seekTo(0); }
    }

    void prev() {
        if (queue.isEmpty()) return;
        if (pos() > 3000) { seekTo(0); return; }
        start(idx > 0 ? idx - 1 : queue.size() - 1);
    }

    void seekTo(int ms) {
        resetPosExact();
        if (mp != null && prepared) {
            try { mp.seekTo(ms); } catch (Exception ignored) { }
            savePos();
            sessionState();
        }
    }

    private void stopAll() {
        savePos();
        h.removeCallbacks(saver);
        try { if (mp != null) mp.release(); } catch (Exception ignored) { }
        mp = null;
        prepared = false;
        abandonFocus();
        stopForeground(true);
        fg = false;
        nm.cancel(NID);
        sessionState();
        if (onChange != null) onChange.run();
        stopSelf();
    }

    /* ---------- Callbacks del reproductor ---------- */

    @Override
    public void onCompletion(MediaPlayer p) {
        Track c = current();
        if (c != null && c.id == stopAfterId) {   // "parar después de esta canción"
            stopAfterId = -1;
            pause();
            seekTo(0);
            return;
        }
        next(true);
    }

    @Override
    public boolean onError(MediaPlayer p, int what, int extra) {
        prepared = false;
        if (++fails < 5) h.post(() -> next(true));
        return true;
    }

    /* ---------- Audio focus (llamadas, otras apps) ---------- */

    private boolean requestFocus() {
        if (Build.VERSION.SDK_INT >= 26) {
            if (focusReq == null) {
                focusReq = new AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN)
                        .setAudioAttributes(attrs)
                        .setOnAudioFocusChangeListener(this)
                        .build();
            }
            return am.requestAudioFocus(focusReq) == AudioManager.AUDIOFOCUS_REQUEST_GRANTED;
        }
        return am.requestAudioFocus(this, AudioManager.STREAM_MUSIC, AudioManager.AUDIOFOCUS_GAIN)
                == AudioManager.AUDIOFOCUS_REQUEST_GRANTED;
    }

    private void abandonFocus() {
        if (Build.VERSION.SDK_INT >= 26) {
            if (focusReq != null) am.abandonAudioFocusRequest(focusReq);
        } else {
            am.abandonAudioFocus(this);
        }
    }

    @Override
    public void onAudioFocusChange(int change) {
        if (mp == null || !prepared) return;
        switch (change) {
            case AudioManager.AUDIOFOCUS_LOSS:
                resumeOnFocus = false;
                pause();
                break;
            case AudioManager.AUDIOFOCUS_LOSS_TRANSIENT:
                if (isPlaying()) {
                    resumeOnFocus = true;
                    pause(true); // sigue en primer plano para poder reanudar con la pantalla apagada
                }
                break;
            case AudioManager.AUDIOFOCUS_LOSS_TRANSIENT_CAN_DUCK:
                mp.setVolume(0.25f, 0.25f);
                break;
            case AudioManager.AUDIOFOCUS_GAIN:
                mp.setVolume(1f, 1f);
                if (resumeOnFocus) {
                    resumeOnFocus = false;
                    resume();
                }
                break;
            default:
                break;
        }
    }

    /* ---------- Sesión multimedia y notificación ---------- */

    private long sleepAt;
    private final Runnable sleeper = new Runnable() {
        @Override
        public void run() {
            sleepAt = 0;
            if (isPlaying()) pause();
        }
    };

    /** Temporizador para dormir: pausa la música dentro de N minutos (0 = apagado). */
    void setSleep(int minutes) {
        h.removeCallbacks(sleeper);
        if (minutes <= 0) {
            sleepAt = 0;
            return;
        }
        sleepAt = android.os.SystemClock.uptimeMillis() + minutes * 60000L;
        h.postDelayed(sleeper, minutes * 60000L);
    }

    /** Minutos que faltan para que se apague (0 si no hay temporizador). */
    int sleepLeft() {
        return sleepAt == 0 ? 0 : (int) Math.max(1, (sleepAt - android.os.SystemClock.uptimeMillis() + 59999) / 60000);
    }

    /** Activa o desactiva la normalización y la aplica ya a la canción que suena. */
    void setNormalize(boolean on) {
        Normalizer.setEnabled(this, on);
        Track t = current();
        if (mp != null && prepared && t != null) applyNorm(mp, t);
    }

    private void pushWidget() {
        Track wt = current();
        MiWidget.push(this, wt, isPlaying(), wt != null && Store.isFav(this, wt.id), shuffle, art);
    }

    private void afterChange() {
        pushWidget();
        sessionState();
        if (idx >= 0 && !quiet) nm.notify(NID, buildNotification());
        if (onChange != null) onChange.run();
    }

    private void sessionMeta() {
        Track t = current();
        if (t == null) return;
        MediaMetadata.Builder mb = new MediaMetadata.Builder()
                .putString(MediaMetadata.METADATA_KEY_TITLE, t.title)
                .putString(MediaMetadata.METADATA_KEY_ARTIST, t.artist)
                .putString(MediaMetadata.METADATA_KEY_ALBUM, t.album)
                .putLong(MediaMetadata.METADATA_KEY_DURATION, dur());
        if (art != null) {
            mb.putBitmap(MediaMetadata.METADATA_KEY_ALBUM_ART, art);
            mb.putBitmap(MediaMetadata.METADATA_KEY_ART, art);
        }
        session.setMetadata(mb.build());
        pushWidget();
    }

    private void sessionState() {
        PlaybackState.Builder b = new PlaybackState.Builder()
                .setActions(PlaybackState.ACTION_PLAY | PlaybackState.ACTION_PAUSE
                        | PlaybackState.ACTION_PLAY_PAUSE | PlaybackState.ACTION_SKIP_TO_NEXT
                        | PlaybackState.ACTION_SKIP_TO_PREVIOUS | PlaybackState.ACTION_SEEK_TO)
                .setState(isPlaying() ? PlaybackState.STATE_PLAYING : PlaybackState.STATE_PAUSED,
                        pos(), 1f);
        b.addCustomAction(new PlaybackState.CustomAction.Builder(CA_SHUF, "Aleatorio",
                shuffle ? R.drawable.ic_shuffle_on : R.drawable.ic_shuffle).build());
        Track t = current();
        boolean fav = t != null && Store.isFav(this, t.id);
        b.addCustomAction(new PlaybackState.CustomAction.Builder(CA_FAV,
                fav ? "Quitar de favoritas" : "Favorita",
                fav ? R.drawable.ic_heart : R.drawable.ic_heart_o).build());
        session.setPlaybackState(b.build());
    }

    private void goForeground() {
        try {
            Notification n = buildNotification();
            if (Build.VERSION.SDK_INT >= 29) {
                startForeground(NID, n, ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PLAYBACK);
            } else {
                startForeground(NID, n);
            }
            fg = true;
        } catch (Exception e) {
            fg = false;
        }
    }

    private Notification buildNotification() {
        Track t = current();
        boolean pl = isPlaying();
        Notification.Builder b = Build.VERSION.SDK_INT >= 26
                ? new Notification.Builder(this, CH)
                : new Notification.Builder(this);
        PendingIntent open = PendingIntent.getActivity(this, 0,
                new Intent(this, MainActivity.class).setFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
                PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
        b.setSmallIcon(R.drawable.ic_notif)
                .setContentTitle(t == null ? "Mi Música" : t.title)
                .setContentText(t == null ? "" : t.artist)
                .setContentIntent(open)
                .setDeleteIntent(act(A_STOP, 4))
                .setOnlyAlertOnce(true)
                .setShowWhen(false)
                .setOngoing(pl)
                .setVisibility(Notification.VISIBILITY_PUBLIC)
                .addAction(android.R.drawable.ic_media_previous, "Anterior", act(A_PREV, 1))
                .addAction(pl ? android.R.drawable.ic_media_pause : android.R.drawable.ic_media_play,
                        pl ? "Pausa" : "Reproducir", act(A_TOGGLE, 2))
                .addAction(android.R.drawable.ic_media_next, "Siguiente", act(A_NEXT, 3))
                .setStyle(new Notification.MediaStyle()
                        .setMediaSession(session.getSessionToken())
                        .setShowActionsInCompactView(0, 1, 2));
        if (art != null) b.setLargeIcon(art);
        return b.build();
    }

    private PendingIntent act(String action, int code) {
        return PendingIntent.getService(this, code,
                new Intent(this, PlayerService.class).setAction(action),
                PendingIntent.FLAG_IMMUTABLE | PendingIntent.FLAG_UPDATE_CURRENT);
    }
}
