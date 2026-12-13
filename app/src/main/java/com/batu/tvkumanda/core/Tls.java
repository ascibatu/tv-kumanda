package com.batu.tvkumanda.core;

import java.math.BigInteger;
import java.net.InetSocketAddress;
import java.security.KeyStore;
import java.security.cert.X509Certificate;
import java.security.interfaces.RSAPublicKey;

import javax.net.ssl.KeyManagerFactory;
import javax.net.ssl.SSLContext;
import javax.net.ssl.SSLSocket;
import javax.net.ssl.TrustManager;
import javax.net.ssl.X509TrustManager;

/** TV ile TLS bağlantısı. TV'nin sertifikası kendinden imzalıdır, bu yüzden her sertifika kabul edilir. */
final class Tls {
    private Tls() {}

    static SSLSocket open(String host, int port, KeyStore ks) throws Exception {
        KeyManagerFactory kmf = KeyManagerFactory.getInstance(KeyManagerFactory.getDefaultAlgorithm());
        kmf.init(ks, CertUtil.PASSWORD);
        TrustManager[] trustAll = {new X509TrustManager() {
            @Override public void checkClientTrusted(X509Certificate[] c, String a) {}
            @Override public void checkServerTrusted(X509Certificate[] c, String a) {}
            @Override public X509Certificate[] getAcceptedIssuers() { return new X509Certificate[0]; }
        }};
        SSLContext ctx = SSLContext.getInstance("TLS");
        ctx.init(kmf.getKeyManagers(), trustAll, null);
        SSLSocket s = (SSLSocket) ctx.getSocketFactory().createSocket();
        try {
            s.connect(new InetSocketAddress(host, port), 5000);
            s.setSoTimeout(15000);
            s.setTcpNoDelay(true);
            s.startHandshake();
        } catch (Exception e) {
            try { s.close(); } catch (Exception ignored) {}
            throw e;
        }
        return s;
    }

    static RSAPublicKey clientKey(KeyStore ks) throws Exception {
        return (RSAPublicKey) ks.getCertificate(CertUtil.ALIAS).getPublicKey();
    }

    /** İşaretsiz, baştaki sıfırları atılmış big-endian bayt dizisi. */
    static byte[] unsigned(BigInteger v) {
        byte[] b = v.toByteArray();
        int i = 0;
        while (i < b.length - 1 && b[i] == 0) i++;
        byte[] r = new byte[b.length - i];
        System.arraycopy(b, i, r, 0, r.length);
        return r;
    }
}
