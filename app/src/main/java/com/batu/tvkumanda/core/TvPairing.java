package com.batu.tvkumanda.core;

import java.io.Closeable;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.security.KeyStore;
import java.security.MessageDigest;
import java.security.interfaces.RSAPublicKey;

import javax.net.ssl.SSLSocket;

/**
 * Eşleştirme (port 6467). start() sonrası TV ekranında 6 haneli kod çıkar; finish(kod) ile biter.
 * Mesajlar polo.proto'daki OuterMessage biçimindedir.
 */
public final class TvPairing implements Closeable {
    public static final int PORT = 6467;

    private final SSLSocket socket;
    private final InputStream in;
    private final OutputStream out;
    private final RSAPublicKey clientKey;

    private TvPairing(SSLSocket socket, RSAPublicKey clientKey) throws IOException {
        this.socket = socket;
        this.in = socket.getInputStream();
        this.out = socket.getOutputStream();
        this.clientKey = clientKey;
    }

    /** Eşleştirmeyi başlatır; dönünce TV kodu ekranda gösteriyordur. */
    public static TvPairing start(String host, KeyStore ks, String clientName) throws Exception {
        TvPairing p = new TvPairing(Tls.open(host, PORT, ks), Tls.clientKey(ks));
        try {
            p.send(outer().msg(10, new Proto.W().str(1, "atvremote").str(2, clientName)));
            while (true) {
                Proto.Msg m = p.receive();
                if (m.has(11)) { // pairing_request_ack -> options
                    p.send(outer().msg(20, new Proto.W()
                            .msg(1, encoding())
                            .varint(3, 1))); // ROLE_TYPE_INPUT
                } else if (m.has(20)) { // options -> configuration
                    p.send(outer().msg(30, new Proto.W()
                            .msg(1, encoding())
                            .varint(2, 1)));
                } else if (m.has(31)) { // configuration_ack: kod ekranda
                    return p;
                } else {
                    throw new IOException("Beklenmeyen eşleştirme mesajı");
                }
            }
        } catch (Exception e) {
            p.close();
            throw e;
        }
    }

    /**
     * TV'de görünen kodu gönderir. Kod yanlışsa WrongCodeException atar (bağlantı açık kalır, tekrar denenebilir).
     */
    public void finish(String code) throws Exception {
        code = code.trim().toUpperCase(java.util.Locale.US);
        if (!code.matches("[0-9A-F]{6}")) throw new WrongCodeException("Kod 6 karakter olmalı (0-9, A-F)");
        RSAPublicKey serverKey = (RSAPublicKey) socket.getSession().getPeerCertificates()[0].getPublicKey();
        byte[] secret = secret(clientKey, serverKey, code);
        if ((secret[0] & 0xFF) != Integer.parseInt(code.substring(0, 2), 16)) {
            throw new WrongCodeException("Kod yanlış, TV ekranındaki kodu tekrar kontrol edin");
        }
        send(outer().msg(40, new Proto.W().bytes(1, secret)));
        Proto.Msg m = receive();
        if (!m.has(41)) throw new IOException("TV kodu onaylamadı");
    }

    static byte[] secret(RSAPublicKey client, RSAPublicKey server, String code) throws Exception {
        MessageDigest h = MessageDigest.getInstance("SHA-256");
        h.update(Tls.unsigned(client.getModulus()));
        h.update(Tls.unsigned(client.getPublicExponent()));
        h.update(Tls.unsigned(server.getModulus()));
        h.update(Tls.unsigned(server.getPublicExponent()));
        h.update(hex(code.substring(2)));
        return h.digest();
    }

    private static byte[] hex(String s) {
        byte[] r = new byte[s.length() / 2];
        for (int i = 0; i < r.length; i++) r[i] = (byte) Integer.parseInt(s.substring(2 * i, 2 * i + 2), 16);
        return r;
    }

    private static Proto.W outer() {
        return new Proto.W().varint(1, 2).varint(2, 200); // protocol_version=2, STATUS_OK
    }

    private static Proto.W encoding() {
        return new Proto.W().varint(1, 3).varint(2, 6); // HEXADECIMAL, 6 karakter
    }

    private void send(Proto.W m) throws IOException {
        Proto.writeFrame(out, m.toBytes());
    }

    private Proto.Msg receive() throws IOException {
        Proto.Msg m = Proto.Msg.parse(Proto.readFrame(in));
        long status = m.num(2, 200);
        if (status != 200) throw new IOException("TV eşleştirmeyi reddetti (durum " + status + ")");
        return m;
    }

    @Override
    public void close() {
        try { socket.close(); } catch (Exception ignored) {}
    }

    public static final class WrongCodeException extends Exception {
        public WrongCodeException(String msg) { super(msg); }
    }
}
