package com.batu.tvkumanda;

import java.util.HashMap;
import java.util.Locale;
import java.util.Map;

/** TV uygulamaları: kısayollar ve paket adından okunur isim. */
final class Apps {
    static final class App {
        final String icon, name, launch;
        final int color;

        App(String icon, String name, String launch, int color) {
            this.icon = icon;
            this.name = name;
            this.launch = launch;
            this.color = color;
        }
    }

    /** Uygulamalar sekmesindeki kısayollar. launch: paket adı ya da bağlantı. */
    static final App[] SHORTCUTS = {
            new App("▶", "YouTube", "https://www.youtube.com", 0xFF8E1B1B),
            new App("N", "Netflix", "com.netflix.ninja", 0xFF6B0F14),
            new App("◆", "Prime Video", "com.amazon.amazonvideo.livingroom", 0xFF0F4C75),
            new App("✦", "Disney+", "com.disney.disneyplus", 0xFF1B2B6B),
            new App("♫", "YouTube Music", "com.google.android.youtube.tvmusic", 0xFF5A1E3A),
            new App("●", "Spotify", "com.spotify.tv.android", 0xFF14532D),
    };

    private static final Map<String, String[]> KNOWN = new HashMap<>();

    static {
        KNOWN.put("com.google.android.youtube.tv", new String[] {"▶", "YouTube"});
        KNOWN.put("com.google.android.youtube.tvkids", new String[] {"▶", "YouTube Kids"});
        KNOWN.put("com.google.android.youtube.tvmusic", new String[] {"♫", "YouTube Music"});
        KNOWN.put("com.netflix.ninja", new String[] {"N", "Netflix"});
        KNOWN.put("com.amazon.amazonvideo.livingroom", new String[] {"◆", "Prime Video"});
        KNOWN.put("com.disney.disneyplus", new String[] {"✦", "Disney+"});
        KNOWN.put("com.spotify.tv.android", new String[] {"●", "Spotify"});
        KNOWN.put("com.google.android.tvlauncher", new String[] {"⌂", "Ana ekran"});
        KNOWN.put("com.google.android.apps.tv.launcherx", new String[] {"⌂", "Ana ekran"});
        KNOWN.put("com.android.tv.settings", new String[] {"⚙", "Ayarlar"});
        KNOWN.put("com.google.android.katniss", new String[] {"🎙", "Google Asistan"});
        KNOWN.put("com.google.android.apps.mediashell", new String[] {"📲", "Chromecast yayını"});
        KNOWN.put("com.android.vending", new String[] {"⬇", "Play Store"});
    }

    /** Canlı TV / yayın uygulaması mı? Üreticiye göre paket adı değiştiği için tahmine dayanır. */
    static boolean isLiveTv(String pkg) {
        if (pkg == null) return false;
        String p = pkg.toLowerCase(Locale.US);
        if (p.contains("launcher") || p.contains("settings")) return false;
        return p.equals("com.google.android.tv") || p.equals("com.android.tv")
                || p.contains("livetv") || p.contains("tvcenter") || p.contains("tvplayer")
                || p.contains("tvinput") || p.contains("dtv") || p.contains("atv.tv")
                || p.contains("tv.tuner") || p.contains("channel");
    }

    static boolean isHome(String pkg) {
        return pkg != null && pkg.toLowerCase(Locale.US).contains("launcher");
    }

    /** {simge, isim} */
    static String[] describe(String pkg) {
        String[] k = KNOWN.get(pkg);
        if (k != null) return k;
        if (isLiveTv(pkg)) return new String[] {"📡", "Canlı TV"};
        if (isHome(pkg)) return new String[] {"⌂", "Ana ekran"};
        // bilinmeyen: paket adının son anlamlı parçası
        String[] parts = pkg.split("\\.");
        String last = parts[parts.length - 1];
        if ((last.equals("tv") || last.equals("android") || last.equals("app")) && parts.length > 1)
            last = parts[parts.length - 2];
        return new String[] {"▣", last.substring(0, 1).toUpperCase(Locale.ROOT) + last.substring(1)};
    }
}
