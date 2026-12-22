package com.consultingjoe.nfcinitializer;

import android.app.Activity;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.res.ColorStateList;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.nfc.NdefMessage;
import android.nfc.NdefRecord;
import android.nfc.NfcAdapter;
import android.nfc.Tag;
import android.nfc.TagLostException;
import android.nfc.tech.NfcA;
import android.os.Build;
import android.os.Bundle;
import android.provider.Settings;
import android.view.HapticFeedbackConstants;
import android.view.View;
import android.view.WindowInsets;
import android.widget.Button;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;

import java.io.IOException;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.Set;
import java.util.concurrent.ExecutorService;
import java.util.concurrent.Executors;

public final class MainActivity extends Activity {
    private static final String SITE = "https://ConsultingJoe.com";
    private static final int SURFACE = 0xFFF3F5F0;
    private static final int INK = 0xFF192B24;
    private static final int SECONDARY = 0xFF506058;
    private static final int GREEN = 0xFF20614F;
    private static final int WHITE = 0xFFFFFFFF;
    private static final int PALE_GREEN = 0xFFDAE9DF;

    private final byte[] websiteRecord = new NdefMessage(NdefRecord.createUri(SITE)).toByteArray();
    private final Set<String> verifiedCards = new HashSet<>();
    private final ExecutorService cardWorker = Executors.newSingleThreadExecutor();
    private final BroadcastReceiver nfcState = new BroadcastReceiver() {
        @Override
        public void onReceive(Context context, Intent intent) {
            updateReader();
        }
    };

    private NfcAdapter adapter;
    private volatile int readerGeneration;
    private boolean foreground;
    private boolean readerOn;
    private boolean busy;
    private boolean running;
    private boolean started;
    private int failedAttempts;
    private TextView status;
    private TextView statusDetail;
    private TextView cardId;
    private TextView verifiedTotal;
    private TextView issueTotal;
    private Button batchButton;
    private Button settingsButton;
    private Button newBatchButton;

    @Override
    protected void onCreate(Bundle savedState) {
        super.onCreate(savedState);
        if (savedState != null) {
            verifiedCards.addAll(savedState.getStringArrayList("verified"));
            failedAttempts = savedState.getInt("failed");
            running = savedState.getBoolean("running");
            started = savedState.getBoolean("started");
        }
        adapter = NfcAdapter.getDefaultAdapter(this);
        makeScreen();
    }

    @Override
    protected void onResume() {
        super.onResume();
        foreground = true;
        IntentFilter filter = new IntentFilter(NfcAdapter.ACTION_ADAPTER_STATE_CHANGED);
        if (Build.VERSION.SDK_INT >= 33) {
            registerReceiver(nfcState, filter, Context.RECEIVER_EXPORTED);
        } else {
            registerReceiver(nfcState, filter);
        }
        updateReader();
    }

    @Override
    protected void onPause() {
        foreground = false;
        unregisterReceiver(nfcState);
        disableReader();
        super.onPause();
    }

    @Override
    protected void onSaveInstanceState(Bundle state) {
        super.onSaveInstanceState(state);
        state.putStringArrayList("verified", new ArrayList<>(verifiedCards));
        state.putInt("failed", failedAttempts);
        state.putBoolean("running", running);
        state.putBoolean("started", started);
    }

    @Override
    protected void onDestroy() {
        cardWorker.shutdown();
        super.onDestroy();
    }

    private void updateReader() {
        boolean enabled = adapter != null && adapter.isEnabled();
        batchButton.setEnabled(enabled);
        settingsButton.setVisibility(adapter != null && !enabled ? View.VISIBLE : View.GONE);
        newBatchButton.setVisibility(started && !running ? View.VISIBLE : View.GONE);
        batchButton.setText(running ? "Pause batch" : started ? "Resume batch" : "Start batch");
        updateTotals();

        if (!foreground || !enabled || !running) {
            disableReader();
            if (adapter == null) {
                showStatus("NFC unavailable", "Use an Android phone with NFC.", "");
            } else if (!enabled) {
                showStatus("NFC is off", "Turn on NFC to program cards.", "");
            } else if (started) {
                showStatus("Batch paused", "Resume when you’re ready to scan another card.", "");
            } else {
                showStatus("Ready to start", "Start a batch, then tap one card at a time.", "");
            }
            return;
        }
        if (!readerOn) {
            int generation = ++readerGeneration;
            adapter.enableReaderMode(this, tag -> runOnUiThread(() -> onCard(tag, generation)),
                    NfcAdapter.FLAG_READER_NFC_A
                            | NfcAdapter.FLAG_READER_SKIP_NDEF_CHECK
                            | NfcAdapter.FLAG_READER_NO_PLATFORM_SOUNDS,
                    null);
            readerOn = true;
            showStatus("Tap a card", "Hold one card against the phone until it’s verified.", "");
        }
    }

