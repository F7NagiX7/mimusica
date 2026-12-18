package com.caleb.mimusica;

import java.io.BufferedOutputStream;
import java.io.File;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.OutputStream;
import java.io.RandomAccessFile;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.Locale;

/**
 * Escribe la letra dentro de las etiquetas del archivo (MP3 → ID3 USLT, FLAC → LYRICS).
 * Java puro: lee el archivo original y crea uno nuevo con la etiqueta reescrita; el audio se copia igual.
 */
final class TagCore {
    private TagCore() { }

    static final int UNSUPPORTED = 0, MP3 = 1, FLAC = 2, MP4 = 3;
    /** Motivo del último rechazo (para mostrarlo en el aviso). */
    static volatile String why = "";

    /** Género nuevo para esta escritura (null = no se toca, "" = quitar). Lo fija TagWriter justo antes de reescribir. */
    static volatile String genreEdit = null;

    static int rewrite(File src, File dst, String lyrics) throws IOException {
        return rewrite(src, dst, lyrics, null, null, null);
    }

    /** Cada dato en null = no se toca. */
    static int rewrite(File src, File dst, String lyrics, String title, String artist, String album) throws IOException {
        return rewrite(src, dst, lyrics, title, artist, album, null);
    }

    /** cover = imagen JPEG que pasa a ser la carátula del archivo (null = no se toca). */
    static int rewrite(File src, File dst, String lyrics, String title, String artist, String album, byte[] cover) throws IOException {
        why = "";
        if (lyrics != null) lyrics = lyrics.replace("\r\n", "\n").replace('\r', '\n').trim();
        try (RandomAccessFile in = new RandomAccessFile(src, "r");
             OutputStream out = new BufferedOutputStream(new FileOutputStream(dst), 1 << 16)) {
            byte[] h = new byte[10];
            int n = in.read(h);
            if (n >= 4 && h[0] == 'f' && h[1] == 'L' && h[2] == 'a' && h[3] == 'C') {
                return flac(in, out, lyrics, title, artist, album, cover) ? FLAC : UNSUPPORTED;
            }
            if (n >= 10 && h[0] == 'I' && h[1] == 'D' && h[2] == '3') {
                return id3(in, h, out, lyrics, title, artist, album, cover) ? MP3 : UNSUPPORTED;
            }
            if (n >= 2 && (h[0] & 0xFF) == 0xFF && (h[1] & 0xE0) == 0xE0) {
                return id3(in, null, out, lyrics, title, artist, album, cover) ? MP3 : UNSUPPORTED;   // mp3 sin etiqueta
            }
            if (n >= 8 && h[4] == 'f' && h[5] == 't' && h[6] == 'y' && h[7] == 'p') {
                return mp4(in, out, lyrics, title, artist, album, cover) ? MP4 : UNSUPPORTED;
            }
            why = "no es MP3, FLAC ni MP4 (cabecera " + String.format(Locale.ROOT, "%02x%02x%02x%02x", h[0], h[1], h[2], h[3]) + ")";
            return UNSUPPORTED;
        }
    }

    private static long syncsafe(byte[] b, int o) {
        return ((b[o] & 0x7F) << 21) | ((b[o + 1] & 0x7F) << 14) | ((b[o + 2] & 0x7F) << 7) | (b[o + 3] & 0x7F);
    }

    private static void putSyncsafe(byte[] b, int o, long v) {
        b[o] = (byte) ((v >> 21) & 0x7F);
        b[o + 1] = (byte) ((v >> 14) & 0x7F);
        b[o + 2] = (byte) ((v >> 7) & 0x7F);
        b[o + 3] = (byte) (v & 0x7F);
    }

    private static long be32(byte[] b, int o) {
        return ((long) (b[o] & 0xFF) << 24) | ((b[o + 1] & 0xFF) << 16) | ((b[o + 2] & 0xFF) << 8) | (b[o + 3] & 0xFF);
    }

    private static void putBe32(byte[] b, int o, long v) {
        b[o] = (byte) (v >> 24);
        b[o + 1] = (byte) (v >> 16);
        b[o + 2] = (byte) (v >> 8);
        b[o + 3] = (byte) v;
    }

    private static void copyRest(RandomAccessFile in, long from, OutputStream out) throws IOException {
        in.seek(from);
        byte[] buf = new byte[1 << 16];
        int r;
        while ((r = in.read(buf)) > 0) out.write(buf, 0, r);
    }

    /* ---------------- MP3 ---------------- */

