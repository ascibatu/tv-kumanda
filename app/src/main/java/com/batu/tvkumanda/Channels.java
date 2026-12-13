package com.batu.tvkumanda;

import android.content.SharedPreferences;

import java.util.Map;
import java.util.TreeMap;
import java.util.regex.Matcher;
import java.util.regex.Pattern;

/**
 * Kullanıcının kanal listesi (numara -> ad). TV hangi kanalın açık olduğunu bildirmediği için
 * kanal adı bu listeden ve uygulamadan basılan tuşlardan çıkarılır.
 */
final class Channels {
    static final String EXAMPLE =
            "1 TRT 1\n2 ATV\n3 Kanal D\n4 Show TV\n5 Star TV\n6 TV8\n7 NOW\n8 Kanal 7";

    private static final Pattern LINE = Pattern.compile("^\\s*(\\d{1,4})\\s*[.):\\-]?\\s+(.+?)\\s*$");

    private final SharedPreferences prefs;
    private final TreeMap<Integer, String> list = new TreeMap<>();

    Channels(SharedPreferences prefs) {
        this.prefs = prefs;
        parseInto(prefs.getString("channels", EXAMPLE), list);
    }

    Map<Integer, String> all() {
        return list;
    }

    String name(int number) {
        return list.get(number);
    }

    /** "2 · ATV" ya da listede yoksa "Kanal 2". */
    String label(int number) {
        String n = name(number);
        return n == null ? "Kanal " + number : number + " · " + n;
    }

    String asText() {
        StringBuilder b = new StringBuilder();
        for (Map.Entry<Integer, String> e : list.entrySet()) {
            if (b.length() > 0) b.append('\n');
            b.append(e.getKey()).append(' ').append(e.getValue());
        }
        return b.toString();
    }

    /** Metni kaydeder; anlaşılmayan satırları atlar. Kaydedilen kanal sayısını döner. */
    int save(String text) {
        TreeMap<Integer, String> parsed = new TreeMap<>();
        parseInto(text, parsed);
        list.clear();
        list.putAll(parsed);
        prefs.edit().putString("channels", asText()).apply();
        return list.size();
    }

    boolean isExample() {
        return !prefs.contains("channels");
    }

    private static void parseInto(String text, TreeMap<Integer, String> out) {
        if (text == null) return;
        for (String line : text.split("\n")) {
            Matcher m = LINE.matcher(line);
            if (m.matches()) {
                try {
                    out.put(Integer.parseInt(m.group(1)), m.group(2));
                } catch (NumberFormatException ignored) {
                }
            }
        }
    }
}
