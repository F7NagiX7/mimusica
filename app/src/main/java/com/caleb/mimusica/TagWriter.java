package com.caleb.mimusica;

import android.app.RecoverableSecurityException;
import android.content.ContentResolver;
import android.content.Context;
import android.content.IntentSender;
import android.net.Uri;
import android.os.Build;
import android.os.ParcelFileDescriptor;
import android.provider.MediaStore;

import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.util.Collections;

/** Guarda la letra dentro del archivo de música (pide permiso al sistema cuando Android lo exige). */
final class TagWriter {
    private TagWriter() { }

    static final int OK = 1, UNSUPPORTED = 2, DENIED = 3, ERROR = 4;

    /** Qué cambiar en el archivo; null = no tocar. */
    static final class Edits {
        String lyrics, title, artist, album;
        byte[] cover;

        boolean tags() {
            return title != null || artist != null || album != null;
        }
    }

    static int write(Context c, Uri uri, String text, File cache) {
        Edits e = new Edits();
        e.lyrics = text;
        return write(c, uri, e, cache);
    }

    /** Puede lanzar SecurityException: entonces hay que pedir permiso con consent(). */
    static int write(Context c, Uri uri, Edits ed, File cache) {
        ContentResolver cr = c.getContentResolver();
        try (ParcelFileDescriptor pfd = cr.openFileDescriptor(uri, "rw")) {   // solo comprueba el permiso, no toca nada
            if (pfd == null) return ERROR;
        } catch (SecurityException e) {
            throw e;
        } catch (Exception e) {
            return ERROR;
        }
        File src = new File(cache, "tag_src.tmp"), dst = new File(cache, "tag_out.tmp");
        boolean keepSrc = false;
        try {
            try (InputStream in = cr.openInputStream(uri); OutputStream o = new FileOutputStream(src)) {
                if (in == null) return ERROR;
                copy(in, o);
            }
            int kind = TagCore.rewrite(src, dst, ed.lyrics, ed.title, ed.artist, ed.album, ed.cover);
            if (kind == TagCore.UNSUPPORTED) return UNSUPPORTED;
            if (ed.lyrics != null) {
                String back;
                try (FileInputStream f = new FileInputStream(dst)) {
                    back = Lyrics.read(f);
                }
                if (back == null || back.isEmpty()) return ERROR;      // si no se puede leer de vuelta, no se escribe
            }
            if (kind == TagCore.MP4) {
                java.util.Set<String> gone = new java.util.HashSet<>();
                if (ed.title != null && ed.title.isEmpty()) gone.add("©nam");
                if (ed.artist != null && ed.artist.isEmpty()) gone.add("©ART");
                if (ed.album != null && ed.album.isEmpty()) gone.add("©alb");
                if (ed.cover != null && ed.cover.length == 0) gone.add("covr");
                if (!TagCore.mp4Ok(src, dst, gone)) return ERROR;      // cajas cuadradas, audio igual y ninguna etiqueta perdida
            } else if (!sameTail(src, dst)) return ERROR;              // el audio tiene que quedar idéntico
            if (ed.cover != null && (kind == TagCore.MP3 || kind == TagCore.MP4) && !coverReads(dst, ed.cover)) return ERROR;   // la portada tiene que poder leerse de vuelta del archivo nuevo
            try (OutputStream o = cr.openOutputStream(uri, "wt"); FileInputStream f = new FileInputStream(dst)) {
                if (o == null) return ERROR;
                copy(f, o);
            } catch (IOException | RuntimeException e) {
                try (OutputStream o = cr.openOutputStream(uri, "wt"); FileInputStream f = new FileInputStream(src)) {
                    if (o != null) copy(f, o);                          // se devuelve el archivo original
                } catch (Exception e2) {
                    keepSrc = true;
                }
                return ERROR;
            }
            return OK;
        } catch (SecurityException e) {
            throw e;
        } catch (Exception e) {
            return ERROR;
        } finally {
            dst.delete();
            if (!keepSrc) src.delete();
        }
    }

    /** Lee la portada incrustada del archivo ya escrito, como lo hará el sistema; si el sistema no puede leerla (null y no era quitar), se rechaza. */
    private static boolean coverReads(File f, byte[] want) {
        android.media.MediaMetadataRetriever m = new android.media.MediaMetadataRetriever();
        try {
            m.setDataSource(f.getPath());
            byte[] got = m.getEmbeddedPicture();
            if (want.length == 0) return got == null;
            return got != null && java.util.Arrays.equals(got, want);
        } catch (Exception e) {
            return true;                                                // el sistema no pudo abrir la copia: no se puede comprobar
        } finally {
            try { m.release(); } catch (Exception ignored) { }
        }
    }

    /** El final del archivo (audio) debe ser igual en el original y en la copia nueva. */
    private static boolean sameTail(File a, File b) {
        try (java.io.RandomAccessFile x = new java.io.RandomAccessFile(a, "r");
             java.io.RandomAccessFile y = new java.io.RandomAccessFile(b, "r")) {
            long n = Math.min(65536, Math.min(x.length(), y.length()));
            if (n < 1000) return false;
            byte[] p = new byte[(int) n], q = new byte[(int) n];
            x.seek(x.length() - n);
            x.readFully(p);
            y.seek(y.length() - n);
            y.readFully(q);
            return java.util.Arrays.equals(p, q);
        } catch (Exception e) {
            return false;
        }
    }

    private static void copy(InputStream in, OutputStream out) throws IOException {
        byte[] b = new byte[1 << 16];
        int n;
        while ((n = in.read(b)) > 0) out.write(b, 0, n);
        out.flush();
    }

    /** Pantalla de permiso del sistema para modificar ese archivo (null si no hay forma). */
    static IntentSender consent(Context c, Uri uri, SecurityException e) {
        try {
            if (Build.VERSION.SDK_INT >= 30) {
                return MediaStore.createWriteRequest(c.getContentResolver(), Collections.singletonList(uri)).getIntentSender();
            }
            if (Build.VERSION.SDK_INT >= 29 && e instanceof RecoverableSecurityException) {
                return ((RecoverableSecurityException) e).getUserAction().getActionIntent().getIntentSender();
            }
        } catch (Exception ignored) { }
        return null;
    }
}