    private static boolean id3(RandomAccessFile in, byte[] h, OutputStream out, String lyrics,
                               String title, String artist, String album, byte[] cover) throws IOException {
        int ver = 3;
        long oldEnd = 0;
        ArrayList<byte[]> kept = new ArrayList<>();
        if (h != null) {
            ver = h[3] & 0xFF;
            int flags = h[5] & 0xFF;
            if (ver < 3 || ver > 4 || (flags & 0x80) != 0) return false;   // v2.2 o "unsynchronisation": no se toca
            long size = syncsafe(h, 6);
            oldEnd = 10 + size + ((flags & 0x10) != 0 ? 10 : 0);
            long end = 10 + size;
            long pos = 10;
            if ((flags & 0x40) != 0) {                                        // cabecera extendida: se descarta
                byte[] e = new byte[4];
                in.seek(10);
                in.readFully(e);
                pos = 10 + (ver == 4 ? syncsafe(e, 0) : be32(e, 0) + 4);
            }
            while (pos + 10 <= end) {
                in.seek(pos);
                byte[] fh = new byte[10];
                in.readFully(fh);
                if (fh[0] == 0) break;
                long fs = ver == 4 ? syncsafe(fh, 4) : be32(fh, 4);
                if (fs < 0 || fs > 16_000_000 || pos + 10 + fs > end) break;
                String id = new String(fh, 0, 4, StandardCharsets.ISO_8859_1);
                byte[] fr = new byte[(int) (10 + fs)];
                System.arraycopy(fh, 0, fr, 0, 10);
                in.readFully(fr, 10, (int) fs);
                boolean drop = lyrics != null && id.equals("USLT");
                if (title != null && id.equals("TIT2")) drop = true;
                if (artist != null && id.equals("TPE1")) drop = true;
                if (album != null && id.equals("TALB")) drop = true;
                if (genreEdit != null && id.equals("TCON")) drop = true;
                if (cover != null && id.equals("APIC")) drop = true;
                if (lyrics != null && id.equals("TXXX") && fs >= 2) {
                    String d = new String(fr, 11, (int) Math.min(fs - 1, 40), StandardCharsets.ISO_8859_1)
                            .replace("\u0000", "").toLowerCase(Locale.ROOT);
                    if (d.contains("lyric")) drop = true;
                }
                if (!drop) kept.add(fr);
                pos += 10 + fs;
            }
        }
        ArrayList<byte[]> added = new ArrayList<>();
        if (title != null) added.add(textFrame("TIT2", title, ver));
        if (artist != null) added.add(textFrame("TPE1", artist, ver));
        if (album != null) added.add(textFrame("TALB", album, ver));
        if (genreEdit != null && !genreEdit.isEmpty()) added.add(textFrame("TCON", genreEdit, ver));
        if (cover != null && cover.length > 0) {
            byte[] mime = mimeOf(cover).getBytes(StandardCharsets.ISO_8859_1);
            byte[] body2 = new byte[1 + mime.length + 1 + 1 + 1 + cover.length];   // codificación, MIME\0, tipo, descripción\0, datos
            int q = 0;
            body2[q++] = 0;
            System.arraycopy(mime, 0, body2, q, mime.length);
            q += mime.length;
            body2[q++] = 0;
            body2[q++] = 3;                    // 3 = portada (frontal)
            body2[q++] = 0;
            System.arraycopy(cover, 0, body2, q, cover.length);
            byte[] ap = new byte[10 + body2.length];
            ap[0] = 'A'; ap[1] = 'P'; ap[2] = 'I'; ap[3] = 'C';
            if (ver == 4) putSyncsafe(ap, 4, body2.length); else putBe32(ap, 4, body2.length);
            System.arraycopy(body2, 0, ap, 10, body2.length);
            added.add(ap);
        }
        byte[] body;
        if (lyrics == null) {
            body = null;
        } else if (ver == 4) {
            byte[] t = lyrics.getBytes(StandardCharsets.UTF_8);
            body = new byte[5 + t.length];
            body[0] = 3;
            body[1] = body[2] = body[3] = 'X';
            body[4] = 0;
            System.arraycopy(t, 0, body, 5, t.length);
        } else {
            byte[] t = lyrics.getBytes(StandardCharsets.UTF_16LE);
            body = new byte[4 + 4 + 2 + t.length];
            body[0] = 1;
            body[1] = body[2] = body[3] = 'X';
            body[4] = (byte) 0xFF;
            body[5] = (byte) 0xFE;                 // descripción vacía: BOM + terminador
            body[6] = 0;
            body[7] = 0;
            body[8] = (byte) 0xFF;
            body[9] = (byte) 0xFE;                 // texto: BOM + UTF-16 little endian
            System.arraycopy(t, 0, body, 10, t.length);
        }
        if (body != null) {
            byte[] us = new byte[10 + body.length];
            us[0] = 'U'; us[1] = 'S'; us[2] = 'L'; us[3] = 'T';
            if (ver == 4) putSyncsafe(us, 4, body.length); else putBe32(us, 4, body.length);
            System.arraycopy(body, 0, us, 10, body.length);
            added.add(us);
        }

        long total = 0;
        for (byte[] k : added) total += k.length;
        for (byte[] k : kept) total += k.length;
        int padding = 1024;
        byte[] head = new byte[10];
        head[0] = 'I'; head[1] = 'D'; head[2] = '3'; head[3] = (byte) ver;
        putSyncsafe(head, 6, total + padding);
        out.write(head);
        for (byte[] k : kept) out.write(k);
        for (byte[] k : added) out.write(k);
        out.write(new byte[padding]);
        copyRest(in, oldEnd, out);
        out.flush();
        return true;
    }

    private static byte[] textFrame(String id, String value, int ver) {
        byte[] body;
        if (ver == 4) {
            byte[] t = value.getBytes(StandardCharsets.UTF_8);
            body = new byte[1 + t.length];
            body[0] = 3;
            System.arraycopy(t, 0, body, 1, t.length);
        } else {
            byte[] t = value.getBytes(StandardCharsets.UTF_16LE);
            body = new byte[3 + t.length];
            body[0] = 1;
            body[1] = (byte) 0xFF;
            body[2] = (byte) 0xFE;
            System.arraycopy(t, 0, body, 3, t.length);
        }
        byte[] f = new byte[10 + body.length];
        System.arraycopy(id.getBytes(StandardCharsets.ISO_8859_1), 0, f, 0, 4);
        if (ver == 4) putSyncsafe(f, 4, body.length); else putBe32(f, 4, body.length);
        System.arraycopy(body, 0, f, 10, body.length);
        return f;
    }

