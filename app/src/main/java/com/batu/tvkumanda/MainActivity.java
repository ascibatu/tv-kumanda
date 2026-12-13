package com.batu.tvkumanda;

import android.app.Activity;
import android.app.AlertDialog;
import android.content.ActivityNotFoundException;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.StateListDrawable;
import android.net.Uri;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.text.InputFilter;
import android.text.InputType;
import android.view.Gravity;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.inputmethod.InputMethodManager;
import android.widget.EditText;
import android.widget.FrameLayout;
import android.widget.LinearLayout;
import android.widget.ProgressBar;
import android.widget.ScrollView;
import android.widget.Space;
import android.widget.TextView;
import android.widget.Toast;

import com.batu.tvkumanda.core.CertUtil;
import com.batu.tvkumanda.core.TvPairing;
import com.batu.tvkumanda.core.TvRemote;

import java.io.File;
import java.security.KeyStore;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Map;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;
import java.util.concurrent.RejectedExecutionException;

public class MainActivity extends Activity {
    // Renkler
    static final int BG = 0xFF0E1014;
    static final int SURFACE = 0xFF181B22;
    static final int SURFACE2 = 0xFF232733;
    static final int PRESSED = 0xFF323848;
    static final int ACCENT = 0xFF3D7BFF;
    static final int RED = 0xFFE5484D;
    static final int GREEN = 0xFF3DD68C;
    static final int TEXT = 0xFFECEEF2;
    static final int MUTED = 0xFF8B93A1;

    private static final int SCREEN_NONE = 0, SCREEN_FIND = 1, SCREEN_PAIR = 2, SCREEN_REMOTE = 3, SCREEN_BUSY = 4;
    private static final int TAB_REMOTE = 0, TAB_CHANNELS = 1, TAB_APPS = 2;

    /** Bağlantı ve eşleştirme bu sırayla, tek iş parçacığında yürür. */
    private final ExecutorService io = Executors.newSingleThreadExecutor();
    /** Tuşlar ayrı kuyrukta gider, bağlantı beklerken takılmasın. */
    private final ExecutorService keys = Executors.newSingleThreadExecutor();
    private final Handler ui = new Handler(Looper.getMainLooper());

    private SharedPreferences prefs;
    private Channels channels;
    private KeyStore keyStore;
    private volatile TvRemote remote;
    private volatile TvPairing pairing;
    private String tvHost;
    private String tvName;
    private int screen = SCREEN_NONE;
    private int tab = TAB_REMOTE;
    private boolean started;
    private int attempt; // eski bağlantı denemelerinin sonuçlarını yok saymak için

    // TV'den gelen durum
    private Boolean tvOn;
    private String currentApp;
    private int volume = -1, volumeMax = 0;
    private boolean muted;
    // Kanal takibi (TV kanal bildirmez; bu uygulamadan basılanlara göre)
    private int channel;
    private boolean watchingChannel;
    private String typed = "";

    private ScrollView root;
    private Discovery discovery;
    private LinearLayout foundList;
    private TextView findStatus;
    private final Set<String> foundHosts = new HashSet<>();
    private TextView pairMessage;

    // Kumanda ekranındaki canlı alanlar
    private View statusDot;
    private TextView statusText, nowIcon, nowTitle, nowCaption, volumeLabel, typedView;
    private View volumeFill;
    private FrameLayout volumeBar;
    private LinearLayout tabContent;
    private final List<TextView> tabButtons = new ArrayList<>();

    private final Runnable commitTyped = new Runnable() {
        @Override public void run() {
            if (typed.isEmpty()) return;
            try {
                setChannel(Integer.parseInt(typed));
            } catch (NumberFormatException ignored) {
            }
            typed = "";
            refreshNowPlaying();
        }
    };

