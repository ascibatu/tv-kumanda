package com.batu.tvkumanda.core;

import java.io.EOFException;
import java.io.IOException;
import java.io.InputStream;
import java.io.OutputStream;
import java.net.SocketException;
import java.security.KeyStore;

import javax.net.ssl.SSLException;
import javax.net.ssl.SSLSocket;

/**
 * Kumanda bağlantısı (port 6466). Mesajlar remotemessage.proto'daki RemoteMessage biçimindedir.
 */
public final class TvRemote {
    public static final int PORT = 6466;

    // Desteklenen özellikler: PING | KEY | IME (açık uygulamayı bildirir) | POWER | VOLUME | APP_LINK
    private static final int FEATURES = 1 | 2 | 4 | 32 | 64 | 512;
    private static final int SHORT_PRESS = 3;

    public interface Listener {
        void onPower(boolean on);
        void onVolume(int level, int max, boolean muted);
        /** TV'de öne gelen uygulamanın paket adı (ör. com.google.android.youtube.tv). */
        void onApp(String packageName);
        void onDisconnected(Exception e);
    }

    /** TV bu cihazı tanımıyor: önce eşleştirme gerekli. */
    public static final class NeedsPairingException extends Exception {
        public NeedsPairingException(Throwable cause) { super("Eşleştirme gerekli", cause); }
    }

    private final SSLSocket socket;
    private final InputStream in;
    private final OutputStream out;
    private volatile Listener listener;
    private volatile boolean closed;

    private TvRemote(SSLSocket socket) throws IOException {
        this.socket = socket;
        this.in = socket.getInputStream();
        this.out = socket.getOutputStream();
    }

    /** Bağlanır ve TV hazır olana kadar bekler (engelleyici; arka planda çağırın). */
    public static TvRemote connect(String host, KeyStore ks, Listener listener) throws Exception {
        SSLSocket s;
        try {
            s = Tls.open(host, PORT, ks);
        } catch (SSLException e) {
            throw new NeedsPairingException(e);
        }
        TvRemote r = new TvRemote(s);
        r.listener = listener;
        try {
            while (true) {
                Proto.Msg m;
                try {
                    m = Proto.Msg.parse(Proto.readFrame(r.in));
                } catch (SSLException | EOFException e) {
                    // TV sertifikamızı tanımazsa bağlantıyı hemen keser
                    throw new NeedsPairingException(e);
                } catch (SocketException e) {
                    throw new NeedsPairingException(e);
                }
                if (r.handle(m)) break; // remote_start geldi: hazır
            }
        } catch (Exception e) {
            r.closeQuietly();
            throw e;
        }
        s.setSoTimeout(30000); // TV birkaç saniyede bir ping atar; 30 sn sessizlik = kopma
        Thread t = new Thread(r::readLoop, "tv-okuyucu");
        t.setDaemon(true);
        t.start();
        return r;
    }

    private void readLoop() {
        Exception err = null;
        try {
            while (!closed) handle(Proto.Msg.parse(Proto.readFrame(in)));
        } catch (Exception e) {
            err = e;
        }
        closeQuietly();
        Listener l = listener;
        if (l != null) l.onDisconnected(err);
    }

    /** Gelen mesajı işler. remote_start ise true döner. */
    private boolean handle(Proto.Msg m) throws IOException {
        if (m.has(1)) { // remote_configure
            send(new Proto.W().msg(1, new Proto.W()
                    .varint(1, FEATURES)
                    .msg(2, new Proto.W()
                            .varint(3, 1)
                            .str(4, "1")
                            .str(5, "atvremote")
                            .str(6, "1.0.0"))));
        } else if (m.has(2)) { // remote_set_active
            send(new Proto.W().msg(2, new Proto.W().varint(1, FEATURES)));
        } else if (m.has(8)) { // ping
            Proto.Msg p = m.sub(8);
            send(new Proto.W().msg(9, new Proto.W().varint(1, p.num(1, 0))));
        } else if (m.has(20)) { // remote_ime_key_inject: açık uygulama
            String pkg = m.sub(20).sub(1).str(12);
            Listener l = listener;
            if (l != null && !pkg.isEmpty()) l.onApp(pkg);
        } else if (m.has(50)) { // ses bilgisi
            Proto.Msg v = m.sub(50);
            Listener l = listener;
            if (l != null) l.onVolume((int) v.num(7, 0), (int) v.num(6, 0), v.num(8, 0) != 0);
        } else if (m.has(40)) { // remote_start
            boolean on = m.sub(40).num(1, 0) != 0;
            Listener l = listener;
            if (l != null) l.onPower(on);
            return true;
        }
        return false;
    }

    /** Android tuş kodu gönderir (ör. 24 = ses aç). Engelleyici; arka planda çağırın. */
    public void sendKey(int keyCode) throws IOException {
        send(new Proto.W().msg(10, new Proto.W().varint(1, keyCode).varint(2, SHORT_PRESS)));
    }

    /** Uygulama açar: paket adı (com.netflix.ninja) ya da bağlantı (https://www.youtube.com). */
    public void launchApp(String linkOrPackage) throws IOException {
        String link = linkOrPackage.contains("://") ? linkOrPackage : "market://launch?id=" + linkOrPackage;
        send(new Proto.W().msg(90, new Proto.W().str(1, link)));
    }

    private synchronized void send(Proto.W m) throws IOException {
        if (closed) throw new IOException("Bağlantı kapalı");
        Proto.writeFrame(out, m.toBytes());
    }

    public boolean isConnected() {
        return !closed;
    }

    public void close() {
        listener = null;
        closeQuietly();
    }

    private void closeQuietly() {
        closed = true;
        try { socket.close(); } catch (Exception ignored) {}
    }

    // Sık kullanılan Android tuş kodları
    public static final int KEY_HOME = 3, KEY_BACK = 4, KEY_UP = 19, KEY_DOWN = 20, KEY_LEFT = 21,
            KEY_RIGHT = 22, KEY_OK = 23, KEY_VOL_UP = 24, KEY_VOL_DOWN = 25, KEY_POWER = 26,
            KEY_PLAY_PAUSE = 85, KEY_MUTE = 164, KEY_CH_UP = 166, KEY_CH_DOWN = 167, KEY_TV = 170,
            KEY_SETTINGS = 176, KEY_MENU = 82, KEY_INPUT = 178, KEY_INFO = 165, KEY_GUIDE = 172,
            KEY_REWIND = 89, KEY_FORWARD = 90;

    /** Rakam tuşu: 0–9 -> KEYCODE_0..KEYCODE_9 (7..16). */
    public static int digitKey(int digit) {
        return 7 + digit;
    }
}