    /* ---------------- FLAC ---------------- */

    private static final class Blk {
        final int type;
        byte[] data;

        Blk(int type, byte[] data) {
            this.type = type;
            this.data = data;
        }
    }

    private static int le32(byte[] b, int o) {
        return (b[o] & 0xFF) | ((b[o + 1] & 0xFF) << 8) | ((b[o + 2] & 0xFF) << 16) | ((b[o + 3] & 0xFF) << 24);
    }

    private static void putLe32(java.io.ByteArrayOutputStream o, int v) {
        o.write(v);
        o.write(v >> 8);
        o.write(v >> 16);
        o.write(v >> 24);
    }

    private static boolean flac(RandomAccessFile in, OutputStream out, String lyrics,
                                String title, String artist, String album, byte[] cover) throws IOException {
        in.seek(4);
        ArrayList<Blk> blocks = new ArrayList<>();
        int vorbisAt = -1;
        byte[] oldV = null;
        while (true) {
            int b = in.read();
            if (b < 0) return false;
            boolean last = (b & 0x80) != 0;
            int type = b & 0x7F;
            int len = (in.read() << 16) | (in.read() << 8) | in.read();
            if (len < 0 || len > 16_000_000) return false;
            byte[] d = new byte[len];
            in.readFully(d);
            if (type == 4) {
                vorbisAt = blocks.size();
                oldV = d;
                blocks.add(new Blk(4, null));
            } else if (type == 6 && cover != null) {
                // la imagen anterior se reemplaza por la nueva
            } else if (type != 1) {
                blocks.add(new Blk(type, d));
            }
            if (last) break;
        }
        long audio = in.getFilePointer();
        if (blocks.isEmpty() || blocks.get(0).type != 0) return false;

        java.io.ByteArrayOutputStream v = new java.io.ByteArrayOutputStream();
        byte[] vendor = "MiMusica".getBytes(StandardCharsets.UTF_8);
        ArrayList<byte[]> comments = new ArrayList<>();
        if (oldV != null && oldV.length >= 8) {
            int vl = le32(oldV, 0);
            if (vl >= 0 && 4 + vl + 4 <= oldV.length) {
                vendor = java.util.Arrays.copyOfRange(oldV, 4, 4 + vl);
                int p = 4 + vl;
                int cnt = le32(oldV, p);
                p += 4;
                for (int i = 0; i < cnt && p + 4 <= oldV.length; i++) {
                    int l = le32(oldV, p);
                    p += 4;
                    if (l < 0 || p + l > oldV.length) break;
                    byte[] c = java.util.Arrays.copyOfRange(oldV, p, p + l);
                    p += l;
                    String s = new String(c, StandardCharsets.UTF_8);
                    int eq = s.indexOf('=');
                    String k = eq > 0 ? s.substring(0, eq).toUpperCase(Locale.ROOT) : "";
                    if (lyrics != null && (k.equals("LYRICS") || k.equals("UNSYNCEDLYRICS") || k.equals("SYNCEDLYRICS"))) continue;
                    if (title != null && k.equals("TITLE")) continue;
                    if (artist != null && k.equals("ARTIST")) continue;
                    if (album != null && k.equals("ALBUM")) continue;
                    if (genreEdit != null && k.equals("GENRE")) continue;
                    comments.add(c);
                }
            }
        }
        if (lyrics != null) comments.add(("LYRICS=" + lyrics).getBytes(StandardCharsets.UTF_8));
        if (title != null) comments.add(("TITLE=" + title).getBytes(StandardCharsets.UTF_8));
        if (artist != null) comments.add(("ARTIST=" + artist).getBytes(StandardCharsets.UTF_8));
        if (album != null) comments.add(("ALBUM=" + album).getBytes(StandardCharsets.UTF_8));
        if (genreEdit != null && !genreEdit.isEmpty()) comments.add(("GENRE=" + genreEdit).getBytes(StandardCharsets.UTF_8));
        putLe32(v, vendor.length);
        v.write(vendor);
        putLe32(v, comments.size());
        for (byte[] c : comments) {
            putLe32(v, c.length);
            v.write(c);
        }
        byte[] vb = v.toByteArray();
        if (vb.length > 16_000_000) return false;
        if (vorbisAt >= 0) blocks.get(vorbisAt).data = vb;
        else blocks.add(new Blk(4, vb));

        if (cover != null && cover.length > 0) {
            byte[] mime = mimeOf(cover).getBytes(StandardCharsets.ISO_8859_1);
            java.io.ByteArrayOutputStream pb = new java.io.ByteArrayOutputStream();
            int[] vals = {3, mime.length};
            for (int x : vals) {
                pb.write(x >> 24); pb.write(x >> 16); pb.write(x >> 8); pb.write(x);
            }
            pb.write(mime);
            int[] rest = {0, 0, 0, 24, 0};    // descripción vacía, ancho, alto, profundidad (no se usan)
            for (int i = 0; i < rest.length; i++) {
                int x = rest[i];
                pb.write(x >> 24); pb.write(x >> 16); pb.write(x >> 8); pb.write(x);
            }
            int ln = cover.length;
            pb.write(ln >> 24); pb.write(ln >> 16); pb.write(ln >> 8); pb.write(ln);
            pb.write(cover);
            byte[] pic = pb.toByteArray();
            if (pic.length > 16_000_000) return false;
            blocks.add(new Blk(6, pic));
        }
        out.write(new byte[]{'f', 'L', 'a', 'C'});
        for (Blk k : blocks) {
            out.write(k.type);
            out.write(k.data.length >> 16);
            out.write(k.data.length >> 8);
            out.write(k.data.length);
            out.write(k.data);
        }
        out.write(0x81);                                  // relleno final (último bloque)
        out.write(0);
        out.write(1024 >> 8);
        out.write(1024 & 0xFF);
        out.write(new byte[1024]);
        copyRest(in, audio, out);
        out.flush();
        return true;
    }

