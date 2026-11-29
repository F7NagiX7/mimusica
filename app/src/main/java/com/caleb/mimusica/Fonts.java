package com.caleb.mimusica;

import android.content.Context;
import android.database.Cursor;
import android.graphics.Typeface;
import android.net.Uri;
import android.provider.OpenableColumns;

import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.InputStream;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.zip.Inflater;

/**
 * Fuente propia: se importa un archivo de fuente (TTF, OTF, TTC o WOFF), se guarda dentro de la app
 * y se usa en todos los textos. WOFF se convierte a TTF aquí mismo porque Android no lo lee directo.
 */
final class Fonts {
    private Fonts() { }

    private static Typeface regular, bold;

    static void load(Context c) {
        regular = null;
        bold = null;
        File f = new File(c.getFilesDir(), "font.ttf");
        if (!f.exists()) return;
        try {
            Typeface t = Typeface.createFromFile(f);
            if (t == null) return;
            regular = t;
            bold = Typeface.create(t, Typeface.BOLD);
        } catch (Exception e) {
            regular = null;
            bold = null;
        }
    }

    /** Fuente elegida (null = la del sistema). */
    static Typeface custom() { return regular; }

    /** Fuente en negrita (la misma fuente con negrita; null = la del sistema). */
    static Typeface boldFace() { return bold; }

    static String name(Context c) {
        File f = new File(c.getFilesDir(), "font.ttf");
        if (!f.exists() || regular == null) return "Fuente del sistema";
        return c.getSharedPreferences("mimusica", Context.MODE_PRIVATE).getString("fontname", "Fuente propia");
    }

    static void reset(Context c) {
        new File(c.getFilesDir(), "font.ttf").delete();
        c.getSharedPreferences("mimusica", Context.MODE_PRIVATE).edit().remove("fontname").apply();
        regular = null;
        bold = null;
    }

    /** Importa la fuente elegida. Devuelve null si salió bien o el motivo si no. (Lento: fuera del hilo principal.) */
    static String importFont(Context c, Uri uri) {
        File tmp = new File(c.getCacheDir(), "font.tmp");
        try {
            ByteArrayOutputStream bo = new ByteArrayOutputStream();
            try (InputStream in = c.getContentResolver().openInputStream(uri)) {
                if (in == null) return "No pude abrir el archivo.";
                byte[] buf = new byte[16384];
                int n;
                while ((n = in.read(buf)) > 0) {
                    bo.write(buf, 0, n);
                    if (bo.size() > 40 * 1024 * 1024) return "El archivo es demasiado grande para ser una fuente.";
                }
            }
            byte[] data = bo.toByteArray();
            if (data.length < 64) return "Ese archivo no es una fuente.";
            String sig = new String(data, 0, 4, "ISO-8859-1");
            if (sig.equals("wOF2")) {
                return "WOFF2 no se puede leer en Android. Usa la versión TTF, OTF o WOFF de esa fuente.";
            }
            if (sig.equals("wOFF")) {
                data = woffToSfnt(data);
                if (data == null) return "No pude leer ese archivo WOFF.";
            } else if (!(sig.equals("\0\1\0\0") || sig.equals("OTTO") || sig.equals("true")
                    || sig.equals("ttcf") || sig.equals("typ1"))) {
                return "Ese archivo no parece una fuente (usa TTF, OTF, TTC o WOFF).";
            }
            try (FileOutputStream fo = new FileOutputStream(tmp)) {
                fo.write(data);
            }
            Typeface t;
            try {
                t = Typeface.createFromFile(tmp);
            } catch (Exception e) {
                return "Android no pudo abrir esa fuente; puede estar dañada.";
            }
            if (t == null) return "Android no pudo abrir esa fuente; puede estar dañada.";
            File dst = new File(c.getFilesDir(), "font.ttf");
            if (dst.exists()) dst.delete();
            if (!tmp.renameTo(dst)) {
                try (FileOutputStream fo = new FileOutputStream(dst)) {
                    fo.write(data);
                }
            }
            c.getSharedPreferences("mimusica", Context.MODE_PRIVATE).edit()
                    .putString("fontname", displayName(c, uri)).apply();
            load(c);
            return regular == null ? "Android no pudo usar esa fuente." : null;
        } catch (Exception e) {
            return "No se pudo importar la fuente.";
        } finally {
            tmp.delete();
        }
    }

    private static String displayName(Context c, Uri uri) {
        String n = null;
        try (Cursor q = c.getContentResolver().query(uri, new String[]{OpenableColumns.DISPLAY_NAME}, null, null, null)) {
            if (q != null && q.moveToFirst()) n = q.getString(0);
        } catch (Exception ignored) {
        }
        if (n == null || n.isEmpty()) return "Fuente propia";
        int dot = n.lastIndexOf('.');
        return dot > 0 ? n.substring(0, dot) : n;
    }

    /** WOFF 1.0 → fuente normal (sfnt): cada tabla viene comprimida con zlib. */
    static byte[] woffToSfnt(byte[] w) {
        try {
            ByteBuffer in = ByteBuffer.wrap(w).order(ByteOrder.BIG_ENDIAN);
            int flavor = in.getInt(4);
            int num = in.getShort(12) & 0xFFFF;
            if (num <= 0 || num > 200) return null;
            int[] tag = new int[num], off = new int[num], comp = new int[num], orig = new int[num], sum = new int[num];
            for (int i = 0; i < num; i++) {
                int p = 44 + i * 20;
                tag[i] = in.getInt(p);
                off[i] = in.getInt(p + 4);
                comp[i] = in.getInt(p + 8);
                orig[i] = in.getInt(p + 12);
                sum[i] = in.getInt(p + 16);
            }
            int pos = 12 + num * 16;
            int total = pos;
            for (int i = 0; i < num; i++) total += (orig[i] + 3) & ~3;
            byte[] out = new byte[total];
            ByteBuffer ob = ByteBuffer.wrap(out).order(ByteOrder.BIG_ENDIAN);
            int pow = 1, log = 0;
            while (pow * 2 <= num) {
                pow *= 2;
                log++;
            }
            ob.putInt(0, flavor);
            ob.putShort(4, (short) num);
            ob.putShort(6, (short) (pow * 16));
            ob.putShort(8, (short) log);
            ob.putShort(10, (short) (num * 16 - pow * 16));
            for (int i = 0; i < num; i++) {
                if (off[i] < 0 || comp[i] < 0 || orig[i] < 0 || off[i] + comp[i] > w.length) return null;
                if (comp[i] == orig[i]) {
                    System.arraycopy(w, off[i], out, pos, orig[i]);
                } else {
                    Inflater inf = new Inflater();
                    inf.setInput(w, off[i], comp[i]);
                    byte[] tbl = new byte[orig[i]];
                    int got = 0;
                    while (got < orig[i] && !inf.finished()) {
                        int n = inf.inflate(tbl, got, orig[i] - got);
                        if (n == 0 && (inf.needsInput() || inf.needsDictionary())) break;
                        got += n;
                    }
                    inf.end();
                    if (got != orig[i]) return null;
                    System.arraycopy(tbl, 0, out, pos, orig[i]);
                }
                int d = 12 + i * 16;
                ob.putInt(d, tag[i]);
                ob.putInt(d + 4, sum[i]);
                ob.putInt(d + 8, pos);
                ob.putInt(d + 12, orig[i]);
                pos += (orig[i] + 3) & ~3;
            }
            return out;
        } catch (Exception e) {
            return null;
        }
    }
}