    private void disableReader() {
        if (readerOn) {
            ++readerGeneration;
            readerOn = false;
            adapter.disableReaderMode(this);
        }
    }

    private void onCard(Tag tag, int generation) {
        if (generation != readerGeneration || busy) {
            return;
        }
        busy = true;
        cardWorker.execute(() -> {
            String uid = cardUid(tag.getId());
            CardProgrammer.Step[] current = {CardProgrammer.Step.IDENTIFY};
            CardProgrammer.Result result = null;
            String failure = null;
            try {
                postProgress(generation, uid, current[0]);
                NfcA nfc = NfcA.get(tag);
                if (nfc == null) {
                    throw new CardProgrammer.Rejected("This card doesn’t support NFC-A.");
                }
                try (NfcA connection = nfc) {
                    connection.connect();
                    CardProgrammer programmer = new CardProgrammer(command -> {
                        if (generation != readerGeneration) {
                            throw new IOException("Batch paused.");
                        }
                        return connection.transceive(command);
                    });
                    result = programmer.program(websiteRecord, step -> {
                        current[0] = step;
                        postProgress(generation, uid, step);
                    });
                }
            } catch (CardProgrammer.Rejected rejected) {
                failure = rejected.getMessage();
            } catch (TagLostException | SecurityException lost) {
                failure = current[0].label + " • Card moved. Lift and tap it again.";
            } catch (IOException problem) {
                if (result == null) {
                    failure = current[0].label + " • " + problem.getMessage() + " Lift and tap again.";
                }
            } finally {
                CardProgrammer.Result outcome = result;
                String error = failure;
                runOnUiThread(() -> {
                    busy = false;
                    if (generation == readerGeneration) {
                        showResult(uid, outcome, error);
                    }
                });
            }
        });
    }

    private void postProgress(int generation, String uid, CardProgrammer.Step step) {
        runOnUiThread(() -> {
            if (generation == readerGeneration) {
                showStatus(step.label, "Keep the card against the phone.", uid);
            }
        });
    }

    private void showResult(String uid, CardProgrammer.Result result, String failure) {
        if (result == null) {
            failedAttempts++;
            String detail = failure == null ? "Lift and tap the card again." : failure;
            showStatus("Card not verified", detail, uid);
            if (Build.VERSION.SDK_INT >= 30) {
                status.performHapticFeedback(HapticFeedbackConstants.REJECT);
            }
        } else {
            boolean firstVerification = verifiedCards.add(uid);
            String title = result == CardProgrammer.Result.PROGRAMMED ? "Card verified" : "Already programmed";
            String next = firstVerification ? "Lift this card and tap the next one."
                    : "This card is already counted. Tap the next one.";
            showStatus(title, "872-byte capacity and website verified. " + next, uid);
            if (Build.VERSION.SDK_INT >= 30) {
                status.performHapticFeedback(HapticFeedbackConstants.CONFIRM);
            }
        }
        updateTotals();
    }

    private static String cardUid(byte[] uid) {
        StringBuilder result = new StringBuilder();
        for (byte value : uid) {
            if (result.length() != 0) {
                result.append(':');
            }
            result.append(Character.toUpperCase(Character.forDigit((value >>> 4) & 0xF, 16)));
            result.append(Character.toUpperCase(Character.forDigit(value & 0xF, 16)));
        }
        return result.toString();
    }

    private void showStatus(String title, String detail, String uid) {
        status.setText(title);
        statusDetail.setText(detail);
        cardId.setText(uid);
        cardId.setVisibility(uid.isEmpty() ? View.GONE : View.VISIBLE);
    }

    private void updateTotals() {
        verifiedTotal.setText(Integer.toString(verifiedCards.size()));
        issueTotal.setText(Integer.toString(failedAttempts));
    }