    /* ---------------- M4A / MP4 ---------------- */

    private static final class Box {
        final String type;
        final byte[] data;       // contenido (sin la cabecera de 8 bytes)
        Box(String type, byte[] data) { this.type = type; this.data = data; }
    }

    private static String t4(byte[] b, int o) {
        return new String(new char[]{(char) (b[o] & 0xFF), (char) (b[o + 1] & 0xFF), (char) (b[o + 2] & 0xFF), (char) (b[o + 3] & 0xFF)});
    }

    private static byte[] enc4(String t) {
        byte[] r = new byte[4];
        for (int i = 0; i < 4; i++) r[i] = (byte) t.charAt(i);
        return r;
    }

    /** Lee las cajas hijas de b[from, to). */
    private static java.util.List<Box> boxes(byte[] b, int from, int to) {
        java.util.List<Box> l = new java.util.ArrayList<>();
        int p = from;
        while (p + 8 <= to) {
            long sz = be32(b, p);
            if (sz < 8 || p + sz > to) break;
            l.add(new Box(t4(b, p + 4), java.util.Arrays.copyOfRange(b, p + 8, p + (int) sz)));
            p += (int) sz;
        }
        return l;
    }

    private static byte[] ser(java.util.List<Box> l) {
        java.io.ByteArrayOutputStream o = new java.io.ByteArrayOutputStream();
        for (Box x : l) {
            byte[] h = new byte[4];
            putBe32(h, 0, x.data.length + 8L);
            o.write(h, 0, 4);
            o.write(enc4(x.type), 0, 4);
            o.write(x.data, 0, x.data.length);
        }
        return o.toByteArray();
    }

    private static Box item(String type, int dataType, byte[] payload) {
        byte[] d = new byte[16 + payload.length];
        putBe32(d, 0, d.length);
        System.arraycopy(enc4("data"), 0, d, 4, 4);
        putBe32(d, 8, dataType);
        System.arraycopy(payload, 0, d, 16, payload.length);
        return new Box(type, d);
    }

    private static Box find(java.util.List<Box> l, String type) {
        for (Box x : l) if (x.type.equals(type)) return x;
        return null;
    }

    private static void setItem(java.util.List<Box> ilst, String type, Box nu, boolean remove) {
        for (int i = 0; i < ilst.size(); i++) if (ilst.get(i).type.equals(type)) { ilst.remove(i); i--; }
        if (!remove && nu != null) ilst.add(nu);
    }

    /** Suma delta a los desplazamientos de datos (stco/co64) que apuntan después de oldMoovStart. */
    private static void shiftOffsets(byte[] b, int from, int to, long oldMoovStart, long delta) {
        int p = from;
        while (p + 8 <= to) {
            long sz = be32(b, p);
            if (sz < 8 || p + sz > to) break;
            String t = t4(b, p + 4);
            int body = p + 8, end = p + (int) sz;
            if (t.equals("trak") || t.equals("mdia") || t.equals("minf") || t.equals("stbl")) {
                shiftOffsets(b, body, end, oldMoovStart, delta);
            } else if (t.equals("stco") && body + 8 <= end) {
                long n = be32(b, body + 4);
                for (int i = 0; i < n && body + 8 + 4 * (i + 1) <= end; i++) {
                    int o = body + 8 + 4 * i;
                    long v = be32(b, o);
                    if (v >= oldMoovStart) putBe32(b, o, v + delta);
                }
            } else if (t.equals("co64") && body + 8 <= end) {
                long n = be32(b, body + 4);
                for (int i = 0; i < n && body + 8 + 8 * (i + 1) <= end; i++) {
                    int o = body + 8 + 8 * i;
                    long v = (be32(b, o) << 32) | be32(b, o + 4);
                    if (v >= oldMoovStart) {
                        v += delta;
                        putBe32(b, o, v >>> 32);
                        putBe32(b, o + 4, v & 0xFFFFFFFFL);
                    }
                }
            }
            p += (int) sz;
        }
    }

    private static byte[] u8(String s) {
        return s.getBytes(java.nio.charset.StandardCharsets.UTF_8);
    }

