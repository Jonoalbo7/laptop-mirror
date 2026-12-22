package com.limelight;

import android.app.Activity;
import android.app.AlertDialog;
import android.app.Service;
import android.content.ComponentName;
import android.content.Context;
import android.content.Intent;
import android.content.ServiceConnection;
import android.content.SharedPreferences;
import android.graphics.Color;
import android.graphics.Typeface;
import android.os.Bundle;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.text.InputType;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.WindowManager;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.TextView;

import com.limelight.binding.PlatformBinding;
import com.limelight.computers.ComputerManagerListener;
import com.limelight.computers.ComputerManagerService;
import com.limelight.nvstream.http.ComputerDetails;
import com.limelight.nvstream.http.NvApp;
import com.limelight.nvstream.http.NvHTTP;
import com.limelight.nvstream.http.PairingManager;
import com.limelight.utils.ServerHelper;

import java.util.HashSet;
import java.util.List;
import java.util.Set;

/**
 * Laptop Mirror entry point. Opens straight into the laptop's desktop stream:
 * finds the laptop (saved, or by the configured address), pairs once if needed
 * (showing the PIN to type into Sunshine on the laptop), then starts "Desktop".
 */
public class MirrorLauncher extends Activity {
    static final String PREFS = "laptop_mirror";
    static final String PREF_UUID = "laptop_uuid";
    static final String PREF_HOST = "laptop_host";
    static final String DESKTOP_APP = "Desktop";

    private TextView title, status, pinView;
    private LinearLayout buttons, welcome, found;
    private final Set<String> foundIds = new HashSet<>();
    private final Handler ui = new Handler(Looper.getMainLooper());

    private ComputerManagerService.ComputerManagerBinder managerBinder;
    private volatile boolean bound, busy, launched, stopped, pairing;
    private final Runnable restartTask = this::restart;
    private String uuid;

    private final ServiceConnection serviceConnection = new ServiceConnection() {
        public void onServiceConnected(ComponentName className, IBinder binder) {
            final ComputerManagerService.ComputerManagerBinder localBinder =
                    (ComputerManagerService.ComputerManagerBinder) binder;
            new Thread(() -> {
                localBinder.waitForReady();
                managerBinder = localBinder;
                connect();
            }).start();
        }

        public void onServiceDisconnected(ComponentName className) {
            managerBinder = null;
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        if (getIntent().getBooleanExtra("pin_shortcut", false)) {
            // adb shell am start -n com.limelight.laptopmirror/com.limelight.MirrorLauncher --ez pin_shortcut true
            requestDesktopShortcut();
            finish();
            return;
        }
        getWindow().addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON);
        matchLaptopShape();
        buildUi();
    }

    // Ask for a picture the same shape as the laptop's screen, so Sunshine adds no black bars.
    // The laptop's ink helper told us its size last time. A resolution the user picked is left alone.
    private void matchLaptopShape() {
        SharedPreferences stream = android.preference.PreferenceManager.getDefaultSharedPreferences(this);
        String now = stream.getString("list_resolution", null);
        String ours = prefs().getString("auto_resolution", prefs().getInt("defaults_version", 0) == 2 ? "1920x1200" : "1920x1080");
        if (now != null && !now.equals(ours)) {
            return;
        }
        SharedPreferences ink = getSharedPreferences("ink", MODE_PRIVATE);
        String best = streamSizeFor(ink.getInt("laptopWidth", 0), ink.getInt("laptopHeight", 0));
        if (best != null) {
            stream.edit().putString("list_resolution", best).apply();
            prefs().edit().putString("auto_resolution", best).apply();
        }
    }

    // The laptop's own size, scaled down to fit 1920x1200 so any tablet can decode it smoothly
    static String streamSizeFor(int width, int height) {
        if (width < 320 || height < 320) {
            return null;
        }
        double scale = Math.min(1, Math.min(1920.0 / width, 1200.0 / height));
        return ((int) Math.round(width * scale / 2) * 2) + "x" + ((int) Math.round(height * scale / 2) * 2);
    }