    // ================================================================ yaşam döngüsü

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        getWindow().setStatusBarColor(BG);
        getWindow().setNavigationBarColor(BG);
        prefs = getSharedPreferences("tv", MODE_PRIVATE);
        channels = new Channels(prefs);
        tvHost = prefs.getString("host", null);
        tvName = prefs.getString("name", "TV");
        channel = prefs.getInt("channel", 0);
        tab = prefs.getInt("tab", TAB_REMOTE);
        root = new ScrollView(this);
        root.setBackgroundColor(BG);
        root.setFillViewport(true);
        setContentView(root);
    }

    @Override
    protected void onStart() {
        super.onStart();
        started = true;
        if (screen == SCREEN_PAIR && pairing != null) return; // kod girişi sürüyor
        if (tvHost == null || screen == SCREEN_FIND) showFind();
        else connect();
    }

    @Override
    protected void onStop() {
        super.onStop();
        started = false;
        stopDiscovery();
        attempt++;
        TvRemote r = remote;
        remote = null;
        if (r != null) closeAsync(r);
    }

    @Override
    protected void onDestroy() {
        super.onDestroy();
        closePairing();
        io.shutdownNow();
        keys.shutdown(); // sıradaki kapatma işleri bitsin
    }

    @Override
    @SuppressWarnings("deprecation")
    public void onBackPressed() {
        if (screen == SCREEN_PAIR) {
            closePairing();
            showFind();
        } else {
            super.onBackPressed();
        }
    }

    // ================================================================ bağlantı

    private KeyStore keyStore() throws Exception {
        if (keyStore == null) keyStore = CertUtil.loadOrCreate(new File(getFilesDir(), "kumanda.p12"));
        return keyStore;
    }

    private void selectTv(String host, String name) {
        tvHost = host;
        tvName = name;
        prefs.edit().putString("host", host).putString("name", name).apply();
        stopDiscovery();
        connect();
    }

    private void connect() {
        final String host = tvHost;
        final int my = ++attempt;
        boolean wasRemote = screen == SCREEN_REMOTE;
        if (wasRemote) setStatus(false, "bağlanıyor…");
        else showBusy("“" + tvName + "” TV'sine bağlanılıyor…", false);
        io.execute(() -> {
            try {
                final TvRemote r = TvRemote.connect(host, keyStore(), new RemoteListener(my));
                ui.post(() -> {
                    if (my != attempt || !started) { closeAsync(r); return; }
                    remote = r;
                    if (screen != SCREEN_REMOTE) showRemote();
                    else setStatus(true, null);
                });
            } catch (TvRemote.NeedsPairingException e) {
                startPairing(host, my);
            } catch (final Exception e) {
                ui.post(() -> {
                    if (my != attempt) return;
                    showBusy("TV'ye ulaşılamadı.\n\nTV açık ve telefonla aynı Wi-Fi ağında mı?\n(" + host + ")"
                            + "\n\nAyrıntı: " + describe(e), true);
                });
            }
        });
    }

    /** io iş parçacığında çağrılır. */
    private void startPairing(String host, final int my) {
        try {
            closePairing();
            pairing = TvPairing.start(host, keyStore(), "Telefon kumandası (" + Build.MODEL + ")");
            ui.post(() -> {
                if (my != attempt) { closePairing(); return; }
                showPair();
            });
        } catch (final Exception e) {
            ui.post(() -> {
                if (my != attempt) return;
                showBusy("Eşleştirme başlatılamadı.\n\nAyrıntı: " + describe(e), true);
            });
        }
    }

    private void submitCode(final String code) {
        final TvPairing p = pairing;
        if (p == null) return;
        final int my = attempt;
        pairMessage.setText("Kontrol ediliyor…");
        io.execute(() -> {
            try {
                p.finish(code);
            } catch (final TvPairing.WrongCodeException e) {
                ui.post(() -> { if (pairMessage != null) pairMessage.setText(e.getMessage()); });
                return;
            } catch (final Exception e) {
                closePairing();
                ui.post(() -> showBusy("Eşleştirme başarısız oldu.\n\nAyrıntı: " + describe(e), true));
                return;
            }
            closePairing();
            ui.post(() -> { if (my == attempt) connect(); });
        });
    }

    private void closePairing() {
        final TvPairing p = pairing;
        pairing = null;
        if (p != null) background(p::close); // ağ işi ana iş parçacığında yapılmaz
    }

    private void closeAsync(final TvRemote r) {
        background(r::close);
    }

    private void background(Runnable r) {
        try {
            keys.execute(r);
        } catch (RejectedExecutionException e) {
            new Thread(r).start(); // uygulama kapanırken
        }
    }

    private class RemoteListener implements TvRemote.Listener {
        private final int my;

        RemoteListener(int my) { this.my = my; }

        @Override public void onPower(final boolean on) {
            ui.post(() -> {
                if (my != attempt) return;
                tvOn = on;
                setStatus(true, null);
            });
        }

        @Override public void onVolume(final int level, final int max, final boolean m) {
            ui.post(() -> {
                if (my != attempt) return;
                volume = level;
                volumeMax = max;
                muted = m;
                refreshVolume();
            });
        }

        @Override public void onApp(final String pkg) {
            ui.post(() -> {
                if (my != attempt) return;
                currentApp = pkg;
                if (Apps.isLiveTv(pkg)) watchingChannel = channel > 0;
                else watchingChannel = false;
                refreshNowPlaying();
            });
        }

        @Override public void onDisconnected(Exception e) {
            ui.post(() -> {
                if (my != attempt || !started) return;
                remote = null;
                setStatus(false, "bağlantı koptu, yeniden deneniyor…");
                ui.postDelayed(() -> { if (my == attempt && started) connect(); }, 2000);
            });
        }
    }

    private void sendKey(final int code) {
        final TvRemote r = remote;
        if (r == null) {
            Toast.makeText(this, "TV'ye bağlı değil", Toast.LENGTH_SHORT).show();
            return;
        }
        background(() -> {
            try { r.sendKey(code); } catch (Exception ignored) { /* kopma: listener halleder */ }
        });
    }

    private void launch(final String app) {
        final TvRemote r = remote;
        if (r == null) {
            Toast.makeText(this, "TV'ye bağlı değil", Toast.LENGTH_SHORT).show();
            return;
        }
        background(() -> {
            try { r.launchApp(app); } catch (Exception ignored) {}
        });
    }

    // ================================================================ kanal takibi

    private void setChannel(int n) {
        if (n <= 0) return;
        channel = n;
        watchingChannel = true;
        prefs.edit().putInt("channel", n).apply();
    }

    private void pressDigit(int d) {
        sendKey(TvRemote.digitKey(d));
        if (typed.length() >= 4) typed = "";
        typed += d;
        ui.removeCallbacks(commitTyped);
        ui.postDelayed(commitTyped, 1800);
        refreshNowPlaying();
    }

    private void channelStep(int delta) {
        sendKey(delta > 0 ? TvRemote.KEY_CH_UP : TvRemote.KEY_CH_DOWN);
        if (channel > 0) setChannel(Math.max(1, channel + delta));
        watchingChannel = channel > 0;
        refreshNowPlaying();
    }

    /** Listeden kanal seç: gerekirse önce Canlı TV'ye geç, sonra numarayı tuşla. */
    private void tuneTo(final int number) {
        final TvRemote r = remote;
        if (r == null) {
            Toast.makeText(this, "TV'ye bağlı değil", Toast.LENGTH_SHORT).show();
            return;
        }
        final boolean switchToTv = currentApp != null && !Apps.isLiveTv(currentApp);
        final String digits = String.valueOf(number);
        background(() -> {
            try {
                if (switchToTv) {
                    r.sendKey(TvRemote.KEY_TV);
                    Thread.sleep(1800);
                }
                for (int i = 0; i < digits.length(); i++) {
                    r.sendKey(TvRemote.digitKey(digits.charAt(i) - '0'));
                    Thread.sleep(180);
                }
            } catch (Exception ignored) {}
        });
        setChannel(number);
        typed = "";
        refreshNowPlaying();
        Toast.makeText(this, channels.label(number) + " açılıyor", Toast.LENGTH_SHORT).show();
    }

    // ================================================================ ekranlar: bul / bağlan / eşleştir

    private LinearLayout page() {
        root.removeAllViews();
        statusDot = null;
        statusText = nowIcon = nowTitle = nowCaption = volumeLabel = typedView = pairMessage = null;
        volumeFill = null;
        volumeBar = null;
        tabContent = null;
        tabButtons.clear();
        LinearLayout l = new LinearLayout(this);
        l.setOrientation(LinearLayout.VERTICAL);
        l.setPadding(dp(16), dp(18), dp(16), dp(24));
        root.addView(l, new ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        return l;
    }

    private void showFind() {
        screen = SCREEN_FIND;
        attempt++;
        LinearLayout l = page();
        l.addView(text("TV'ni seç", 26, TEXT, true));
        findStatus = text("Ağda Android TV aranıyor…", 15, MUTED, false);
        findStatus.setPadding(0, dp(6), 0, dp(14));
        l.addView(findStatus);
        l.addView(new ProgressBar(this), new LinearLayout.LayoutParams(dp(32), dp(32)));
        foundList = new LinearLayout(this);
        foundList.setOrientation(LinearLayout.VERTICAL);
        l.addView(foundList);
        foundHosts.clear();

        TextView manual = text("TV listede yoksa IP adresini yaz:", 15, MUTED, false);
        manual.setPadding(0, dp(28), 0, dp(8));
        l.addView(manual);
        final EditText ip = input("192.168.1.190", InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        if (tvHost != null) ip.setText(tvHost);
        l.addView(ip, wide(56));
        l.addView(pill("Bağlan", ACCENT, 17, v -> {
            String h = ip.getText().toString().trim();
            if (h.isEmpty()) return;
            hideKeyboard(ip);
            selectTv(h, "TV");
        }), wide(56));

        stopDiscovery();
        discovery = new Discovery(this, new Discovery.Callback() {
            @Override public void onFound(final String name, final String host) {
                if (screen != SCREEN_FIND || !foundHosts.add(host)) return;
                findStatus.setText("Bulunan TV'ler (dokunarak seç):");
                LinearLayout card = new LinearLayout(MainActivity.this);
                card.setGravity(Gravity.CENTER_VERTICAL);
                card.setPadding(dp(16), 0, dp(16), 0);
                card.setBackground(pressable(SURFACE2, dp(16)));
                card.setClickable(true);
                TextView icon = text("📺", 26, TEXT, false);
                card.addView(icon);
                LinearLayout t = new LinearLayout(MainActivity.this);
                t.setOrientation(LinearLayout.VERTICAL);
                t.setPadding(dp(14), 0, 0, 0);
                t.addView(text(name, 17, TEXT, true));
                t.addView(text(host, 13, MUTED, false));
                card.addView(t);
                card.setOnClickListener(v -> selectTv(host, name));
                foundList.addView(card, wide(72));
            }

            @Override public void onError(String message) {
                if (screen == SCREEN_FIND) findStatus.setText(message + "\nIP adresiyle bağlanmayı deneyin.");
            }
        });
        discovery.start();
        ui.postDelayed(() -> {
            if (screen == SCREEN_FIND && foundHosts.isEmpty())
                findStatus.setText("Henüz TV bulunamadı. TV açık mı, telefon aynı Wi-Fi'de mi?\nAramaya devam ediliyor…");
        }, 10000);
    }

    private void stopDiscovery() {
        if (discovery != null) {
            discovery.stop();
            discovery = null;
        }
    }

    private void showBusy(String message, boolean failed) {
        screen = SCREEN_BUSY;
        LinearLayout l = page();
        l.setGravity(Gravity.CENTER_HORIZONTAL);
        l.setPadding(dp(24), dp(80), dp(24), dp(24));
        l.addView(text("📺", 48, TEXT, false));
        TextView name = text(tvName, 22, TEXT, true);
        name.setPadding(0, dp(8), 0, 0);
        l.addView(name);
        if (!failed) {
            LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(dp(40), dp(40));
            p.topMargin = dp(28);
            l.addView(new ProgressBar(this), p);
        }
        TextView t = text(message, 16, MUTED, false);
        t.setGravity(Gravity.CENTER);
        t.setPadding(0, dp(24), 0, dp(24));
        l.addView(t);
        if (failed) l.addView(pill("Tekrar dene", ACCENT, 17, v -> connect()), wide(56));
        l.addView(pill("Başka TV seç", SURFACE2, 16, v -> {
            closePairing();
            showFind();
        }), wide(52));
    }

    private void showPair() {
        screen = SCREEN_PAIR;
        LinearLayout l = page();
        l.addView(text("Eşleştirme", 26, TEXT, true));
        TextView info = text("“" + tvName + "” ekranında 6 karakterli bir kod çıktı.\nO kodu buraya yazın:", 16, MUTED, false);
        info.setPadding(0, dp(8), 0, dp(16));
        l.addView(info);
        final EditText code = input("", InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS
                | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS | InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD);
        code.setFilters(new InputFilter[] {new InputFilter.LengthFilter(6), new InputFilter.AllCaps()});
        code.setTextSize(34);
        code.setGravity(Gravity.CENTER);
        code.setLetterSpacing(0.3f);
        l.addView(code, wide(80));
        l.addView(pill("Eşleştir", ACCENT, 18, v -> {
            hideKeyboard(code);
            submitCode(code.getText().toString());
        }), wide(58));
        pairMessage = text("", 15, 0xFFEE8888, false);
        pairMessage.setGravity(Gravity.CENTER);
        pairMessage.setPadding(0, dp(12), 0, dp(12));
        l.addView(pairMessage);
        l.addView(pill("Vazgeç", SURFACE2, 16, v -> {
            closePairing();
            showFind();
        }), wide(50));
        code.requestFocus();
        code.postDelayed(() -> {
            InputMethodManager imm = (InputMethodManager) getSystemService(Context.INPUT_METHOD_SERVICE);
            if (imm != null) imm.showSoftInput(code, InputMethodManager.SHOW_IMPLICIT);
        }, 200);
    }

    // ================================================================ kumanda ekranı

    private void showRemote() {
        screen = SCREEN_REMOTE;
        LinearLayout l = page();

        // Başlık: durum noktası + TV adı + TV değiştir
        LinearLayout head = new LinearLayout(this);
        head.setGravity(Gravity.CENTER_VERTICAL);
        statusDot = new View(this);
        head.addView(statusDot, new LinearLayout.LayoutParams(dp(10), dp(10)));
        LinearLayout titles = new LinearLayout(this);
        titles.setOrientation(LinearLayout.VERTICAL);
        titles.setPadding(dp(10), 0, 0, 0);
        titles.addView(text(tvName, 19, TEXT, true));
        statusText = text("", 13, MUTED, false);
        titles.addView(statusText);
        head.addView(titles, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        head.addView(pill("TV değiştir", SURFACE2, 13, v -> {
            attempt++;
            TvRemote r = remote;
            remote = null;
            if (r != null) closeAsync(r);
            showFind();
        }), new LinearLayout.LayoutParams(dp(104), dp(40)));
        l.addView(head);
        l.addView(gap(14));

        // "Şu an" kartı
        LinearLayout now = new LinearLayout(this);
        now.setOrientation(LinearLayout.VERTICAL);
        now.setBackground(rounded(SURFACE, dp(20)));
        now.setPadding(dp(18), dp(16), dp(18), dp(16));
        LinearLayout nowRow = new LinearLayout(this);
        nowRow.setGravity(Gravity.CENTER_VERTICAL);
        nowIcon = text("📺", 30, TEXT, false);
        nowIcon.setGravity(Gravity.CENTER);
        nowIcon.setBackground(rounded(SURFACE2, dp(14)));
        nowRow.addView(nowIcon, new LinearLayout.LayoutParams(dp(54), dp(54)));
        LinearLayout nowTexts = new LinearLayout(this);
        nowTexts.setOrientation(LinearLayout.VERTICAL);
        nowTexts.setPadding(dp(14), 0, 0, 0);
        nowCaption = text("ŞU AN", 11, MUTED, true);
        nowCaption.setLetterSpacing(0.12f);
        nowTexts.addView(nowCaption);
        nowTitle = text("", 21, TEXT, true);
        nowTexts.addView(nowTitle);
        nowRow.addView(nowTexts, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        now.addView(nowRow);
        // ses çubuğu
        LinearLayout volRow = new LinearLayout(this);
        volRow.setGravity(Gravity.CENTER_VERTICAL);
        volRow.setPadding(0, dp(14), 0, 0);
        volumeLabel = text("Ses –", 12, MUTED, false);
        volRow.addView(volumeLabel, new LinearLayout.LayoutParams(dp(64), ViewGroup.LayoutParams.WRAP_CONTENT));
        volumeBar = new FrameLayout(this);
        volumeBar.setBackground(rounded(SURFACE2, dp(3)));
        volumeFill = new View(this);
        volumeFill.setBackground(rounded(ACCENT, dp(3)));
        volumeBar.addView(volumeFill, new FrameLayout.LayoutParams(0, ViewGroup.LayoutParams.MATCH_PARENT));
        volRow.addView(volumeBar, new LinearLayout.LayoutParams(0, dp(6), 1f));
        now.addView(volRow);
        l.addView(now);
        l.addView(gap(14));

        // Sekmeler
        LinearLayout tabs = new LinearLayout(this);
        tabs.setBackground(rounded(SURFACE, dp(14)));
        tabs.setPadding(dp(4), dp(4), dp(4), dp(4));
        String[] names = {"Kumanda", "Kanallar", "Uygulamalar"};
        for (int i = 0; i < names.length; i++) {
            final int idx = i;
            TextView t = text(names[i], 15, TEXT, true);
            t.setGravity(Gravity.CENTER);
            t.setOnClickListener(v -> {
                v.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY);
                selectTab(idx);
            });
            tabs.addView(t, new LinearLayout.LayoutParams(0, dp(42), 1f));
            tabButtons.add(t);
        }
        l.addView(tabs);
        l.addView(gap(16));

        tabContent = new LinearLayout(this);
        tabContent.setOrientation(LinearLayout.VERTICAL);
        l.addView(tabContent);

        setStatus(remote != null, null);
        refreshVolume();
        refreshNowPlaying();
        selectTab(tab);
    }

    private void selectTab(int t) {
        tab = t;
        prefs.edit().putInt("tab", t).apply();
        for (int i = 0; i < tabButtons.size(); i++) {
            TextView b = tabButtons.get(i);
            boolean on = i == t;
            b.setBackground(on ? rounded(SURFACE2, dp(11)) : null);
            b.setTextColor(on ? TEXT : MUTED);
        }
        tabContent.removeAllViews();
        typedView = null;
        if (t == TAB_REMOTE) buildRemoteTab(tabContent);
        else if (t == TAB_CHANNELS) buildChannelsTab(tabContent);
        else buildAppsTab(tabContent);
    }

    private void buildRemoteTab(LinearLayout l) {
        l.addView(row(64,
                tile("⏻", "Güç", RED, v -> sendKey(TvRemote.KEY_POWER)),
                tile("⇄", "Kaynak", SURFACE2, v -> sendKey(TvRemote.KEY_INPUT)),
                tile("⚙", "Ayarlar", SURFACE2, v -> sendKey(TvRemote.KEY_SETTINGS))));
        l.addView(gap(14));

        DPadView pad = new DPadView(this, SURFACE2, PRESSED, ACCENT, TEXT, this::sendKey);
        l.addView(pad, new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        l.addView(gap(14));

        l.addView(row(60,
                tile("↩", "Geri", SURFACE2, v -> sendKey(TvRemote.KEY_BACK)),
                tile("⌂", "Ana ekran", SURFACE2, v -> sendKey(TvRemote.KEY_HOME)),
                tile("☰", "Menü", SURFACE2, v -> sendKey(TvRemote.KEY_MENU))));
        l.addView(gap(10));

        // Ses ve kanal tuşları: gerçek kumanda gibi dikey
        LinearLayout rockers = new LinearLayout(this);
        rockers.setGravity(Gravity.CENTER_VERTICAL);
        rockers.addView(rocker("SES", true,
                v -> sendKey(TvRemote.KEY_VOL_UP), v -> sendKey(TvRemote.KEY_VOL_DOWN)), cell(150));
        LinearLayout middle = new LinearLayout(this);
        middle.setOrientation(LinearLayout.VERTICAL);
        LinearLayout.LayoutParams mp = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f);
        mp.setMargins(0, dp(4), 0, dp(4));
        middle.addView(tile("🔇", "Sessiz", SURFACE2, v -> sendKey(TvRemote.KEY_MUTE)), mp);
        middle.addView(tile("⏯", "Oynat", SURFACE2, v -> sendKey(TvRemote.KEY_PLAY_PAUSE)), mp);
        rockers.addView(middle, cell(150));
        rockers.addView(rocker("KANAL", false, v -> channelStep(1), v -> channelStep(-1)), cell(150));
        l.addView(rockers);
        l.addView(gap(8));

        l.addView(row(52,
                tile("⏪", null, SURFACE2, v -> sendKey(TvRemote.KEY_REWIND)),
                tile("ⓘ", null, SURFACE2, v -> sendKey(TvRemote.KEY_INFO)),
                tile("⏩", null, SURFACE2, v -> sendKey(TvRemote.KEY_FORWARD))));
    }

    private void buildChannelsTab(LinearLayout l) {
        typedView = text("", 15, MUTED, false);
        typedView.setGravity(Gravity.CENTER);
        typedView.setPadding(0, 0, 0, dp(8));
        l.addView(typedView);
        refreshTyped();

        int[][] pad = {{1, 2, 3}, {4, 5, 6}, {7, 8, 9}};
        for (int[] r : pad) {
            View[] cells = new View[3];
            for (int i = 0; i < 3; i++) {
                final int d = r[i];
                cells[i] = digit(d);
            }
            l.addView(row(62, cells));
        }
        l.addView(row(62,
                tile("☷", "Rehber", SURFACE2, v -> sendKey(TvRemote.KEY_GUIDE)),
                digit(0),
                tile("OK", null, ACCENT, v -> sendKey(TvRemote.KEY_OK))));
        l.addView(row(54,
                tile("▼", "Kanal −", SURFACE2, v -> channelStep(-1)),
                tile("📡", "Canlı TV", SURFACE2, v -> sendKey(TvRemote.KEY_TV)),
                tile("▲", "Kanal +", SURFACE2, v -> channelStep(1))));
        l.addView(gap(18));

        LinearLayout head = new LinearLayout(this);
        head.setGravity(Gravity.CENTER_VERTICAL);
        head.addView(text("Kanal listem", 18, TEXT, true), new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        head.addView(pill("✎ Düzenle", SURFACE2, 13, v -> editChannels()), new LinearLayout.LayoutParams(dp(104), dp(38)));
        l.addView(head);
        TextView note = text(channels.isExample()
                ? "Bu örnek bir liste. TV'nizdeki sıraya göre düzenleyin."
                : "Dokununca TV o kanala geçer.", 13, MUTED, false);
        note.setPadding(0, dp(4), 0, dp(8));
        l.addView(note);

        if (channels.all().isEmpty()) {
            TextView empty = text("Liste boş. “Düzenle” ile kanal ekleyin.", 14, MUTED, false);
            empty.setPadding(0, dp(8), 0, 0);
            l.addView(empty);
        }
        for (Map.Entry<Integer, String> e : channels.all().entrySet()) {
            final int n = e.getKey();
            LinearLayout item = new LinearLayout(this);
            item.setGravity(Gravity.CENTER_VERTICAL);
            item.setPadding(dp(12), 0, dp(16), 0);
            item.setBackground(pressable(SURFACE, dp(14)));
            item.setClickable(true);
            TextView num = text(String.valueOf(n), 15, TEXT, true);
            num.setGravity(Gravity.CENTER);
            num.setBackground(rounded(n == channel && watchingChannel ? ACCENT : SURFACE2, dp(10)));
            item.addView(num, new LinearLayout.LayoutParams(dp(42), dp(36)));
            TextView nm = text(e.getValue(), 16, TEXT, false);
            nm.setPadding(dp(14), 0, 0, 0);
            item.addView(nm, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
            item.addView(text("›", 22, MUTED, false));
            item.setOnClickListener(v -> {
                v.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY);
                tuneTo(n);
                selectTab(TAB_CHANNELS); // seçili kanalı vurgula
            });
            LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(54));
            p.setMargins(0, dp(3), 0, dp(3));
            l.addView(item, p);
        }
    }

    private void buildAppsTab(LinearLayout l) {
        l.addView(pill("📱  Telefon ekranını TV'ye yansıt", ACCENT, 16, v -> openMirroring()), wide(58));
        l.addView(gap(10));
        List<View> cells = new ArrayList<>();
        for (final Apps.App a : Apps.SHORTCUTS) {
            cells.add(appTile(a.icon, a.name, a.color, v -> launch(a.launch)));
        }
        cells.add(appTile("📡", "Canlı TV", SURFACE2, v -> sendKey(TvRemote.KEY_TV)));
        cells.add(appTile("⌂", "Ana ekran", SURFACE2, v -> sendKey(TvRemote.KEY_HOME)));
        for (int i = 0; i < cells.size(); i += 2) {
            View b = i + 1 < cells.size() ? cells.get(i + 1) : null;
            l.addView(row(92, cells.get(i), b));
        }
        TextView note = text("Kısayol çalışmazsa uygulama TV'de kurulu olmayabilir.", 13, MUTED, false);
        note.setPadding(dp(4), dp(10), 0, 0);
        l.addView(note);
    }

    private void editChannels() {
        final EditText e = new EditText(this);
        e.setText(channels.asText());
        e.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_MULTI_LINE | InputType.TYPE_TEXT_FLAG_CAP_WORDS);
        e.setMinLines(8);
        e.setGravity(Gravity.TOP | Gravity.START);
        e.setTextColor(TEXT);
        e.setTextSize(16);
        e.setPadding(dp(20), dp(12), dp(20), dp(12));
        new AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                .setTitle("Kanal listesi")
                .setMessage("Her satıra bir kanal: önce numara, sonra ad.\nÖrnek:  2 ATV")
                .setView(e)
                .setPositiveButton("Kaydet", (d, w) -> {
                    int n = channels.save(e.getText().toString());
                    Toast.makeText(this, n + " kanal kaydedildi", Toast.LENGTH_SHORT).show();
                    refreshNowPlaying();
                    if (screen == SCREEN_REMOTE) selectTab(TAB_CHANNELS);
                })
                .setNegativeButton("Vazgeç", null)
                .show();
    }

    // ================================================================ canlı alanları güncelle

    private void setStatus(boolean connected, String override) {
        if (statusText == null) return;
        String s = override != null ? override
                : connected ? (Boolean.FALSE.equals(tvOn) ? "bağlı · ekran kapalı" : "bağlı") : "bağlantı yok";
        statusText.setText(s);
        GradientDrawable dot = new GradientDrawable();
        dot.setShape(GradientDrawable.OVAL);
        dot.setColor(override != null ? 0xFFF5A524 : connected ? GREEN : RED);
        statusDot.setBackground(dot);
    }

    private void refreshVolume() {
        if (volumeLabel == null) return;
        if (volume < 0) {
            volumeLabel.setText("Ses –");
            return;
        }
        volumeLabel.setText(muted ? "Sessiz" : "Ses " + volume);
        final float frac = muted || volumeMax <= 0 ? 0f : Math.min(1f, volume / (float) volumeMax);
        volumeBar.post(() -> {
            if (volumeFill == null) return;
            ViewGroup.LayoutParams p = volumeFill.getLayoutParams();
            p.width = Math.round(volumeBar.getWidth() * frac);
            volumeFill.setLayoutParams(p);
        });
    }

    private void refreshNowPlaying() {
        refreshTyped();
        if (nowTitle == null) return;
        String icon, title, caption;
        if (!typed.isEmpty()) {
            int n = Integer.parseInt(typed);
            icon = "📡";
            title = channels.name(n) != null ? n + " · " + channels.name(n) : typed + " …";
            caption = "KANAL DEĞİŞİYOR";
        } else if (watchingChannel && channel > 0) {
            icon = "📡";
            title = channels.label(channel);
            caption = "CANLI TV · AÇIK";
        } else if (currentApp != null) {
            String[] d = Apps.describe(currentApp);
            icon = d[0];
            title = d[1];
            caption = Apps.isLiveTv(currentApp) ? "CANLI TV" : "ŞU AN AÇIK";
        } else {
            icon = "📺";
            title = Boolean.FALSE.equals(tvOn) ? "Ekran kapalı" : "TV";
            caption = "ŞU AN";
        }
        nowIcon.setText(icon);
        nowTitle.setText(title);
        nowCaption.setText(caption);
    }

    private void refreshTyped() {
        if (typedView == null) return;
        if (!typed.isEmpty()) {
            int n = Integer.parseInt(typed);
            String nm = channels.name(n);
            typedView.setText("Tuşlanan: " + typed + (nm != null ? "  →  " + nm : ""));
            typedView.setTextColor(TEXT);
        } else if (watchingChannel && channel > 0) {
            typedView.setText("Açık kanal: " + channels.label(channel));
            typedView.setTextColor(MUTED);
        } else {
            typedView.setText("Numarayı tuşlayın ya da listeden seçin");
            typedView.setTextColor(MUTED);
        }
    }

    // ================================================================ ekran yansıtma

    private static final String SMART_VIEW = "com.samsung.android.smartmirroring";
    private static final String GOOGLE_HOME = "com.google.android.apps.chromecast.app";

    /** Telefonun kendi yayın özelliklerinden birini açar. TV'de Chromecast yerleşik olduğu için hepsi çalışır. */
    private void openMirroring() {
        final List<String> labels = new ArrayList<>();
        final List<Intent> intents = new ArrayList<>();
        Intent smartView = getPackageManager().getLaunchIntentForPackage(SMART_VIEW);
        if (smartView != null) {
            labels.add("Samsung Smart View");
            intents.add(smartView);
        }
        labels.add("Android yayın menüsü");
        intents.add(new Intent(Settings.ACTION_CAST_SETTINGS));
        Intent home = getPackageManager().getLaunchIntentForPackage(GOOGLE_HOME);
        if (home != null) {
            labels.add("Google Home  (TV'ye dokun → \"Ekranımı yayınla\")");
            intents.add(home);
        } else {
            labels.add("Google Home'u yükle (en güvenilir yol)");
            intents.add(new Intent(Intent.ACTION_VIEW, Uri.parse("market://details?id=" + GOOGLE_HOME)));
        }
        new AlertDialog.Builder(this, android.R.style.Theme_DeviceDefault_Dialog_Alert)
                .setTitle("Ekranı yansıt: “" + tvName + "” seçin")
                .setItems(labels.toArray(new String[0]), (d, which) -> openOrExplain(intents.get(which)))
                .setNegativeButton("Vazgeç", null)
                .show();
    }

    private void openOrExplain(Intent intent) {
        try {
            intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK);
            startActivity(intent);
        } catch (ActivityNotFoundException e) {
            if (intent.getData() != null && "market".equals(intent.getData().getScheme())) {
                openOrExplain(new Intent(Intent.ACTION_VIEW,
                        Uri.parse("https://play.google.com/store/apps/details?id=" + GOOGLE_HOME)));
            } else {
                Toast.makeText(this, "Bu telefonda açılamadı. Google Home'u deneyin.", Toast.LENGTH_LONG).show();
            }
        }
    }

    private static String describe(Throwable e) {
        Throwable root = e;
        while (root.getCause() != null && root.getCause() != root) root = root.getCause();
        String m = root.getMessage();
        return root.getClass().getSimpleName() + (m == null ? "" : ": " + m);
    }

    // ================================================================ görünüm yardımcıları

    /** Simge + küçük etiketli kare tuş. */
    private View tile(String icon, String label, int color, final View.OnClickListener click) {
        LinearLayout t = new LinearLayout(this);
        t.setOrientation(LinearLayout.VERTICAL);
        t.setGravity(Gravity.CENTER);
        t.setBackground(pressable(color, dp(16)));
        t.setClickable(true);
        TextView i = text(icon, label == null ? 22 : 20, TEXT, label == null);
        i.setGravity(Gravity.CENTER);
        t.addView(i);
        if (label != null) {
            TextView lb = text(label, 11, color == SURFACE2 ? MUTED : TEXT, false);
            lb.setGravity(Gravity.CENTER);
            t.addView(lb);
        }
        t.setContentDescription(label != null ? label : icon);
        t.setOnClickListener(v -> {
            v.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY);
            click.onClick(v);
        });
        return t;
    }

    private View digit(final int d) {
        TextView t = text(String.valueOf(d), 26, TEXT, true);
        t.setGravity(Gravity.CENTER);
        t.setBackground(pressable(SURFACE2, dp(16)));
        t.setClickable(true);
        t.setOnClickListener(v -> {
            v.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY);
            pressDigit(d);
        });
        return t;
    }

    private View appTile(String icon, String name, int color, final View.OnClickListener click) {
        LinearLayout t = new LinearLayout(this);
        t.setOrientation(LinearLayout.VERTICAL);
        t.setGravity(Gravity.CENTER_VERTICAL);
        t.setPadding(dp(16), 0, dp(12), 0);
        t.setBackground(pressable(color, dp(18)));
        t.setClickable(true);
        t.addView(text(icon, 24, TEXT, true));
        TextView n = text(name, 15, TEXT, true);
        n.setPadding(0, dp(4), 0, 0);
        t.addView(n);
        t.setOnClickListener(v -> {
            v.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY);
            click.onClick(v);
        });
        return t;
    }

    /** Dikey +/− tuşu. repeat: basılı tutunca tekrar etsin mi (ses). */
    private View rocker(String label, boolean repeat, View.OnClickListener up, View.OnClickListener down) {
        LinearLayout r = new LinearLayout(this);
        r.setOrientation(LinearLayout.VERTICAL);
        r.setBackground(rounded(SURFACE2, dp(40)));
        r.addView(rockerHalf("+", repeat, up, true), new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        TextView lb = text(label, 10, MUTED, true);
        lb.setGravity(Gravity.CENTER);
        lb.setLetterSpacing(0.15f);
        r.addView(lb);
        r.addView(rockerHalf("−", repeat, down, false), new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f));
        return r;
    }

    private View rockerHalf(String sign, boolean repeat, final View.OnClickListener action, boolean top) {
        final TextView t = text(sign, 28, TEXT, true);
        t.setGravity(Gravity.CENTER);
        float rr = dp(40);
        float[] radii = top ? new float[] {rr, rr, rr, rr, 0, 0, 0, 0} : new float[] {0, 0, 0, 0, rr, rr, rr, rr};
        GradientDrawable pressedBg = new GradientDrawable();
        pressedBg.setColor(PRESSED);
        pressedBg.setCornerRadii(radii);
        StateListDrawable bg = new StateListDrawable();
        bg.addState(new int[] {android.R.attr.state_pressed}, pressedBg);
        t.setBackground(bg);
        t.setClickable(true);
        if (!repeat) {
            t.setOnClickListener(v -> {
                v.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY);
                action.onClick(v);
            });
            return t;
        }
        final Runnable again = new Runnable() {
            @Override public void run() {
                action.onClick(t);
                t.postDelayed(this, 140);
            }
        };
        t.setOnTouchListener((v, e) -> {
            switch (e.getActionMasked()) {
                case MotionEvent.ACTION_DOWN:
                    v.setPressed(true);
                    v.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY);
                    action.onClick(v);
                    v.postDelayed(again, 430);
                    return true;
                case MotionEvent.ACTION_UP:
                    v.performClick();
                    v.setPressed(false);
                    v.removeCallbacks(again);
                    return true;
                case MotionEvent.ACTION_CANCEL:
                    v.setPressed(false);
                    v.removeCallbacks(again);
                    return true;
                default:
                    return true;
            }
        });
        return t;
    }

    private LinearLayout.LayoutParams cell(int heightDp) {
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(0, dp(heightDp), 1f);
        p.setMargins(dp(5), dp(4), dp(5), dp(4));
        return p;
    }

    private LinearLayout row(int heightDp, View... cells) {
        LinearLayout r = new LinearLayout(this);
        r.setOrientation(LinearLayout.HORIZONTAL);
        for (View c : cells) {
            LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(0, dp(heightDp), 1f);
            p.setMargins(dp(5), dp(5), dp(5), dp(5));
            r.addView(c == null ? new Space(this) : c, p);
        }
        return r;
    }

    /** Hap şeklinde metin düğmesi. */
    private TextView pill(String label, int color, float size, final View.OnClickListener click) {
        TextView b = text(label, size, TEXT, true);
        b.setGravity(Gravity.CENTER);
        b.setBackground(pressable(color, dp(14)));
        b.setClickable(true);
        b.setOnClickListener(v -> {
            v.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY);
            click.onClick(v);
        });
        return b;
    }

    private StateListDrawable pressable(int color, int radius) {
        StateListDrawable bg = new StateListDrawable();
        bg.addState(new int[] {android.R.attr.state_pressed}, rounded(color == SURFACE2 || color == SURFACE ? PRESSED : lighten(color), radius));
        bg.addState(new int[] {}, rounded(color, radius));
        return bg;
    }

    private static GradientDrawable rounded(int color, int radius) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(color);
        d.setCornerRadius(radius);
        return d;
    }

    private static int lighten(int c) {
        return Color.rgb(Math.min(255, Color.red(c) + 30), Math.min(255, Color.green(c) + 30), Math.min(255, Color.blue(c) + 30));
    }

    private TextView text(String s, float size, int color, boolean bold) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextSize(size);
        t.setTextColor(color);
        if (bold) t.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        return t;
    }

    private EditText input(String hint, int type) {
        EditText e = new EditText(this);
        e.setHint(hint);
        e.setInputType(type);
        e.setSingleLine(true);
        e.setTextColor(TEXT);
        e.setHintTextColor(0xFF5A6270);
        e.setTextSize(20);
        e.setPadding(dp(14), 0, dp(14), 0);
        GradientDrawable d = new GradientDrawable();
        d.setColor(SURFACE);
        d.setStroke(dp(1), SURFACE2);
        d.setCornerRadius(dp(14));
        e.setBackground(d);
        return e;
    }

    private LinearLayout.LayoutParams wide(int heightDp) {
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(heightDp));
        p.setMargins(0, dp(5), 0, dp(5));
        return p;
    }

    private View gap(int heightDp) {
        View v = new View(this);
        v.setLayoutParams(new LinearLayout.LayoutParams(1, dp(heightDp)));
        return v;
    }

    private void hideKeyboard(View v) {
        InputMethodManager imm = (InputMethodManager) getSystemService(Context.INPUT_METHOD_SERVICE);
        if (imm != null) imm.hideSoftInputFromWindow(v.getWindowToken(), 0);
    }

    private int dp(int v) {
        return Math.round(v * getResources().getDisplayMetrics().density);
    }
}