    /** Quita de TODAS las demás cajas (otras 'udta', dentro de 'trak'…) las etiquetas que acabamos de cambiar, para que Android no lea una copia vieja. */
    private static Box scrub(Box x, java.util.Set<String> types) {
        if (x.type.equals("trak") || x.type.equals("mdia") || x.type.equals("udta")) {
            java.util.List<Box> kids = new java.util.ArrayList<>();
            for (Box k : boxes(x.data, 0, x.data.length)) kids.add(scrub(k, types));
            return new Box(x.type, ser(kids));
        }
        if (x.type.equals("meta") && x.data.length >= 8) {
            int hdr = be32(x.data, 0) == 0 ? 4 : 0;
            java.util.List<Box> kids = new java.util.ArrayList<>();
            boolean changed = false;
            for (Box k : boxes(x.data, hdr, x.data.length)) {
                if (k.type.equals("ilst")) {
                    java.util.List<Box> keep = new java.util.ArrayList<>();
                    for (Box it : boxes(k.data, 0, k.data.length)) {
                        if (types.contains(it.type)) changed = true;
                        else keep.add(it);
                    }
                    kids.add(new Box("ilst", ser(keep)));
                } else kids.add(k);
            }
            if (!changed) return x;
            byte[] kb = ser(kids);
            byte[] d = new byte[hdr + kb.length];
            System.arraycopy(kb, 0, d, hdr, kb.length);
            return new Box("meta", d);
        }
        return x;
    }

    private static boolean mp4(RandomAccessFile in, OutputStream out, String lyrics, String title, String artist, String album, byte[] cover) throws IOException {
        long len = in.length();
        long moovPos = -1, moovSize = 0;
        long p = 0;
        boolean mdat = false;
        byte[] hd = new byte[16];
        while (p + 8 <= len) {
            in.seek(p);
            in.readFully(hd, 0, 8);
            long sz = be32(hd, 0);
            String t = t4(hd, 4);
            if (sz == 1) { in.readFully(hd, 8, 8); sz = (be32(hd, 8) << 32) | be32(hd, 12); }
            else if (sz == 0) sz = len - p;
            if (sz < 8 || p + sz > len) {
                if (moovPos >= 0 && mdat) break;                       // basura al final del archivo: se conserva tal cual
                why = "caja inválida en " + p + " (" + t + ")";
                return false;
            }
            if (t.equals("moof") && moovPos < 0) { why = "fragmentado con moov al final"; return false; }
            if (t.equals("moov")) { if (moovPos >= 0) { why = "dos moov"; return false; } moovPos = p; moovSize = sz; }
            if (t.equals("mdat")) mdat = true;
            p += sz;
        }
        if (moovPos < 0) { why = "sin moov"; return false; }
        if (!mdat) { why = "sin mdat"; return false; }
        if (moovSize > (64L << 20) || moovSize < 16) { why = "moov de tamaño raro (" + moovSize + ")"; return false; }
        byte[] moov = new byte[(int) moovSize];
        in.seek(moovPos);
        in.readFully(moov);
        java.util.List<Box> mc = boxes(moov, 8, moov.length);
        Box udta = null;                                                // la 'udta' que lleva las etiquetas (puede haber varias)
        for (Box x : mc) {
            if (!x.type.equals("udta")) continue;
            if (find(boxes(x.data, 0, x.data.length), "meta") != null) { udta = x; break; }
            if (udta == null) udta = x;
        }
        java.util.List<Box> uc = udta == null ? new java.util.ArrayList<Box>() : boxes(udta.data, 0, udta.data.length);
        Box meta = find(uc, "meta");
        java.util.List<Box> metaKids = new java.util.ArrayList<>();
        java.util.List<Box> ilst = new java.util.ArrayList<>();
        if (meta != null && meta.data.length >= 4) {
            int hdr = be32(meta.data, 0) == 0 ? 4 : 0;                  // algunas herramientas escriben 'meta' sin versión/flags
            for (Box x : boxes(meta.data, hdr, meta.data.length)) {
                if (x.type.equals("ilst")) ilst.addAll(boxes(x.data, 0, x.data.length));
                else if (!x.type.equals("free")) metaKids.add(x);
            }
        }
        if (find(metaKids, "hdlr") == null) {                          // 'hdlr' del tipo mdir, como pide iTunes
            byte[] d = new byte[4 + 4 + 4 + 12 + 1];
            System.arraycopy(enc4("mdir"), 0, d, 8, 4);
            System.arraycopy(enc4("appl"), 0, d, 12, 4);
            metaKids.add(0, new Box("hdlr", d));
        }
        if (title != null) setItem(ilst, "©nam", item("©nam", 1, u8(title)), title.isEmpty());
        if (artist != null) setItem(ilst, "©ART", item("©ART", 1, u8(artist)), artist.isEmpty());
        if (album != null) setItem(ilst, "©alb", item("©alb", 1, u8(album)), album.isEmpty());
        if (lyrics != null) setItem(ilst, "©lyr", item("©lyr", 1, u8(lyrics)), lyrics.isEmpty());
        if (genreEdit != null) {
            setItem(ilst, "gnre", null, true);                                  // el género numérico antiguo se quita para que no contradiga al nuevo
            setItem(ilst, "©gen", item("©gen", 1, u8(genreEdit)), genreEdit.isEmpty());
        }
        if (cover != null) setItem(ilst, "covr", cover.length > 0 ? item("covr", mimeOf(cover).equals("image/png") ? 14 : 13, cover) : null, cover.length == 0);
        java.util.List<Box> mk = new java.util.ArrayList<>(metaKids);
        mk.add(new Box("ilst", ser(ilst)));
        byte[] mkb = ser(mk);
        byte[] metaData = new byte[4 + mkb.length];
        System.arraycopy(mkb, 0, metaData, 4, mkb.length);
        java.util.List<Box> nuc = new java.util.ArrayList<>();
        for (Box x : uc) if (!x.type.equals("meta")) nuc.add(x);
        nuc.add(new Box("meta", metaData));
        java.util.Set<String> touched = new java.util.HashSet<>();      // etiquetas que cambiamos: no pueden quedar copias viejas en otras cajas
        if (title != null) touched.add("©nam");
        if (artist != null) touched.add("©ART");
        if (album != null) touched.add("©alb");
        if (lyrics != null) touched.add("©lyr");
        if (genreEdit != null) {
            touched.add("©gen");
            touched.add("gnre");
        }
        if (cover != null) touched.add("covr");
        java.util.List<Box> nm = new java.util.ArrayList<>();
        boolean put = false;
        for (Box x : mc) {
            if (x == udta) { nm.add(new Box("udta", ser(nuc))); put = true; }
            else nm.add(touched.isEmpty() ? x : scrub(x, touched));
        }
        if (!put) nm.add(new Box("udta", ser(nuc)));
        byte[] body = ser(nm);
        byte[] nmoov = new byte[8 + body.length];
        putBe32(nmoov, 0, nmoov.length);
        System.arraycopy(enc4("moov"), 0, nmoov, 4, 4);
        System.arraycopy(body, 0, nmoov, 8, body.length);
        shiftOffsets(nmoov, 8, nmoov.length, moovPos, (long) nmoov.length - moovSize);
        in.seek(0);
        byte[] buf = new byte[1 << 16];
        long left = moovPos;
        while (left > 0) {
            int r = in.read(buf, 0, (int) Math.min(buf.length, left));
            if (r <= 0) return false;
            out.write(buf, 0, r);
            left -= r;
        }
        out.write(nmoov);
        copyRest(in, moovPos + moovSize, out);
        return true;
    }

