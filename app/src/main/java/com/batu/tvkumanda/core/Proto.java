package com.batu.tvkumanda.core;

import java.io.ByteArrayOutputStream;
import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashMap;
import java.util.List;
import java.util.Map;

/** Protobuf'un bu uygulamaya yetecek kadar küçük bir uygulaması (ek kütüphane gerekmesin diye). */
public final class Proto {
    private Proto() {}

    /** Mesaj yazıcı. */
    public static final class W {
        private final ByteArrayOutputStream o = new ByteArrayOutputStream();

        public W varint(int field, long v) {
            tag(field, 0);
            raw(v);
            return this;
        }

        public W bytes(int field, byte[] b) {
            tag(field, 2);
            raw(b.length);
            o.write(b, 0, b.length);
            return this;
        }

        public W str(int field, String s) {
            return bytes(field, s.getBytes(StandardCharsets.UTF_8));
        }

        public W msg(int field, W m) {
            return bytes(field, m.toBytes());
        }

        private void tag(int field, int wireType) {
            raw(((long) field << 3) | wireType);
        }

        private void raw(long v) {
            while ((v & ~0x7FL) != 0) {
                o.write((int) ((v & 0x7F) | 0x80));
                v >>>= 7;
            }
            o.write((int) v);
        }

        public byte[] toBytes() {
            return o.toByteArray();
        }
    }

    /** Ayrıştırılmış mesaj: alan numarası -> değerler (Long ya da byte[]). */
    public static final class Msg {
        private final Map<Integer, List<Object>> fields = new HashMap<>();

        public static Msg parse(byte[] b) throws IOException {
            Msg m = new Msg();
            int[] pos = {0};
            while (pos[0] < b.length) {
                long key = readVarint(b, pos);
                int field = (int) (key >>> 3);
                int wt = (int) (key & 7);
                Object val;
                switch (wt) {
                    case 0:
                        val = readVarint(b, pos);
                        break;
                    case 1:
                        need(b, pos[0], 8);
                        pos[0] += 8;
                        val = null;
                        break;
                    case 2: {
                        int len = (int) readVarint(b, pos);
                        need(b, pos[0], len);
                        byte[] v = new byte[len];
                        System.arraycopy(b, pos[0], v, 0, len);
                        pos[0] += len;
                        val = v;
                        break;
                    }
                    case 5:
                        need(b, pos[0], 4);
                        pos[0] += 4;
                        val = null;
                        break;
                    default:
                        throw new IOException("Bilinmeyen protobuf tipi: " + wt);
                }
                if (val != null) {
                    List<Object> l = m.fields.get(field);
                    if (l == null) {
                        l = new ArrayList<>();
                        m.fields.put(field, l);
                    }
                    l.add(val);
                }
            }
            return m;
        }

        public boolean has(int field) {
            return fields.containsKey(field);
        }

        public long num(int field, long def) {
            List<Object> l = fields.get(field);
            if (l == null || !(l.get(0) instanceof Long)) return def;
            return (Long) l.get(0);
        }

        public byte[] bytes(int field) {
            List<Object> l = fields.get(field);
            if (l == null || !(l.get(0) instanceof byte[])) return new byte[0];
            return (byte[]) l.get(0);
        }

        public String str(int field) {
            return new String(bytes(field), StandardCharsets.UTF_8);
        }

        public Msg sub(int field) throws IOException {
            return parse(bytes(field));
        }
    }

    private static void need(byte[] b, int pos, int n) throws IOException {
        if (n < 0 || pos + n > b.length) throw new IOException("Kesik protobuf mesajı");
    }

    private static long readVarint(byte[] b, int[] pos) throws IOException {
        long result = 0;
        for (int shift = 0; shift < 64; shift += 7) {
            need(b, pos[0], 1);
            int x = b[pos[0]++] & 0xFF;
            result |= (long) (x & 0x7F) << shift;
            if ((x & 0x80) == 0) return result;
        }
        throw new IOException("Hatalı varint");
    }

    /** Uzunluk önekli (varint) çerçeve yazar. */
    public static void writeFrame(OutputStream out, byte[] payload) throws IOException {
        ByteArrayOutputStream o = new ByteArrayOutputStream();
        long v = payload.length;
        while ((v & ~0x7FL) != 0) {
            o.write((int) ((v & 0x7F) | 0x80));
            v >>>= 7;
        }
        o.write((int) v);
        o.write(payload, 0, payload.length);
        out.write(o.toByteArray());
        out.flush();
    }

    /** Bir çerçeve okur. Bağlantı kapanırsa EOFException atar. */
    public static byte[] readFrame(InputStream in) throws IOException {
        long len = 0;
        for (int shift = 0; ; shift += 7) {
            if (shift >= 35) throw new IOException("Hatalı mesaj uzunluğu");
            int x = in.read();
            if (x < 0) throw new EOFException("Bağlantı kapandı");
            len |= (long) (x & 0x7F) << shift;
            if ((x & 0x80) == 0) break;
        }
        if (len > 1_000_000) throw new IOException("Mesaj çok büyük");
        byte[] buf = new byte[(int) len];
        int off = 0;
        while (off < buf.length) {
            int n = in.read(buf, off, buf.length - off);
            if (n < 0) throw new EOFException("Bağlantı kapandı");
            off += n;
        }
        return buf;
    }
}
