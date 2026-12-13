package com.batu.tvkumanda.core;

import java.io.ByteArrayInputStream;
import java.io.ByteArrayOutputStream;
import java.io.File;
import java.io.FileInputStream;
import java.io.FileOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.math.BigInteger;
import java.nio.charset.StandardCharsets;
import java.security.KeyPair;
import java.security.KeyPairGenerator;
import java.security.KeyStore;
import java.security.SecureRandom;
import java.security.Signature;
import java.security.cert.Certificate;
import java.security.cert.CertificateFactory;
import java.security.cert.X509Certificate;
import java.text.SimpleDateFormat;
import java.util.Date;
import java.util.Locale;
import java.util.TimeZone;

/**
 * Kumandanın TV'ye kendini tanıttığı istemci sertifikası.
 * Kendinden imzalı bir X.509 sertifikası elle (DER) üretilir; ek kütüphane gerekmez.
 */
public final class CertUtil {
    public static final String ALIAS = "kumanda";
    public static final char[] PASSWORD = "tvkumanda".toCharArray();

    private CertUtil() {}

    /** Dosyadaki anahtar deposunu yükler; yoksa yeni sertifika üretip kaydeder. */
    public static KeyStore loadOrCreate(File file) throws Exception {
        KeyStore ks = KeyStore.getInstance("PKCS12");
        if (file.exists() && file.length() > 0) {
            try (InputStream in = new FileInputStream(file)) {
                ks.load(in, PASSWORD);
                if (ks.containsAlias(ALIAS)) return ks;
            } catch (Exception ignored) {
                // bozuk dosya: yeniden üret
            }
        }
        ks = create("atvremote");
        File tmp = new File(file.getPath() + ".tmp");
        try (OutputStream out = new FileOutputStream(tmp)) {
            ks.store(out, PASSWORD);
        }
        if (!tmp.renameTo(file)) throw new IOException("Sertifika kaydedilemedi");
        return ks;
    }

    public static KeyStore create(String commonName) throws Exception {
        KeyPairGenerator g = KeyPairGenerator.getInstance("RSA");
        g.initialize(2048, new SecureRandom());
        KeyPair kp = g.generateKeyPair();

        byte[] algId = seq(oid("1.2.840.113549.1.1.11"), new byte[] {0x05, 0x00}); // sha256WithRSA
        byte[] name = seq(set(seq(oid("2.5.4.3"), tlv(0x0C, commonName.getBytes(StandardCharsets.UTF_8)))));
        long now = System.currentTimeMillis();
        byte[] validity = seq(utcTime(new Date(now - 86_400_000L)), utcTime(new Date(now + 3650L * 86_400_000L)));
        byte[] basicConstraints = seq(oid("2.5.29.19"),
                tlv(0x04, seq(new byte[] {0x01, 0x01, (byte) 0xFF}, integer(BigInteger.ZERO))));
        byte[] san = seq(oid("2.5.29.17"),
                tlv(0x04, seq(tlv(0x82, commonName.getBytes(StandardCharsets.US_ASCII)))));
        byte[] extensions = tlv(0xA3, seq(basicConstraints, san));

        byte[] tbs = seq(
                tlv(0xA0, integer(BigInteger.valueOf(2))), // v3
                integer(new BigInteger(63, new SecureRandom()).add(BigInteger.ONE)),
                algId, name, validity, name,
                kp.getPublic().getEncoded(), // SubjectPublicKeyInfo
                extensions);

        Signature s = Signature.getInstance("SHA256withRSA");
        s.initSign(kp.getPrivate());
        s.update(tbs);
        byte[] sig = s.sign();
        byte[] bitString = new byte[sig.length + 1];
        System.arraycopy(sig, 0, bitString, 1, sig.length);
        byte[] der = seq(tbs, algId, tlv(0x03, bitString));

        X509Certificate cert = (X509Certificate) CertificateFactory.getInstance("X.509")
                .generateCertificate(new ByteArrayInputStream(der));
        KeyStore ks = KeyStore.getInstance("PKCS12");
        ks.load(null, null);
        ks.setKeyEntry(ALIAS, kp.getPrivate(), PASSWORD, new Certificate[] {cert});
        return ks;
    }

    // --- DER yardımcıları ---

    private static byte[] tlv(int tag, byte[] value) {
        ByteArrayOutputStream o = new ByteArrayOutputStream();
        o.write(tag);
        int len = value.length;
        if (len < 0x80) {
            o.write(len);
        } else if (len < 0x100) {
            o.write(0x81);
            o.write(len);
        } else if (len < 0x10000) {
            o.write(0x82);
            o.write(len >> 8);
            o.write(len & 0xFF);
        } else {
            o.write(0x83);
            o.write(len >> 16);
            o.write((len >> 8) & 0xFF);
            o.write(len & 0xFF);
        }
        o.write(value, 0, value.length);
        return o.toByteArray();
    }

    private static byte[] concat(byte[]... parts) {
        ByteArrayOutputStream o = new ByteArrayOutputStream();
        for (byte[] p : parts) o.write(p, 0, p.length);
        return o.toByteArray();
    }

    private static byte[] seq(byte[]... parts) {
        return tlv(0x30, concat(parts));
    }

    private static byte[] set(byte[]... parts) {
        return tlv(0x31, concat(parts));
    }

    private static byte[] integer(BigInteger v) {
        return tlv(0x02, v.toByteArray());
    }

    private static byte[] utcTime(Date d) {
        SimpleDateFormat f = new SimpleDateFormat("yyMMddHHmmss'Z'", Locale.US);
        f.setTimeZone(TimeZone.getTimeZone("UTC"));
        return tlv(0x17, f.format(d).getBytes(StandardCharsets.US_ASCII));
    }

    private static byte[] oid(String dotted) {
        String[] p = dotted.split("\\.");
        ByteArrayOutputStream o = new ByteArrayOutputStream();
        o.write(Integer.parseInt(p[0]) * 40 + Integer.parseInt(p[1]));
        for (int i = 2; i < p.length; i++) {
            long v = Long.parseLong(p[i]);
            byte[] tmp = new byte[10];
            int n = 0;
            do {
                tmp[n++] = (byte) (v & 0x7F);
                v >>>= 7;
            } while (v != 0);
            for (int j = n - 1; j >= 0; j--) o.write(tmp[j] | (j > 0 ? 0x80 : 0));
        }
        return tlv(0x06, o.toByteArray());
    }
}