    /** Comprobación del resultado: las cajas deben cuadrar con el tamaño del archivo y el audio (mdat) no cambia. */
    static boolean mp4Ok(File src, File dst) { return mp4Ok(src, dst, java.util.Collections.<String>emptySet()); }

    /** Tipos de elementos (©nam, ©ART, covr…) de la lista de etiquetas del archivo, en cualquier sitio del moov. */
    static java.util.Set<String> ilstTypes(File f) {
        java.util.Set<String> out = new java.util.HashSet<>();
        try (RandomAccessFile in = new RandomAccessFile(f, "r")) {
            long len = in.length(), p = 0;
            byte[] h = new byte[8];
            while (p + 8 <= len) {
                in.seek(p);
                in.readFully(h);
                long sz = be32(h, 0);
                if (sz == 1) { byte[] x = new byte[8]; in.readFully(x); sz = (be32(x, 0) << 32) | be32(x, 4); }
                else if (sz == 0) sz = len - p;
                if (sz < 8 || p + sz > len) break;
                if (t4(h, 4).equals("moov") && sz <= (64L << 20)) {
                    byte[] m = new byte[(int) sz];
                    in.seek(p);
                    in.readFully(m);
                    walkIlst(m, 8, m.length, out, 0);
                }
                p += sz;
            }
        } catch (Exception ignored) { }
        return out;
    }

    private static void walkIlst(byte[] b, int from, int to, java.util.Set<String> out, int depth) {
        if (depth > 8) return;
        for (Box x : boxes(b, from, to)) {
            if (x.type.equals("ilst")) {
                for (Box it : boxes(x.data, 0, x.data.length)) out.add(it.type);
            } else if (x.type.equals("udta") || x.type.equals("trak") || x.type.equals("mdia") || x.type.equals("minf") || x.type.equals("stbl")) {
                walkIlst(x.data, 0, x.data.length, out, depth + 1);
            } else if (x.type.equals("meta") && x.data.length >= 4) {
                walkIlst(x.data, be32(x.data, 0) == 0 ? 4 : 0, x.data.length, out, depth + 1);
            }
        }
    }

    static boolean mp4Ok(File src, File dst, java.util.Set<String> removed) {
        try (RandomAccessFile a = new RandomAccessFile(src, "r"); RandomAccessFile b = new RandomAccessFile(dst, "r")) {
            long ma = mdatSize(a), mb = mdatSize(b);
            if (!(ma > 0 && ma == mb)) { why = "el audio cambiaría de tamaño"; return false; }
            java.util.Set<String> before = ilstTypes(src), after = ilstTypes(dst);
            for (String t : before) {
                if (t.equals("©nam") || t.equals("©ART") || t.equals("©alb") || t.equals("©lyr") || t.equals("covr")) continue;
                if (!after.contains(t)) { why = "se perdería la etiqueta " + t; return false; }
            }
            // título/artista/álbum que ya existían no pueden desaparecer si no se pidió cambiarlos
            for (String t : new String[]{"©nam", "©ART", "©alb"}) {
                if (before.contains(t) && !after.contains(t) && !removed.contains(t)) { why = "se perdería la etiqueta " + t; return false; }
            }
            return true;
        } catch (Exception e) {
            return false;
        }
    }

