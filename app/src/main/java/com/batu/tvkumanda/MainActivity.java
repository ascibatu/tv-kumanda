package com.batu.tvkumanda;

import android.app.Activity;
import android.content.Context;
import android.content.SharedPreferences;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.StateListDrawable;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.InputFilter;
import android.text.InputType;
import android.view.Gravity;
import android.view.HapticFeedbackConstants;
import android.view.MotionEvent;
import android.view.View;
import android.view.ViewGroup;
import android.view.inputmethod.InputMethodManager;
import android.widget.Button;
import android.widget.EditText;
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
import java.util.HashSet;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public class MainActivity extends Activity {
    private static final int BG = 0xFF111111;
    private static final int BTN = 0xFF262626;
    private static final int BTN_PRESSED = 0xFF3A3A3A;
    private static final int RED = 0xFF7A1F1F;
    private static final int BLUE = 0xFF2D4F7A;
    private static final int MUTED_TEXT = 0xFF9A9A9A;

    private static final int SCREEN_NONE = 0, SCREEN_FIND = 1, SCREEN_PAIR = 2, SCREEN_REMOTE = 3, SCREEN_BUSY = 4;

    /** Bağlantı ve eşleştirme bu sırayla, tek iş parçacığında yürür. */
    private final ExecutorService io = Executors.newSingleThreadExecutor();
    /** Tuşlar ayrı kuyrukta gider, bağlantı beklerken takılmasın. */
    private final ExecutorService keys = Executors.newSingleThreadExecutor();
    private final Handler ui = new Handler(Looper.getMainLooper());

    private SharedPreferences prefs;
    private KeyStore keyStore;
    private volatile TvRemote remote;
    private volatile TvPairing pairing;
    private String tvHost;
    private String tvName;
    private int screen = SCREEN_NONE;
    private boolean started;
    private volatile Boolean lastOn; // TV ekranı açık mı (TV bildirdikçe güncellenir)
    private int attempt; // eski bağlantı denemelerinin sonuçlarını yok saymak için

    private ScrollView root;
    private Discovery discovery;
    private LinearLayout foundList;
    private TextView findStatus;
    private final Set<String> foundHosts = new HashSet<>();
    private TextView remoteStatus;
    private TextView volumeText;
    private TextView pairMessage;

    // ---------------------------------------------------------------- yaşam döngüsü

    @Override
    protected void onCreate(Bundle state) {
        super.onCreate(state);
        getWindow().setStatusBarColor(BG);
        getWindow().setNavigationBarColor(BG);
        prefs = getSharedPreferences("tv", MODE_PRIVATE);
        tvHost = prefs.getString("host", null);
        tvName = prefs.getString("name", "TV");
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
        final TvRemote r = remote;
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
    public void onBackPressed() {
        if (screen == SCREEN_PAIR) {
            closePairing();
            showFind();
        } else {
            super.onBackPressed();
        }
    }

    // ---------------------------------------------------------------- bağlantı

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
        showBusy("“" + tvName + "” TV'sine bağlanılıyor…", false);
        io.execute(new Runnable() {
            @Override public void run() {
                try {
                    final TvRemote r = TvRemote.connect(host, keyStore(), new RemoteListener(my));
                    ui.post(new Runnable() {
                        @Override public void run() {
                            if (my != attempt || !started) { closeAsync(r); return; }
                            remote = r;
                            showRemote();
                        }
                    });
                } catch (TvRemote.NeedsPairingException e) {
                    startPairing(host, my);
                } catch (final Exception e) {
                    ui.post(new Runnable() {
                        @Override public void run() {
                            if (my != attempt) return;
                            showBusy("TV'ye ulaşılamadı.\n\nTV açık ve telefonla aynı Wi-Fi ağında mı?\n(" + host + ")", true);
                        }
                    });
                }
            }
        });
    }

    /** io iş parçacığında çağrılır. */
    private void startPairing(String host, final int my) {
        try {
            closePairing();
            pairing = TvPairing.start(host, keyStore(), "Telefon kumandası (" + Build.MODEL + ")");
            ui.post(new Runnable() {
                @Override public void run() {
                    if (my != attempt) { closePairing(); return; }
                    showPair();
                }
            });
        } catch (final Exception e) {
            ui.post(new Runnable() {
                @Override public void run() {
                    if (my != attempt) return;
                    showBusy("Eşleştirme başlatılamadı.\n\n" + e.getMessage(), true);
                }
            });
        }
    }

    private void submitCode(final String code) {
        final TvPairing p = pairing;
        if (p == null) return;
        final int my = attempt;
        pairMessage.setText("Kontrol ediliyor…");
        io.execute(new Runnable() {
            @Override public void run() {
                try {
                    p.finish(code);
                } catch (final TvPairing.WrongCodeException e) {
                    ui.post(new Runnable() {
                        @Override public void run() { if (pairMessage != null) pairMessage.setText(e.getMessage()); }
                    });
                    return;
                } catch (final Exception e) {
                    closePairing();
                    ui.post(new Runnable() {
                        @Override public void run() {
                            showBusy("Eşleştirme başarısız oldu.\n\n" + e.getMessage(), true);
                        }
                    });
                    return;
                }
                closePairing();
                ui.post(new Runnable() {
                    @Override public void run() {
                        if (my == attempt) connect();
                    }
                });
            }
        });
    }

    private void closePairing() {
        final TvPairing p = pairing;
        pairing = null;
        if (p != null) background(new Runnable() {
            @Override public void run() { p.close(); } // ağ işi ana iş parçacığında yapılmaz
        });
    }

    private void background(Runnable r) {
        try {
            keys.execute(r);
        } catch (java.util.concurrent.RejectedExecutionException e) {
            new Thread(r).start(); // uygulama kapanırken
        }
    }

    private void closeAsync(final TvRemote r) {
        background(new Runnable() {
            @Override public void run() { r.close(); }
        });
    }

    private class RemoteListener implements TvRemote.Listener {
        private final int my;

        RemoteListener(int my) { this.my = my; }

        @Override public void onPower(final boolean on) {
            lastOn = on;
            ui.post(new Runnable() {
                @Override public void run() {
                    if (my == attempt && remoteStatus != null) remoteStatus.setText(on ? "bağlı" : "bağlı · ekran kapalı");
                }
            });
        }

        @Override public void onVolume(final int level, final int max, final boolean muted) {
            ui.post(new Runnable() {
                @Override public void run() {
                    if (my == attempt && volumeText != null)
                        volumeText.setText(muted ? "Ses: kapalı" : "Ses: " + level + (max > 0 ? " / " + max : ""));
                }
            });
        }

        @Override public void onDisconnected(Exception e) {
            ui.post(new Runnable() {
                @Override public void run() {
                    if (my != attempt || !started) return;
                    remote = null;
                    if (remoteStatus != null) remoteStatus.setText("bağlantı koptu, yeniden deneniyor…");
                    ui.postDelayed(new Runnable() {
                        @Override public void run() {
                            if (my == attempt && started) connect();
                        }
                    }, 2000);
                }
            });
        }
    }

    private void sendKey(final int code) {
        final TvRemote r = remote;
        if (r == null) {
            Toast.makeText(this, "TV'ye bağlı değil", Toast.LENGTH_SHORT).show();
            return;
        }
        keys.execute(new Runnable() {
            @Override public void run() {
                try { r.sendKey(code); } catch (Exception ignored) { /* kopma, listener halleder */ }
            }
        });
    }

    private void launch(final String app) {
        final TvRemote r = remote;
        if (r == null) {
            Toast.makeText(this, "TV'ye bağlı değil", Toast.LENGTH_SHORT).show();
            return;
        }
        keys.execute(new Runnable() {
            @Override public void run() {
                try { r.launchApp(app); } catch (Exception ignored) {}
            }
        });
    }

    // ---------------------------------------------------------------- ekranlar

    private LinearLayout page() {
        root.removeAllViews();
        remoteStatus = null;
        volumeText = null;
        pairMessage = null;
        LinearLayout l = new LinearLayout(this);
        l.setOrientation(LinearLayout.VERTICAL);
        l.setPadding(dp(16), dp(20), dp(16), dp(20));
        root.addView(l, new ViewGroup.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));
        return l;
    }

    private void showFind() {
        screen = SCREEN_FIND;
        attempt++;
        LinearLayout l = page();
        l.addView(text("TV'ni seç", 24, Color.WHITE, true));
        findStatus = text("Ağda Android TV aranıyor…", 15, MUTED_TEXT, false);
        findStatus.setPadding(0, dp(6), 0, dp(12));
        l.addView(findStatus);
        ProgressBar spin = new ProgressBar(this);
        l.addView(spin, new LinearLayout.LayoutParams(dp(36), dp(36)));
        foundList = new LinearLayout(this);
        foundList.setOrientation(LinearLayout.VERTICAL);
        l.addView(foundList);
        foundHosts.clear();

        TextView manual = text("TV listede yoksa IP adresini yaz:", 15, MUTED_TEXT, false);
        manual.setPadding(0, dp(28), 0, dp(8));
        l.addView(manual);
        final EditText ip = input("192.168.1.190", InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        if (tvHost != null) ip.setText(tvHost);
        l.addView(ip, wide(56));
        Button go = button("Bağlan", BLUE, 18);
        go.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                String h = ip.getText().toString().trim();
                if (h.isEmpty()) return;
                hideKeyboard(ip);
                selectTv(h, "TV");
            }
        });
        l.addView(go, wide(56));

        stopDiscovery();
        discovery = new Discovery(this, new Discovery.Callback() {
            @Override public void onFound(final String name, final String host) {
                if (screen != SCREEN_FIND || !foundHosts.add(host)) return;
                findStatus.setText("Bulunan TV'ler (dokunarak seç):");
                Button b = button("📺  " + name + "\n" + host, BTN, 17);
                b.setGravity(Gravity.START | Gravity.CENTER_VERTICAL);
                b.setPadding(dp(18), dp(10), dp(18), dp(10));
                b.setOnClickListener(new View.OnClickListener() {
                    @Override public void onClick(View v) { selectTv(host, name); }
                });
                foundList.addView(b, wide(76));
            }

            @Override public void onError(String message) {
                if (screen == SCREEN_FIND) findStatus.setText(message + "\nIP adresiyle bağlanmayı deneyin.");
            }
        });
        discovery.start();
        ui.postDelayed(new Runnable() {
            @Override public void run() {
                if (screen == SCREEN_FIND && foundHosts.isEmpty())
                    findStatus.setText("Henüz TV bulunamadı. TV açık mı, telefon aynı Wi-Fi'de mi?\nAramaya devam ediliyor…");
            }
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
        l.addView(text(tvName, 22, Color.WHITE, true));
        if (!failed) {
            ProgressBar spin = new ProgressBar(this);
            LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(dp(48), dp(48));
            p.topMargin = dp(32);
            l.addView(spin, p);
        }
        TextView t = text(message, 17, MUTED_TEXT, false);
        t.setGravity(Gravity.CENTER);
        t.setPadding(0, dp(24), 0, dp(24));
        l.addView(t);
        if (failed) {
            Button retry = button("Tekrar dene", BLUE, 18);
            retry.setOnClickListener(new View.OnClickListener() {
                @Override public void onClick(View v) { connect(); }
            });
            l.addView(retry, wide(60));
        }
        Button other = button("Başka TV seç", BTN, 16);
        other.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                closePairing();
                showFind();
            }
        });
        l.addView(other, wide(56));
    }

    private void showPair() {
        screen = SCREEN_PAIR;
        LinearLayout l = page();
        l.addView(text("Eşleştirme", 24, Color.WHITE, true));
        TextView info = text("“" + tvName + "” ekranında 6 karakterli bir kod çıktı.\nO kodu buraya yazın:", 16, MUTED_TEXT, false);
        info.setPadding(0, dp(8), 0, dp(16));
        l.addView(info);
        final EditText code = input("", InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_CAP_CHARACTERS
                | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS | InputType.TYPE_TEXT_VARIATION_VISIBLE_PASSWORD);
        code.setFilters(new InputFilter[] {new InputFilter.LengthFilter(6), new InputFilter.AllCaps()});
        code.setTextSize(34);
        code.setGravity(Gravity.CENTER);
        code.setLetterSpacing(0.3f);
        l.addView(code, wide(80));
        Button ok = button("Eşleştir", BLUE, 18);
        ok.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                hideKeyboard(code);
                submitCode(code.getText().toString());
            }
        });
        l.addView(ok, wide(60));
        pairMessage = text("", 15, 0xFFEE8888, false);
        pairMessage.setGravity(Gravity.CENTER);
        pairMessage.setPadding(0, dp(12), 0, dp(12));
        l.addView(pairMessage);
        Button cancel = button("Vazgeç", BTN, 16);
        cancel.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                closePairing();
                showFind();
            }
        });
        l.addView(cancel, wide(52));
        code.requestFocus();
        code.postDelayed(new Runnable() {
            @Override public void run() {
                InputMethodManager imm = (InputMethodManager) getSystemService(Context.INPUT_METHOD_SERVICE);
                if (imm != null) imm.showSoftInput(code, InputMethodManager.SHOW_IMPLICIT);
            }
        }, 200);
    }

    private void showRemote() {
        screen = SCREEN_REMOTE;
        LinearLayout l = page();

        LinearLayout head = new LinearLayout(this);
        head.setGravity(Gravity.CENTER_VERTICAL);
        LinearLayout titles = new LinearLayout(this);
        titles.setOrientation(LinearLayout.VERTICAL);
        titles.addView(text("📺 " + tvName, 20, Color.WHITE, true));
        remoteStatus = text(Boolean.FALSE.equals(lastOn) ? "bağlı · ekran kapalı" : "bağlı", 13, 0xFF99AA99, false);
        titles.addView(remoteStatus);
        head.addView(titles, new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, 1f));
        Button change = button("Değiştir", BTN, 13);
        change.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                attempt++;
                TvRemote r = remote;
                remote = null;
                if (r != null) closeAsync(r);
                showFind();
            }
        });
        head.addView(change, new LinearLayout.LayoutParams(dp(96), dp(44)));
        l.addView(head);
        l.addView(gap(14));

        l.addView(row(72,
                key("⏻", RED, 26, TvRemote.KEY_POWER),
                key("🏠", BTN, 24, TvRemote.KEY_HOME),
                key("↩", BTN, 26, TvRemote.KEY_BACK)));
        l.addView(gap(10));
        l.addView(row(76, null, key("▲", BTN, 24, TvRemote.KEY_UP), null));
        l.addView(row(76,
                key("◀", BTN, 24, TvRemote.KEY_LEFT),
                key("OK", BLUE, 22, TvRemote.KEY_OK),
                key("▶", BTN, 24, TvRemote.KEY_RIGHT)));
        l.addView(row(76, null, key("▼", BTN, 24, TvRemote.KEY_DOWN), null));
        l.addView(gap(10));
        l.addView(row(72,
                repeatKey("🔉", TvRemote.KEY_VOL_DOWN),
                key("🔇", BTN, 24, TvRemote.KEY_MUTE),
                repeatKey("🔊", TvRemote.KEY_VOL_UP)));
        volumeText = text("", 13, 0xFF888888, false);
        volumeText.setGravity(Gravity.CENTER);
        l.addView(volumeText);
        l.addView(gap(6));
        l.addView(row(64,
                key("Kanal −", BTN, 16, TvRemote.KEY_CH_DOWN),
                key("⏯", BTN, 24, TvRemote.KEY_PLAY_PAUSE),
                key("Kanal +", BTN, 16, TvRemote.KEY_CH_UP)));
        l.addView(gap(14));
        // Uygulamalar: paket adı ya da bağlantı
        l.addView(row(72, app("▶️ YouTube", "https://www.youtube.com"), app("🎬 Netflix", "com.netflix.ninja")));
        l.addView(row(72, app("🎵 YT Music", "com.google.android.youtube.tvmusic"), key("📡 Canlı TV", BTN, 17, TvRemote.KEY_TV)));
        l.addView(row(56, key("⚙ Ayarlar", BTN, 15, TvRemote.KEY_SETTINGS)));
    }

    // ---------------------------------------------------------------- görünüm yardımcıları

    private Button key(String label, int color, float size, final int code) {
        Button b = button(label, color, size);
        b.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                v.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY);
                sendKey(code);
            }
        });
        return b;
    }

    /** Basılı tutulunca tekrar eden tuş (ses). */
    private Button repeatKey(String label, final int code) {
        final Button b = button(label, BTN, 24);
        final Runnable repeat = new Runnable() {
            @Override public void run() {
                sendKey(code);
                b.postDelayed(this, 150);
            }
        };
        b.setOnTouchListener(new View.OnTouchListener() {
            @Override public boolean onTouch(View v, MotionEvent e) {
                switch (e.getActionMasked()) {
                    case MotionEvent.ACTION_DOWN:
                        v.setPressed(true);
                        v.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY);
                        sendKey(code);
                        v.postDelayed(repeat, 450);
                        return true;
                    case MotionEvent.ACTION_UP:
                        v.performClick();
                        // fall through
                    case MotionEvent.ACTION_CANCEL:
                        v.setPressed(false);
                        v.removeCallbacks(repeat);
                        return true;
                    default:
                        return true;
                }
            }
        });
        return b;
    }

    private Button app(String label, final String target) {
        Button b = button(label, BTN, 17);
        b.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                v.performHapticFeedback(HapticFeedbackConstants.VIRTUAL_KEY);
                launch(target);
            }
        });
        return b;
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

    private Button button(String label, int color, float size) {
        Button b = new Button(this);
        b.setText(label);
        b.setAllCaps(false);
        b.setTextColor(Color.WHITE);
        b.setTextSize(size);
        b.setStateListAnimator(null);
        StateListDrawable bg = new StateListDrawable();
        bg.addState(new int[] {android.R.attr.state_pressed}, rounded(color == BTN ? BTN_PRESSED : lighten(color)));
        bg.addState(new int[] {}, rounded(color));
        b.setBackground(bg);
        return b;
    }

    private GradientDrawable rounded(int color) {
        GradientDrawable d = new GradientDrawable();
        d.setColor(color);
        d.setCornerRadius(dp(16));
        return d;
    }

    private static int lighten(int c) {
        int r = Math.min(255, Color.red(c) + 30), g = Math.min(255, Color.green(c) + 30), b = Math.min(255, Color.blue(c) + 30);
        return Color.rgb(r, g, b);
    }

    private TextView text(String s, float size, int color, boolean bold) {
        TextView t = new TextView(this);
        t.setText(s);
        t.setTextSize(size);
        t.setTextColor(color);
        if (bold) t.setTypeface(Typeface.DEFAULT_BOLD);
        return t;
    }

    private EditText input(String hint, int type) {
        EditText e = new EditText(this);
        e.setHint(hint);
        e.setInputType(type);
        e.setSingleLine(true);
        e.setTextColor(Color.WHITE);
        e.setHintTextColor(0xFF666666);
        e.setTextSize(20);
        e.setPadding(dp(14), 0, dp(14), 0);
        GradientDrawable d = new GradientDrawable();
        d.setColor(0xFF1B1B1B);
        d.setStroke(dp(1), 0xFF444444);
        d.setCornerRadius(dp(12));
        e.setBackground(d);
        return e;
    }

    private LinearLayout.LayoutParams wide(int heightDp) {
        LinearLayout.LayoutParams p = new LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, dp(heightDp));
        p.setMargins(0, dp(5), 0, dp(5));
        return p;
    }

    private View gap(int dp) {
        View v = new View(this);
        v.setLayoutParams(new LinearLayout.LayoutParams(1, dp(dp)));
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