    private void makeScreen() {
        ScrollView scroll = new ScrollView(this);
        scroll.setFillViewport(true);
        scroll.setBackgroundColor(SURFACE);
        if (Build.VERSION.SDK_INT >= 35) {
            scroll.setOnApplyWindowInsetsListener((view, insets) -> {
                android.graphics.Insets safe = insets.getInsets(
                        WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout());
                view.setPadding(safe.left, safe.top, safe.right, safe.bottom);
                return insets;
            });
        }
        setContentView(scroll);

        LinearLayout screen = column();
        screen.setPadding(dp(22), dp(28), dp(22), dp(22));
        scroll.addView(screen);
        add(screen, label("NFC Initializer", 33, INK, true), 0);
        add(screen, label("NTAG I²C plus 1K · 872-byte NFC capacity", 14, SECONDARY, false), 6);

        LinearLayout destination = panel(WHITE);
        add(destination, label("Website to write", 13, SECONDARY, true), 0);
        add(destination, label(SITE, 17, GREEN, true), 5);
        add(screen, destination, 26);

        LinearLayout state = panel(INK);
        status = label("", 26, WHITE, true);
        status.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        statusDetail = label("", 16, PALE_GREEN, false);
        statusDetail.setAccessibilityLiveRegion(View.ACCESSIBILITY_LIVE_REGION_POLITE);
        cardId = label("", 13, PALE_GREEN, false);
        cardId.setTypeface(Typeface.MONOSPACE);
        add(state, status, 0);
        add(state, statusDetail, 7);
        add(state, cardId, 14);
        add(screen, state, 12);

        LinearLayout counts = panel(PALE_GREEN);
        counts.setOrientation(LinearLayout.HORIZONTAL);
        verifiedTotal = addCounter(counts, "Cards verified");
        issueTotal = addCounter(counts, "Failed attempts");
        add(screen, counts, 12);

        batchButton = button("Start batch", GREEN, WHITE);
        batchButton.setOnClickListener(view -> {
            running = !running;
            started = true;
            updateReader();
        });
        add(screen, batchButton, 20);

        settingsButton = button("Open NFC settings", PALE_GREEN, INK);
        settingsButton.setOnClickListener(view -> startActivity(new Intent(Settings.ACTION_NFC_SETTINGS)));
        add(screen, settingsButton, 8);

        newBatchButton = button("New batch", PALE_GREEN, INK);
        newBatchButton.setOnClickListener(view -> {
            verifiedCards.clear();
            failedAttempts = 0;
            started = false;
            updateReader();
        });
        add(screen, newBatchButton, 8);
    }

    private TextView addCounter(LinearLayout row, String title) {
        LinearLayout cell = column();
        row.addView(cell, new LinearLayout.LayoutParams(0, -2, 1));
        TextView total = label("0", 27, INK, true);
        add(cell, total, 0);
        add(cell, label(title, 14, SECONDARY, false), 3);
        return total;
    }

    private LinearLayout column() {
        LinearLayout layout = new LinearLayout(this);
        layout.setOrientation(LinearLayout.VERTICAL);
        return layout;
    }

    private LinearLayout panel(int color) {
        LinearLayout panel = column();
        panel.setBackground(rounded(color));
        panel.setPadding(dp(18), dp(16), dp(18), dp(16));
        return panel;
    }

    private TextView label(String text, int size, int color, boolean bold) {
        TextView label = new TextView(this);
        label.setText(text);
        label.setTextSize(size);
        label.setTextColor(color);
        if (bold) {
            label.setTypeface(Typeface.DEFAULT, Typeface.BOLD);
        }
        return label;
    }

    private Button button(String text, int background, int foreground) {
        Button button = new Button(this);
        button.setText(text);
        button.setTextSize(16);
        button.setTextColor(foreground);
        button.setAllCaps(false);
        button.setMinHeight(dp(54));
        button.setBackground(new android.graphics.drawable.RippleDrawable(
                ColorStateList.valueOf(0x337F9587), rounded(background), null));
        return button;
    }

    private GradientDrawable rounded(int color) {
        GradientDrawable shape = new GradientDrawable();
        shape.setColor(color);
        shape.setCornerRadius(dp(18));
        return shape;
    }

    private void add(LinearLayout parent, View child, int topMargin) {
        LinearLayout.LayoutParams params = new LinearLayout.LayoutParams(-1, -2);
        params.topMargin = dp(topMargin);
        parent.addView(child, params);
    }

    private int dp(int value) {
        return Math.round(value * getResources().getDisplayMetrics().density);
    }
}