    private static long mdatSize(RandomAccessFile f) throws IOException {
        long len = f.length(), p = 0, mdat = 0;
        byte[] h = new byte[8];
        boolean moov = false;
        while (p + 8 <= len) {
            f.seek(p);
            f.readFully(h);
            long sz = be32(h, 0);
            String t = t4(h, 4);
            if (sz == 1) { byte[] x = new byte[8]; f.readFully(x); sz = (be32(x, 0) << 32) | be32(x, 4); }
            else if (sz == 0) sz = len - p;
            if (sz < 8 || p + sz > len) break;                         // basura al final: se ignora
            if (t.equals("mdat")) mdat += sz;
            if (t.equals("moov")) moov = true;
            p += sz;
        }
        return moov && mdat > 0 ? mdat : -1;
    }

    /** PNG si la imagen empieza con la firma PNG; si no, JPEG. */
    static String mimeOf(byte[] b) {
        return b.length > 8 && (b[0] & 0xFF) == 0x89 && b[1] == 'P' && b[2] == 'N' && b[3] == 'G' ? "image/png" : "image/jpeg";
    }

    /** Portada incrustada de un MP3 (APIC) o M4A (covr), leída directamente del archivo; null si no hay. */
    static byte[] coverOf(File f) {
        try (RandomAccessFile in = new RandomAccessFile(f, "r")) {
            byte[] h = new byte[10];
            in.readFully(h);
            if (h[0] == 'I' && h[1] == 'D' && h[2] == '3') {
                int ver = h[3] & 0xFF;
                long size = ((h[6] & 0x7FL) << 21) | ((h[7] & 0x7FL) << 14) | ((h[8] & 0x7FL) << 7) | (h[9] & 0x7FL);
                byte[] tag = new byte[(int) Math.min(size, 64L << 20)];
                in.readFully(tag);
                int p = 0;
                while (p + 10 <= tag.length) {
                    if (tag[p] == 0) break;
                    String id = new String(tag, p, 4, StandardCharsets.ISO_8859_1);
                    long fs = ver == 4
                            ? ((tag[p + 4] & 0x7FL) << 21) | ((tag[p + 5] & 0x7FL) << 14) | ((tag[p + 6] & 0x7FL) << 7) | (tag[p + 7] & 0x7FL)
                            : ((tag[p + 4] & 0xFFL) << 24) | ((tag[p + 5] & 0xFFL) << 16) | ((tag[p + 6] & 0xFFL) << 8) | (tag[p + 7] & 0xFFL);
                    if (fs < 0 || p + 10 + fs > tag.length) return null;
                    if (id.equals("APIC")) {
                        int q = p + 10, end = (int) (p + 10 + fs);
                        int enc = tag[q++];
                        while (q < end && tag[q] != 0) q++;        // tipo MIME
                        q += 2;                                      // fin del MIME + tipo de imagen
                        if (enc == 1 || enc == 2) {                  // descripción en UTF-16: termina con dos ceros
                            while (q + 1 < end && !(tag[q] == 0 && tag[q + 1] == 0)) q += 2;
                            q += 2;
                        } else {
                            while (q < end && tag[q] != 0) q++;
                            q++;
                        }
                        if (q > end) return null;
                        return java.util.Arrays.copyOfRange(tag, q, end);
                    }
                    p += 10 + (int) fs;
                }
                return null;
            }
            byte[] all = new byte[(int) Math.min(in.length(), 64L << 20)];
            in.seek(0);
            in.readFully(all);
            return mp4Cover(all, 0, all.length);
        } catch (Exception e) {
            return null;
        }
    }

    private static byte[] mp4Cover(byte[] b, int from, int to) {
        int p = from;
        while (p + 8 <= to) {
            long sz = be32(b, p);
            if (sz == 1) return null;
            if (sz == 0) sz = to - p;
            if (sz < 8 || p + sz > to) return null;
            String t = t4(b, p + 4);
            int body = p + 8, end = (int) (p + sz);
            if (t.equals("covr")) {
                int q = body;                                        // caja 'data': tamaño, 'data', tipo(4), idioma(4), imagen
                if (q + 16 <= end && t4(b, q + 4).equals("data")) return java.util.Arrays.copyOfRange(b, q + 16, q + (int) be32(b, q));
                return null;
            }
            if (t.equals("moov") || t.equals("udta") || t.equals("ilst")) {
                byte[] r = mp4Cover(b, body, end);
                if (r != null) return r;
            } else if (t.equals("meta")) {
                int s0 = body + 4 <= end && body + 12 <= end && isType(b, body + 8) ? body + 4 : body;
                byte[] r = mp4Cover(b, s0, end);
                if (r != null) return r;
            }
            p = end;
        }
        return null;
    }

    private static boolean isType(byte[] b, int o) {
        for (int i = 0; i < 4; i++) {
            int c = b[o + i] & 0xFF;
            if (c < 0x20 || c > 0xFF) return false;
        }
        String s = t4(b, o);
        return s.equals("hdlr") || s.equals("ilst") || s.equals("keys") || s.equals("free");
    }

    /* ---------- Diagnóstico: qué portadas hay realmente dentro del archivo ---------- */