    // Asks the launcher to put a "Laptop Mirror" icon on the desktop (the launcher confirms it).
    private void requestDesktopShortcut() {
        if (android.os.Build.VERSION.SDK_INT < 26) {
            return;
        }
        android.content.pm.ShortcutManager sm = getSystemService(android.content.pm.ShortcutManager.class);
        if (sm == null || !sm.isRequestPinShortcutSupported()) {
            return;
        }
        Intent open = new Intent(this, MirrorLauncher.class).setAction(Intent.ACTION_MAIN)
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK | Intent.FLAG_ACTIVITY_CLEAR_TASK);
        android.content.pm.ShortcutInfo info = new android.content.pm.ShortcutInfo.Builder(this, "laptop_mirror_desktop")
                .setShortLabel("Laptop Mirror")
                .setIcon(android.graphics.drawable.Icon.createWithResource(this, R.drawable.ic_mirror))
                .setIntent(open)
                .build();
        sm.requestPinShortcut(info, null);
    }

    @Override
    protected void onStart() {
        super.onStart();
        stopped = false;
        launched = false;
        setStatus("Connecting to the laptop…", null);
        bindService(new Intent(this, ComputerManagerService.class), serviceConnection, Service.BIND_AUTO_CREATE);
        bound = true;
    }

    @Override
    protected void onStop() {
        super.onStop();
        stopped = true;
        ui.removeCallbacksAndMessages(null);
        if (bound) {
            if (managerBinder != null) {
                managerBinder.stopPolling();
            }
            unbindService(serviceConnection);
            bound = false;
            managerBinder = null;
        }
    }

    private SharedPreferences prefs() {
        return getSharedPreferences(PREFS, Context.MODE_PRIVATE);
    }

    private String host() {
        return prefs().getString(PREF_HOST, "");
    }

    // Runs on a worker thread
    private void connect() {
        if (stopped || managerBinder == null) {
            return;
        }
        uuid = prefs().getString(PREF_UUID, null);
        ComputerDetails computer = uuid != null ? managerBinder.getComputer(uuid) : null;

        if (computer == null && host().isEmpty()) {
            firstRun();
            return;
        }
        if (computer == null) {
            setStatus("Looking for the laptop at " + host() + "…", null);
            ComputerDetails details = new ComputerDetails();
            String h = host();
            int port = NvHTTP.DEFAULT_HTTP_PORT;
            int colon = h.lastIndexOf(':');
            if (colon > 0 && h.indexOf(':') == colon) { // "host:port" (IPv4 or name)
                try {
                    port = Integer.parseInt(h.substring(colon + 1));
                    h = h.substring(0, colon);
                } catch (NumberFormatException ignored) {
                }
            }
            details.manualAddress = new ComputerDetails.AddressTuple(h, port);
            boolean ok;
            try {
                ok = managerBinder.addComputerBlocking(details);
            } catch (InterruptedException e) {
                return;
            } catch (IllegalArgumentException e) {
                ok = false;
            }
            if (!ok || details.uuid == null) {
                offline("Can't reach the laptop at " + host() + ".");
                ui.postDelayed(restartTask, 5000);
                return;
            }
            uuid = details.uuid;
            prefs().edit().putString(PREF_UUID, uuid).apply();
        }

        managerBinder.invalidateStateForComputer(uuid);
        // Watchdog: if nothing has launched in 15 s (e.g. a poll failed while the laptop was still
        // clearing an interrupted stream), start over instead of waiting forever.
        ui.removeCallbacks(restartTask);
        ui.postDelayed(restartTask, 15000);
        managerBinder.startPolling(new ComputerManagerListener() {
            @Override
            public void notifyComputerUpdated(ComputerDetails details) {
                if (uuid == null || !uuid.equalsIgnoreCase(details.uuid) || busy || launched || stopped) {
                    return;
                }
                if (details.state == ComputerDetails.State.ONLINE) {
                    busy = true;
                    new Thread(() -> {
                        try {
                            if (details.pairState == PairingManager.PairState.PAIRED) {
                                launch(details);
                            } else {
                                pair(details);
                            }
                        } finally {
                            busy = false;
                        }
                    }).start();
                } else if (details.state == ComputerDetails.State.OFFLINE) {
                    // Polling keeps going, so we start automatically once it comes online
                    offline("The laptop isn't answering.");
                }
            }
        });
    }

    // No laptop chosen yet: list the ones Sunshine announces on this network, or take an address
    private void firstRun() {
        ui.post(() -> {
            title.setText("Welcome to Laptop Mirror");
            status.setText("First run the laptop setup on your Windows laptop. It shows the address to type here.\n"
                    + "Laptops on this Wi-Fi also appear below by themselves.");
            buttons.setVisibility(View.GONE);
            welcome.setVisibility(View.VISIBLE);
        });
        managerBinder.startPolling(details -> ui.post(() -> {
            if (stopped || welcome.getVisibility() != View.VISIBLE || details.uuid == null
                    || details.state != ComputerDetails.State.ONLINE || !foundIds.add(details.uuid)) {
                return;
            }
            found.addView(button("Connect to " + details.name, v -> {
                prefs().edit().putString(PREF_UUID, details.uuid).apply();
                leaveFirstRun();
            }));
        }));
    }

    private void leaveFirstRun() {
        welcome.setVisibility(View.GONE);
        title.setText("Laptop Mirror");
        restart();
    }

    private void pair(ComputerDetails computer) {
        pairing = true;
        ui.removeCallbacks(restartTask);
        managerBinder.stopPolling();
        String message;
        try {
            NvHTTP http = new NvHTTP(ServerHelper.getCurrentAddressFromComputer(computer),
                    computer.httpsPort, managerBinder.getUniqueId(), computer.serverCert,
                    PlatformBinding.getCryptoProvider(this));
            if (http.getPairState() != PairingManager.PairState.PAIRED) {
                String pin = PairingManager.generatePinString();
                ui.post(() -> {
                    title.setText("Pair with the laptop (one time)");
                    status.setText("On the laptop, open https://localhost:47990 and go to the PIN tab.\n"
                            + "Type this PIN, name the device \"Tablet\" and press Send:");
                    pinView.setText(pin);
                    pinView.setVisibility(View.VISIBLE);
                    buttons.setVisibility(View.GONE);
                });
                PairingManager pm = http.getPairingManager();
                PairingManager.PairState state = pm.pair(http.getServerInfo(true), pin);
                if (state == PairingManager.PairState.PAIRED) {
                    managerBinder.getComputer(computer.uuid).serverCert = pm.getPairedCert();
                    managerBinder.invalidateStateForComputer(computer.uuid);
                    message = null;
                } else if (state == PairingManager.PairState.PIN_WRONG) {
                    message = "That PIN was wrong.";
                } else if (state == PairingManager.PairState.ALREADY_IN_PROGRESS) {
                    message = "The laptop is already pairing with another device.";
                } else {
                    message = "Pairing didn't finish.";
                }
            } else {
                message = null;
            }
        } catch (Exception e) {
            message = "Pairing failed: " + e.getMessage();
        }
        pairing = false;
        ui.post(() -> {
            pinView.setVisibility(View.GONE);
            title.setText("Laptop Mirror");
        });
        if (message != null) {
            setStatus(message, true);
            return;
        }
        // Paired: polling picks the laptop up again and launches the desktop
        ui.post(this::restart);
    }

    private void launch(ComputerDetails computer) {
        setStatus("Opening the laptop's screen…", null);
        NvApp app = null;
        try {
            NvHTTP http = new NvHTTP(ServerHelper.getCurrentAddressFromComputer(computer),
                    computer.httpsPort, managerBinder.getUniqueId(), computer.serverCert,
                    PlatformBinding.getCryptoProvider(this));
            List<NvApp> apps = http.getAppList();
            if (computer.runningGameId != 0) {
                // Resume whatever the laptop is already streaming
                for (NvApp a : apps) {
                    if (a.getAppId() == computer.runningGameId) {
                        app = a;
                    }
                }
            }
            if (app == null) {
                for (NvApp a : apps) {
                    if (a.getAppName().equalsIgnoreCase(DESKTOP_APP)) {
                        app = a;
                    }
                }
            }
            if (app == null && !apps.isEmpty()) {
                app = apps.get(0);
            }
        } catch (Exception e) {
            setStatus("Couldn't read the laptop's apps: " + e.getMessage(), true);
            return;
        }
        if (app == null) {
            setStatus("Sunshine on the laptop has no Desktop app.", true);
            return;
        }
        final NvApp target = app;
        ui.post(() -> {
            if (launched || stopped || managerBinder == null) {
                return;
            }
            launched = true;
            Intent i = ServerHelper.createStartIntent(this, target, computer, managerBinder);
            managerBinder.stopPolling();
            startActivity(i);
            finish();
            overridePendingTransition(0, 0);
        });
    }

    private void offline(String why) {
        setStatus(why + "\nMake sure the laptop is on and Sunshine is running. "
                + "This screen opens the mirror by itself as soon as the laptop answers.", true);
    }

    private void restart() {
        ui.removeCallbacks(restartTask);
        if (stopped || pairing || launched || busy) {
            if (!stopped && !launched && busy) {
                ui.postDelayed(restartTask, 15000); // still working on it; check again later
            }
            return;
        }
        if (managerBinder != null) {
            managerBinder.stopPolling();
        }
        setStatus("Connecting to the laptop…", null);
        new Thread(this::connect).start();
    }

    // showButtons: null = leave as is, true/false = show/hide
    private void setStatus(String text, Boolean showButtons) {
        ui.post(() -> {
            if (pairing) {
                return;
            }
            status.setText(text);
            if (showButtons != null) {
                buttons.setVisibility(showButtons ? View.VISIBLE : View.GONE);
            }
        });
    }

    private void changeAddress() {
        final EditText input = new EditText(this);
        input.setInputType(InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_URI);
        input.setText(host());
        new AlertDialog.Builder(this)
                .setTitle("Laptop address")
                .setMessage("The address the laptop setup showed, such as 100.101.102.103 (Tailscale) or 192.168.1.20 (same Wi-Fi).")
                .setView(input)
                .setPositiveButton("Save", (d, w) -> {
                    String h = input.getText().toString().trim();
                    if (!h.isEmpty()) {
                        prefs().edit().putString(PREF_HOST, h).remove(PREF_UUID).apply();
                        if (managerBinder != null) {
                            managerBinder.stopPolling();
                        }
                        leaveFirstRun();
                    }
                })
                .setNegativeButton("Cancel", null)
                .show();
    }

    private int dp(int v) {
        return (int) TypedValue.applyDimension(TypedValue.COMPLEX_UNIT_DIP, v, getResources().getDisplayMetrics());
    }

    private Button button(String text, View.OnClickListener l) {
        Button b = new Button(this);
        b.setText(text);
        b.setAllCaps(false);
        b.setOnClickListener(l);
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                LinearLayout.LayoutParams.WRAP_CONTENT, LinearLayout.LayoutParams.WRAP_CONTENT);
        lp.setMargins(dp(8), 0, dp(8), 0);
        b.setLayoutParams(lp);
        return b;
    }

    private void buildUi() {
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setGravity(Gravity.CENTER);
        root.setBackgroundColor(Color.rgb(16, 20, 28));
        root.setPadding(dp(32), dp(32), dp(32), dp(32));

        title = new TextView(this);
        title.setText("Laptop Mirror");
        title.setTextColor(Color.WHITE);
        title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 28);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        title.setGravity(Gravity.CENTER);
        root.addView(title);

        status = new TextView(this);
        status.setTextColor(Color.rgb(200, 208, 220));
        status.setTextSize(TypedValue.COMPLEX_UNIT_SP, 17);
        status.setGravity(Gravity.CENTER);
        status.setPadding(0, dp(16), 0, dp(16));
        root.addView(status);

        pinView = new TextView(this);
        pinView.setTextColor(Color.rgb(120, 200, 255));
        pinView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 64);
        pinView.setTypeface(Typeface.MONOSPACE, Typeface.BOLD);
        pinView.setLetterSpacing(0.2f);
        pinView.setGravity(Gravity.CENTER);
        pinView.setVisibility(View.GONE);
        root.addView(pinView);

        buttons = new LinearLayout(this);
        buttons.setOrientation(LinearLayout.HORIZONTAL);
        buttons.setGravity(Gravity.CENTER);
        buttons.setVisibility(View.GONE);
        buttons.addView(button("Retry", v -> {
            if (managerBinder != null) {
                managerBinder.stopPolling();
            }
            restart();
        }));
        buttons.addView(button("Laptop address", v -> changeAddress()));
        buttons.addView(button("Stream settings", v ->
                startActivity(new Intent(this, com.limelight.preferences.StreamSettings.class))));
        buttons.addView(button("Computers", v -> startActivity(new Intent(this, PcView.class))));
        root.addView(buttons);

        welcome = new LinearLayout(this);
        welcome.setOrientation(LinearLayout.VERTICAL);
        welcome.setGravity(Gravity.CENTER);
        welcome.setVisibility(View.GONE);
        found = new LinearLayout(this);
        found.setOrientation(LinearLayout.VERTICAL);
        found.setGravity(Gravity.CENTER);
        welcome.addView(found);
        welcome.addView(button("Type the laptop's address", v -> changeAddress()));
        root.addView(welcome);

        setContentView(root);
    }
}
