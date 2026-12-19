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
        String lyrics, title, artist, album, genre;
        byte[] cover;

        boolean tags() {
            return title != null || artist != null || album != null || genre != null;
        }
    }

    static int write(Context c, Uri uri, String text, File cache) {
        Edits e = new Edits();
        e.lyrics = text;
        return write(c, uri, e, cache);
    }

    /** Puede lanzar SecurityException: entonces hay que pedir permiso con consent(). */
    static int write(Context c, Uri uri, Edits ed, File cache) {
        why = "";
        ContentResolver cr = c.getContentResolver();
        try (ParcelFileDescriptor pfd = cr.openFileDescriptor(uri, "rw")) {   // solo comprueba el permiso, no toca nada
            if (pfd == null) return ERROR;
        } catch (SecurityException e) {
            throw e;
        } catch (Exception e) {
            why = "no se pudo abrir: " + e.getClass().getSimpleName();
            return ERROR;
        }
        File src = new File(cache, "tag_src.tmp"), dst = new File(cache, "tag_out.tmp");
        boolean keepSrc = false;
        try {
            try (InputStream in = cr.openInputStream(uri); OutputStream o = new FileOutputStream(src)) {
                if (in == null) return ERROR;
                copy(in, o);
            }
            int kind;
            TagCore.genreEdit = ed.genre;
            try {
                kind = TagCore.rewrite(src, dst, ed.lyrics, ed.title, ed.artist, ed.album, ed.cover);
            } finally {
                TagCore.genreEdit = null;
            }
            if (kind == TagCore.UNSUPPORTED) return UNSUPPORTED;
            if (ed.lyrics != null) {
                String back;
                try (FileInputStream f = new FileInputStream(dst)) {
                    back = Lyrics.read(f);
                }
                if (back == null || back.isEmpty()) {
                    why = "la letra no se pudo leer de vuelta";
                    return ERROR;
                }
                if (!sameLyrics(back, ed.lyrics)) {
                    why = "la copia de trabajo no quedó con la letra nueva";
                    return ERROR;
                }      // si no se puede leer de vuelta, no se escribe
            }
            if (kind == TagCore.MP4) {
                java.util.Set<String> gone = new java.util.HashSet<>();
                if (ed.title != null && ed.title.isEmpty()) gone.add("©nam");
                if (ed.artist != null && ed.artist.isEmpty()) gone.add("©ART");
                if (ed.album != null && ed.album.isEmpty()) gone.add("©alb");
                if (ed.genre != null) gone.add("gnre");
                if (ed.cover != null && ed.cover.length == 0) gone.add("covr");
                if (!TagCore.mp4Ok(src, dst, gone)) {
                    why = "M4A: " + TagCore.why;
                    return ERROR;
                }      // cajas cuadradas, audio igual y ninguna etiqueta perdida
            } else if (!sameTail(src, dst)) {
                why = "el audio no coincidía";
                return ERROR;
            }              // el audio tiene que quedar idéntico
            if (ed.cover != null && (kind == TagCore.MP3 || kind == TagCore.MP4) && !coverReads(dst, ed.cover)) {
                why = "la portada no quedó bien escrita";
                return ERROR;
            }   // la portada tiene que poder leerse de vuelta del archivo nuevo
            try (OutputStream o = cr.openOutputStream(uri, "wt"); FileInputStream f = new FileInputStream(dst)) {
                if (o == null) return ERROR;
                copy(f, o);
            } catch (IOException | RuntimeException e) {
                why = "al escribir: " + e.getClass().getSimpleName() + " " + e.getMessage();
                try (OutputStream o = cr.openOutputStream(uri, "wt"); FileInputStream f = new FileInputStream(src)) {
                    if (o != null) copy(f, o);                          // se devuelve el archivo original
                } catch (Exception e2) {
                    keepSrc = true;
                }
                return ERROR;
            }
            if (ed.lyrics != null) {
                // comprobación final: se vuelve a leer el archivo REAL y su letra tiene que ser la nueva (antes solo se miraba que hubiera alguna)
                String real;
                try (java.io.InputStream in = cr.openInputStream(uri)) {
                    real = in == null ? null : Lyrics.read(in);
                } catch (IOException e) {
                    why = "no pude releer el archivo: " + e.getMessage();
                    return ERROR;
                }
                if (!sameLyrics(real, ed.lyrics)) {
                    why = real == null ? "el archivo quedó sin letra al releerlo" : "el archivo real sigue con otra letra al releerlo";
                    return ERROR;
                }
            }
            if (ed.cover != null && (kind == TagCore.MP3 || kind == TagCore.MP4)) {
                // comprobación final: se vuelve a leer el archivo REAL (no la copia de trabajo) y su portada tiene que ser la nueva
                try (java.io.InputStream in = cr.openInputStream(uri); OutputStream o2 = new java.io.FileOutputStream(dst)) {
                    if (in == null) throw new IOException("sin lectura");
                    copy(in, o2);
                } catch (IOException e) {
                    why = "no pude releer el archivo: " + e.getMessage();
                    return ERROR;
                }
                if (!coverReads(dst, ed.cover)) {
                    why = "el archivo no quedó con la portada nueva";
                    return ERROR;
                }
            }
            return OK;
        } catch (SecurityException e) {
            throw e;
        } catch (Exception e) {
            why = "error: " + e.getClass().getSimpleName() + " " + e.getMessage();
            return ERROR;
        } finally {
            dst.delete();
            if (!keepSrc) src.delete();
        }
    }

    /** Motivo del último fallo (se muestra en el aviso para poder corregirlo). */
    static String why = "";

    /** ¿Es la misma letra? (sin contar saltos de línea de Windows ni espacios en los extremos). */
    private static boolean sameLyrics(String a, String b) {
        if (a == null || b == null) return false;
        String x = a.replace("\r\n", "\n").replace('\r', '\n').trim();
        String y = Lyrics.repair(b.replace("\r\n", "\n").replace('\r', '\n').trim());
        return x.equals(y);
    }

    /** Lee la portada del archivo ya escrito, directamente de sus bytes, y comprueba que es la que se quería. */
    private static boolean coverReads(File f, byte[] want) {
        byte[] got = TagCore.coverOf(f);
        if (want.length == 0) return got == null;
        return got != null && java.util.Arrays.equals(got, want);
    }

    /** El final del archivo (audio) debe ser igual en el original y en la copia nueva. */
    /** Tamaño de la etiqueta ID3 que va al inicio del archivo (0 si no hay). */
    private static long leadingTag(java.io.RandomAccessFile f) throws java.io.IOException {
        byte[] h = new byte[10];
        f.seek(0);
        if (f.read(h) < 10 || h[0] != 'I' || h[1] != 'D' || h[2] != '3') return 0;
        return 10 + (((h[6] & 0x7FL) << 21) | ((h[7] & 0x7FL) << 14) | ((h[8] & 0x7FL) << 7) | (h[9] & 0x7FL));
    }

    private static boolean sameTail(File a, File b) {
        try (java.io.RandomAccessFile x = new java.io.RandomAccessFile(a, "r");
             java.io.RandomAccessFile y = new java.io.RandomAccessFile(b, "r")) {
            long n = Math.min(65536, Math.min(x.length() - leadingTag(x), y.length() - leadingTag(y)));   // solo el audio, sin la etiqueta del inicio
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