    static String inspect(File f) {
        StringBuilder sb = new StringBuilder();
        try (RandomAccessFile in = new RandomAccessFile(f, "r")) {
            long len = in.length();
            sb.append("tamaño: ").append(len).append(" B\n");
            byte[] h = new byte[10];
            in.readFully(h);
            if (h[0] == 'I' && h[1] == 'D' && h[2] == '3') {
                sb.append("formato: MP3 (ID3v2.").append(h[3]).append(")\n");
                long pos = 0;
                int tagNo = 0;
                while (true) {
                    in.seek(pos);
                    byte[] hh = new byte[10];
                    if (in.read(hh) < 10 || hh[0] != 'I' || hh[1] != 'D' || hh[2] != '3') break;
                    int ver = hh[3] & 0xFF;
                    long size = ((hh[6] & 0x7FL) << 21) | ((hh[7] & 0x7FL) << 14) | ((hh[8] & 0x7FL) << 7) | (hh[9] & 0x7FL);
                    byte[] tag = new byte[(int) Math.min(size, 64L << 20)];
                    in.readFully(tag);
                    tagNo++;
                    sb.append("etiqueta ID3 #").append(tagNo).append(": ").append(size).append(" B, imágenes (APIC): ");
                    int p = 0, apic = 0;
                    StringBuilder sizes = new StringBuilder();
                    while (p + 10 <= tag.length && tag[p] != 0) {
                        String id = new String(tag, p, 4, StandardCharsets.ISO_8859_1);
                        long fs = ver == 4
                                ? ((tag[p + 4] & 0x7FL) << 21) | ((tag[p + 5] & 0x7FL) << 14) | ((tag[p + 6] & 0x7FL) << 7) | (tag[p + 7] & 0x7FL)
                                : ((tag[p + 4] & 0xFFL) << 24) | ((tag[p + 5] & 0xFFL) << 16) | ((tag[p + 6] & 0xFFL) << 8) | (tag[p + 7] & 0xFFL);
                        if (fs < 0 || p + 10 + fs > tag.length) break;
                        if (id.equals("APIC")) {
                            apic++;
                            sizes.append(" ").append(fs).append("B");
                        }
                        p += 10 + (int) fs;
                    }
                    sb.append(apic).append(sizes).append("\n");
                    pos += 10 + size;
                }
                if (len >= 128) {
                    byte[] t3 = new byte[3];
                    in.seek(len - 128);
                    in.readFully(t3);
                    if (t3[0] == 'T' && t3[1] == 'A' && t3[2] == 'G') sb.append("hay etiqueta ID3v1 al final\n");
                }
                byte[] last = new byte[(int) Math.min(len, 400)];
                in.seek(len - last.length);
                in.readFully(last);
                if (new String(last, StandardCharsets.ISO_8859_1).contains("APETAGEX")) sb.append("hay etiqueta APE al final (puede traer otra portada)\n");
            } else {
                byte[] all = new byte[(int) Math.min(len, 64L << 20)];
                in.seek(0);
                in.readFully(all);
                if (all.length > 12 && t4(all, 4).equals("ftyp")) {
                    sb.append("formato: M4A/MP4\n");
                    int[] cnt = new int[3];                      // udta, meta, covr
                    StringBuilder tops = new StringBuilder();
                    int p = 0;
                    while (p + 8 <= all.length) {
                        long sz = be32(all, p);
                        if (sz == 0) sz = all.length - p;
                        if (sz < 8 || p + sz > all.length) break;
                        tops.append(t4(all, p + 4)).append(" ");
                        p += (int) sz;
                    }
                    sb.append("cajas principales: ").append(tops).append("\n");
                    StringBuilder covr = new StringBuilder();
                    mp4Count(all, 0, all.length, cnt, covr, 0);
                    sb.append("cajas udta: ").append(cnt[0]).append(", meta: ").append(cnt[1]).append(", portadas (covr): ").append(cnt[2]).append(covr).append("\n");
                } else if (all.length > 4 && all[0] == 'f' && all[1] == 'L' && all[2] == 'a' && all[3] == 'C') {
                    sb.append("formato: FLAC\n");
                } else {
                    sb.append("formato: no reconocido\n");
                }
            }
        } catch (Exception e) {
            sb.append("error al analizar: ").append(e).append("\n");
        }
        return sb.toString();
    }

    private static void mp4Count(byte[] b, int from, int to, int[] cnt, StringBuilder covr, int depth) {
        int p = from;
        while (p + 8 <= to && depth < 8) {
            long sz = be32(b, p);
            if (sz == 0) sz = to - p;
            if (sz < 8 || p + sz > to) return;
            String t = t4(b, p + 4);
            int body = p + 8, end = (int) (p + sz);
            if (t.equals("udta")) cnt[0]++;
            if (t.equals("meta")) cnt[1]++;
            if (t.equals("covr")) {
                cnt[2]++;
                int q = body, k = 0;
                while (q + 8 <= end) {
                    long ds = be32(b, q);
                    if (ds < 8 || q + ds > end) break;
                    k++;
                    covr.append(" [").append(ds - 16).append("B]");
                    q += (int) ds;
                }
            } else if (t.equals("moov") || t.equals("trak") || t.equals("udta") || t.equals("ilst") || t.equals("mdia")) {
                mp4Count(b, body, end, cnt, covr, depth + 1);
            } else if (t.equals("meta")) {
                int s0 = body + 12 <= end && isType(b, body + 8) ? body + 4 : body;
                mp4Count(b, s0, end, cnt, covr, depth + 1);
            }
            p = end;
        }
    }
}
