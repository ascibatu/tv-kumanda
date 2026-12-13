package com.batu.tvkumanda;

import android.content.Context;
import android.net.nsd.NsdManager;
import android.net.nsd.NsdServiceInfo;
import android.net.wifi.WifiManager;
import android.os.Handler;
import android.os.Looper;

import android.os.Build;

import java.net.Inet4Address;
import java.net.InetAddress;
import java.util.ArrayDeque;
import java.util.ArrayList;
import java.util.List;

/** Ağdaki Android TV'leri mDNS ile bulur (servis tipi: _androidtvremote2._tcp). */
final class Discovery {
    interface Callback {
        void onFound(String name, String host);
        void onError(String message);
    }

    private static final String SERVICE_TYPE = "_androidtvremote2._tcp";

    private final NsdManager nsd;
    private final WifiManager wifi;
    private final Callback callback;
    private final Handler ui = new Handler(Looper.getMainLooper());
    private final ArrayDeque<NsdServiceInfo> queue = new ArrayDeque<>();
    private NsdManager.DiscoveryListener listener;
    private WifiManager.MulticastLock lock;
    private boolean resolving;
    private boolean active;

    Discovery(Context ctx, Callback callback) {
        this.nsd = (NsdManager) ctx.getSystemService(Context.NSD_SERVICE);
        this.wifi = (WifiManager) ctx.getApplicationContext().getSystemService(Context.WIFI_SERVICE);
        this.callback = callback;
    }

    void start() {
        if (active) return;
        active = true;
        if (wifi != null) {
            lock = wifi.createMulticastLock("tv-kumanda");
            lock.setReferenceCounted(false);
            lock.acquire();
        }
        listener = new NsdManager.DiscoveryListener() {
            @Override public void onDiscoveryStarted(String serviceType) {}
            @Override public void onDiscoveryStopped(String serviceType) {}
            @Override public void onServiceLost(NsdServiceInfo info) {}

            @Override public void onServiceFound(final NsdServiceInfo info) {
                ui.post(new Runnable() {
                    @Override public void run() {
                        if (!active) return;
                        queue.add(info);
                        resolveNext();
                    }
                });
            }

            @Override public void onStartDiscoveryFailed(String serviceType, final int errorCode) {
                ui.post(new Runnable() {
                    @Override public void run() {
                        callback.onError("Arama başlatılamadı (hata " + errorCode + ")");
                    }
                });
            }

            @Override public void onStopDiscoveryFailed(String serviceType, int errorCode) {}
        };
        try {
            nsd.discoverServices(SERVICE_TYPE, NsdManager.PROTOCOL_DNS_SD, listener);
        } catch (Exception e) {
            listener = null;
            callback.onError("Arama başlatılamadı: " + e.getMessage());
        }
    }

    void stop() {
        active = false;
        queue.clear();
        resolving = false;
        if (listener != null) {
            try {
                nsd.stopServiceDiscovery(listener);
            } catch (Exception ignored) {
                // zaten durmuş
            }
            listener = null;
        }
        if (lock != null) {
            try { lock.release(); } catch (Exception ignored) {}
            lock = null;
        }
    }

    /**
     * TV birden çok adres duyurabilir (ör. 192.168.1.190 ve 169.254.x.x). Telefondan erişilebilen
     * normal bir IPv4 adresini seç; 169.254.x.x ve fe80:: gibi yerel bağlantı adreslerini en sona bırak.
     */
    @SuppressWarnings("deprecation")
    static InetAddress bestAddress(NsdServiceInfo info) {
        List<InetAddress> all = new ArrayList<>();
        if (Build.VERSION.SDK_INT >= 34) all.addAll(info.getHostAddresses());
        if (info.getHost() != null && !all.contains(info.getHost())) all.add(info.getHost());
        InetAddress best = null;
        int bestScore = -1;
        for (InetAddress a : all) {
            int score = a.isLinkLocalAddress() ? 0 : (a instanceof Inet4Address ? 2 : 1);
            if (score > bestScore) {
                best = a;
                bestScore = score;
            }
        }
        return best;
    }

    @SuppressWarnings("deprecation")
    private void resolveNext() {
        // NsdManager aynı anda tek çözümleme yapabilir; sırayla ilerle
        if (resolving || queue.isEmpty() || !active) return;
        resolving = true;
        NsdServiceInfo info = queue.poll();
        try {
            nsd.resolveService(info, new NsdManager.ResolveListener() {
                @Override public void onResolveFailed(NsdServiceInfo i, int errorCode) {
                    ui.post(new Runnable() {
                        @Override public void run() {
                            resolving = false;
                            resolveNext();
                        }
                    });
                }

                @Override public void onServiceResolved(final NsdServiceInfo i) {
                    ui.post(new Runnable() {
                        @Override public void run() {
                            resolving = false;
                            InetAddress addr = bestAddress(i);
                            if (active && addr != null) callback.onFound(i.getServiceName(), addr.getHostAddress());
                            resolveNext();
                        }
                    });
                }
            });
        } catch (Exception e) {
            resolving = false;
            resolveNext();
        }
    }
}
