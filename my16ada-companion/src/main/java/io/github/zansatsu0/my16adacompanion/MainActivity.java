package io.github.zansatsu0.my16adacompanion;

import android.Manifest;
import android.app.Activity;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.text.InputType;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.CompoundButton;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;

import org.json.JSONArray;
import org.json.JSONObject;

import java.util.ArrayList;
import java.util.List;
import java.util.Locale;

/**
 * Clean dark-mode dashboard for MY16ADA Car Companion.
 *   1. Runtime permission prompt (Phone, Nearby Devices/BT, Notifications).
 *   2. Manual opt-out Switch for Automated Log Collection (ON by default).
 *   3. Comms-over-logs priority toggle (ON by default) + live log gate badge.
 *   4. Adjustable Car Connection Grace Period (0..120 s, default 30 s).
 *   5. Hands-Free & Android Auto Comms Health + Auto-Heal monitor & controls.
 *   6. Redundant Phone OTA card (explicitly EXEMPT from log opt-out & grace throttling).
 *   7. In-app Relay, OTA & LAN Endpoint settings persisted privately (0600) to relay_secrets.json.
 */
public final class MainActivity extends Activity {

    private static final int REQ_RUNTIME_PERMS = 4201;

    private CompanionConfig config;
    private final Handler uiHandler = new Handler(Looper.getMainLooper());
    private boolean updatingUi = false;
    private boolean autoPromptedPerms = false;

    private TextView headerBadge;
    private LinearLayout permBanner;
    private TextView permBannerText;
    private Switch autoLogSwitch;
    private Switch prioritizeCommsSwitch;
    private Switch healHfpSwitch;
    private Switch healAaSwitch;
    private TextView graceValueLabel;
    private SeekBar graceSeekBar;
    private TextView healthText;
    private TextView logText;
    private TextView otaText;

    // Settings card views
    private TextView settingsStatusText;
    private EditText editRelayToken;
    private EditText editOtaToken;
    private EditText editLaptopHostPort;
    private EditText editHaosHostPort;
    private EditText editHuLanHost;
    private EditText editHandsFreeMac;

    private final Runnable refreshTicker = new Runnable() {
        @Override
        public void run() {
            refreshDashboard();
            uiHandler.postDelayed(this, 2000L);
        }
    };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        config = new CompanionConfig(this);
        CompanionService.ensureRunning(this);

        ScrollView scroll = new ScrollView(this);
        scroll.setBackgroundColor(Color.parseColor("#0D1117"));

        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        int pad = dp(14);
        root.setPadding(pad, dp(34), pad, dp(24));
        scroll.addView(root, new ViewGroup.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT));

        // Header
        TextView title = new TextView(this);
        title.setText("MY16ADA Car Companion");
        title.setTextColor(Color.WHITE);
        title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 21);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        root.addView(title);

        headerBadge = new TextView(this);
        headerBadge.setTextColor(Color.parseColor("#7EE787"));
        headerBadge.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        headerBadge.setTypeface(Typeface.MONOSPACE);
        headerBadge.setPadding(0, dp(4), 0, dp(10));
        root.addView(headerBadge);

        // Runtime Permission Banner (hidden once all required permissions are granted)
        permBanner = makeBanner("#2D1E0A", "#D29922");
        permBannerText = new TextView(this);
        permBannerText.setTextColor(Color.parseColor("#F0C674"));
        permBannerText.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        permBanner.addView(permBannerText);
        Button btnGrantPerms = makeBtn("Grant Required Permissions", "#9A6700");
        btnGrantPerms.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { requestMissingPermissions(); }
        });
        permBanner.addView(btnGrantPerms, topLp(dp(8)));
        root.addView(permBanner, topLp(dp(4)));

        // Card 1: Log Collection Opt-Out & Car Connection Grace Period
        LinearLayout c1 = makeCard("1. Log Collection & Car Grace Period");
        autoLogSwitch = makeSwitch("Automated Log Collection (Opt-Out: ON by default)",
                config.isAutoLogCollectionEnabled(), new CompoundButton.OnCheckedChangeListener() {
                    @Override public void onCheckedChanged(CompoundButton b, boolean checked) {
                        if (updatingUi) return;
                        config.setAutoLogCollectionEnabled(checked);
                        toast("Automated Log Collection: " + (checked ? "ENABLED" : "DISABLED (Audio Protected)"));
                        refreshDashboard();
                    }
                });
        c1.addView(autoLogSwitch);

        prioritizeCommsSwitch = makeSwitch("Prioritize Head-Unit Comms Over Logs (Audio-Safe)",
                config.isPrioritizeCommsOverLogs(), new CompoundButton.OnCheckedChangeListener() {
                    @Override public void onCheckedChanged(CompoundButton b, boolean checked) {
                        if (updatingUi) return;
                        config.setPrioritizeCommsOverLogs(checked);
                        refreshDashboard();
                    }
                });
        c1.addView(prioritizeCommsSwitch);

        graceValueLabel = new TextView(this);
        graceValueLabel.setTextColor(Color.parseColor("#E6EDF3"));
        graceValueLabel.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        graceValueLabel.setPadding(0, dp(8), 0, dp(4));
        c1.addView(graceValueLabel);

        graceSeekBar = new SeekBar(this);
        graceSeekBar.setMax(CompanionConfig.MAX_GRACE_PERIOD_SEC / 5); // 0..24 -> 0..120s in 5s steps
        graceSeekBar.setProgress(config.getCarGracePeriodSec() / 5);
        graceSeekBar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override
            public void onProgressChanged(SeekBar sb, int prog, boolean fromUser) {
                int sec = prog * 5;
                graceValueLabel.setText("Car 5 GHz AP Connection Grace Period: " + sec + "s (default 30s)");
                if (fromUser) {
                    config.setCarGracePeriodSec(sec);
                }
            }
            @Override public void onStartTrackingTouch(SeekBar sb) {}
            @Override public void onStopTrackingTouch(SeekBar sb) { refreshDashboard(); }
        });
        c1.addView(graceSeekBar);

        LinearLayout graceBtnRow = makeRow();
        Button gMinus = makeBtn("-5s", "#30363D");
        gMinus.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { adjustGrace(-5); }
        });
        Button gDefault = makeBtn("Reset 30s", "#1F6FEB");
        gDefault.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { setGrace(30); }
        });
        Button gPlus = makeBtn("+5s", "#30363D");
        gPlus.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { adjustGrace(5); }
        });
        graceBtnRow.addView(gMinus, weightLp(1f, 0, dp(4)));
        graceBtnRow.addView(gDefault, weightLp(1.4f, dp(4), dp(4)));
        graceBtnRow.addView(gPlus, weightLp(1f, dp(4), 0));
        c1.addView(graceBtnRow, topLp(dp(6)));
        root.addView(c1, topLp(dp(6)));

        // Card 2: Hands-Free & Android Auto Comms Health + Auto-Heal
        LinearLayout c2 = makeCard("2. Hands-Free & Android Auto Health (v1.0.2)");
        healHfpSwitch = makeSwitch("HFP Profile Reconnect (Call Audio Owned by Head Unit/Telecom)",
                config.isAutoHealHandsFreeEnabled(), new CompoundButton.OnCheckedChangeListener() {
                    @Override public void onCheckedChanged(CompoundButton b, boolean checked) {
                        if (updatingUi) return;
                        config.setAutoHealHandsFreeEnabled(checked);
                        refreshDashboard();
                    }
                });
        c2.addView(healHfpSwitch);

        healAaSwitch = makeSwitch("Auto-Heal AA Drops, Rogue A2DP & Stuck SCO",
                config.isAutoHealAaCommsEnabled(), new CompoundButton.OnCheckedChangeListener() {
                    @Override public void onCheckedChanged(CompoundButton b, boolean checked) {
                        if (updatingUi) return;
                        config.setAutoHealAaCommsEnabled(checked);
                        refreshDashboard();
                    }
                });
        c2.addView(healAaSwitch);

        healthText = makeMonoBody();
        c2.addView(healthText);

        LinearLayout healthBtns = makeRow();
        Button bProbe = makeBtn("Health Probe", "#238636");
        bProbe.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                sendSvcAction(CompanionService.ACTION_HEALTH_CHECK);
                toast("Running MY16ADA comms health probe...");
            }
        });
        Button bSco = makeBtn("Clear/Audit BT SCO", "#9A6700");
        bSco.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                CompanionService svc = CompanionService.getInstance();
                if (svc != null) {
                    JSONObject r = svc.getHealth().triggerManualScoHealTest();
                    toast("BT SCO test: " + r.optString("action", r.optString("error", "done")));
                    refreshDashboard();
                }
            }
        });
        healthBtns.addView(bProbe, weightLp(1f, 0, dp(4)));
        healthBtns.addView(bSco, weightLp(1f, dp(4), 0));
        c2.addView(healthBtns, topLp(dp(8)));
        root.addView(c2, topLp(dp(10)));

        // Card 3: 4 MB Log Relay (Manual & Opt-Out)
        LinearLayout c3 = makeCard("3. 4 MB Head-Unit Log Relay (Laptop + HAOS)");
        logText = makeMonoBody();
        c3.addView(logText);

        LinearLayout logBtns = makeRow();
        Button bPull = makeBtn("Pull Logs Now", "#30363D");
        bPull.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                sendSvcAction(CompanionService.ACTION_PULL_LOGS);
                toast("Manual log snapshot requested");
            }
        });
        Button bPush = makeBtn("Push to Laptop", "#1F6FEB");
        bPush.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                sendSvcAction(CompanionService.ACTION_PUSH_LOGS);
                toast("Pushing unsynced log bundles...");
            }
        });
        logBtns.addView(bPull, weightLp(1f, 0, dp(4)));
        logBtns.addView(bPush, weightLp(1f, dp(4), 0));
        c3.addView(logBtns, topLp(dp(8)));
        root.addView(c3, topLp(dp(10)));

        // Card 4: Redundant Phone OTA (Exempt from Log Opt-Out & Grace)
        LinearLayout c4 = makeCard("4. Redundant Phone OTA (Exempt from Log Throttle)");
        otaText = makeMonoBody();
        c4.addView(otaText);

        LinearLayout otaBtns = makeRow();
        Button bSyncOta = makeBtn("Sync Home OTA", "#8957E5");
        bSyncOta.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                sendSvcAction(CompanionService.ACTION_OTA_SYNC_HOME);
                toast("Syncing redundant OTA with Home Assistant...");
            }
        });
        Button bPushOta = makeBtn("Push OTA to Car", "#238636");
        bPushOta.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                sendSvcAction(CompanionService.ACTION_OTA_PUSH_CAR);
                toast("Checking MY16ADA OTA status...");
            }
        });
        otaBtns.addView(bSyncOta, weightLp(1f, 0, dp(4)));
        otaBtns.addView(bPushOta, weightLp(1f, dp(4), 0));
        c4.addView(otaBtns, topLp(dp(8)));
        root.addView(c4, topLp(dp(10)));

        // Card 5: In-App Relay, OTA & LAN Settings (privately persisted as 0600 relay_secrets.json)
        LinearLayout c5 = makeCard("5. Relay, OTA & LAN Settings (Private 0600)");
        settingsStatusText = makeMonoBody();
        c5.addView(settingsStatusText);

        c5.addView(makeFieldLabel("Relay Bearer Token (for workstation/HAOS log upload):"));
        editRelayToken = makeInput("Paste shared relay bearer token", true);
        c5.addView(editRelayToken, topLp(dp(3)));

        c5.addView(makeFieldLabel("Head-Unit OTA Token (optional — matches HeadUnit Diag):"));
        editOtaToken = makeInput("Paste MY16ADA OTA token", true);
        c5.addView(editOtaToken, topLp(dp(3)));

        c5.addView(makeFieldLabel("Workstation Log Receiver Host[:Port] (blank = auto mDNS):"));
        editLaptopHostPort = makeInput("e.g. 192.0.2.20:8766 (blank for mDNS)", false);
        c5.addView(editLaptopHostPort, topLp(dp(3)));

        c5.addView(makeFieldLabel("Home Assistant Fallback Host[:Port] (optional):"));
        editHaosHostPort = makeInput("e.g. 192.0.2.30:8765 (optional)", false);
        c5.addView(editHaosHostPort, topLp(dp(3)));

        c5.addView(makeFieldLabel("Head-Unit Driveway LAN IP (optional; 5G AP is 192.168.49.1):"));
        editHuLanHost = makeInput("e.g. 192.0.2.10 (optional)", false);
        c5.addView(editHuLanHost, topLp(dp(3)));

        c5.addView(makeFieldLabel("HandsFreeLink BT MAC (blank = auto-match by name):"));
        editHandsFreeMac = makeInput("XX:XX:XX:XX:XX:XX (blank for auto)", false);
        c5.addView(editHandsFreeMac, topLp(dp(3)));

        LinearLayout cfgBtns = makeRow();
        Button bSaveCfg = makeBtn("Save Settings", "#238636");
        bSaveCfg.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) { saveEndpointSettings(); }
        });
        Button bClearTok = makeBtn("Clear Tokens", "#DA3633");
        bClearTok.setOnClickListener(new View.OnClickListener() {
            @Override public void onClick(View v) {
                if (config.clearTokens()) {
                    editRelayToken.setText("");
                    editOtaToken.setText("");
                    populateSettingsFields();
                    CompanionService svc = CompanionService.getInstance();
                    if (svc != null) svc.onConfigUpdated();
                    toast("Saved tokens cleared");
                    refreshDashboard();
                } else {
                    toast("Failed clearing tokens");
                }
            }
        });
        cfgBtns.addView(bSaveCfg, weightLp(1.3f, 0, dp(4)));
        cfgBtns.addView(bClearTok, weightLp(1f, dp(4), 0));
        c5.addView(cfgBtns, topLp(dp(10)));
        root.addView(c5, topLp(dp(10)));

        setContentView(scroll);
        populateSettingsFields();
        updatePermissionBanner();
        if (!autoPromptedPerms && !getMissingPermissions().isEmpty()) {
            autoPromptedPerms = true;
            requestMissingPermissions();
        }
        refreshDashboard();
    }

    @Override
    protected void onResume() {
        super.onResume();
        CompanionService.ensureRunning(this);
        updatePermissionBanner();
        uiHandler.post(refreshTicker);
    }

    @Override
    protected void onPause() {
        uiHandler.removeCallbacks(refreshTicker);
        super.onPause();
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        if (requestCode == REQ_RUNTIME_PERMS) {
            updatePermissionBanner();
            CompanionService svc = CompanionService.getInstance();
            if (svc != null) {
                svc.onPermissionsUpdated();
            }
            refreshDashboard();
        }
    }

    private List<String> getMissingPermissions() {
        List<String> missing = new ArrayList<String>();
        if (checkSelfPermission(Manifest.permission.READ_PHONE_STATE) != PackageManager.PERMISSION_GRANTED) {
            missing.add(Manifest.permission.READ_PHONE_STATE);
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S
                && checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) != PackageManager.PERMISSION_GRANTED) {
            missing.add(Manifest.permission.BLUETOOTH_CONNECT);
        }
        if (Build.VERSION.SDK_INT >= 33
                && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            missing.add(Manifest.permission.POST_NOTIFICATIONS);
        }
        return missing;
    }

    private void requestMissingPermissions() {
        List<String> missing = getMissingPermissions();
        if (missing.isEmpty()) {
            toast("All required permissions are granted");
            updatePermissionBanner();
            return;
        }
        requestPermissions(missing.toArray(new String[0]), REQ_RUNTIME_PERMS);
    }

    private void updatePermissionBanner() {
        List<String> missing = getMissingPermissions();
        if (missing.isEmpty()) {
            permBanner.setVisibility(View.GONE);
            return;
        }
        StringBuilder sb = new StringBuilder("Missing runtime permissions needed for Hands-Free monitoring & alerts: ");
        for (int i = 0; i < missing.size(); i++) {
            if (i > 0) sb.append(", ");
            String p = missing.get(i);
            int dot = p.lastIndexOf('.');
            sb.append(dot >= 0 ? p.substring(dot + 1) : p);
        }
        permBannerText.setText(sb.toString());
        permBanner.setVisibility(View.VISIBLE);
    }

    private void populateSettingsFields() {
        CompanionConfig.Secrets s = config.loadSecrets();
        editRelayToken.setText("");
        editRelayToken.setHint(s.relayToken.length() >= 16
                ? "(configured — leave blank to keep)"
                : "Paste shared relay bearer token (>= 16 chars)");
        editOtaToken.setText("");
        editOtaToken.setHint(s.otaToken.length() >= 16
                ? "(configured — leave blank to keep)"
                : "Paste MY16ADA OTA token (optional, >= 16 chars)");
        editLaptopHostPort.setText(s.laptopHost.isEmpty() ? "" : (s.laptopHost + ":" + s.laptopPort));
        editHaosHostPort.setText(s.haosHost.isEmpty() ? "" : (s.haosHost + ":" + s.haosPort));
        editHuLanHost.setText(s.headunitLanHost);
        editHandsFreeMac.setText(s.handsFreeMac);
        updateSettingsStatusLine(s);
    }

    private void updateSettingsStatusLine(CompanionConfig.Secrets s) {
        String txt = "Relay Token: " + (s.relayToken.length() >= 16 ? "CONFIGURED" : "NOT SET")
                + " · OTA Token: " + (s.otaToken.length() >= 16 ? "CONFIGURED" : "NOT SET") + "\n"
                + "Leave token fields blank to keep existing saved values.";
        settingsStatusText.setText(txt);
    }

    private void saveEndpointSettings() {
        String relayRaw = editRelayToken.getText().toString().trim();
        String otaRaw = editOtaToken.getText().toString().trim();
        String lapRaw = editLaptopHostPort.getText().toString().trim();
        String haRaw = editHaosHostPort.getText().toString().trim();
        String huLanRaw = editHuLanHost.getText().toString().trim();
        String macRaw = editHandsFreeMac.getText().toString().trim().toUpperCase(Locale.US);

        if (!relayRaw.isEmpty() && relayRaw.length() < 16) {
            toast("Relay token must be at least 16 characters (or blank to keep)");
            return;
        }
        if (!otaRaw.isEmpty() && otaRaw.length() < 16) {
            toast("OTA token must be at least 16 characters (or blank to keep)");
            return;
        }
        if (!macRaw.isEmpty() && !macRaw.matches("([0-9A-F]{2}:){5}[0-9A-F]{2}")) {
            toast("BT MAC must be XX:XX:XX:XX:XX:XX (or blank for auto-match)");
            return;
        }

        HostPort lap = parseHostPort(lapRaw, CompanionConfig.DEFAULT_LAPTOP_PORT);
        if (lap == null) {
            toast("Invalid Laptop host[:port]");
            return;
        }
        HostPort ha = parseHostPort(haRaw, CompanionConfig.DEFAULT_HAOS_PORT);
        if (ha == null) {
            toast("Invalid Home Assistant host[:port]");
            return;
        }
        if (!huLanRaw.isEmpty() && (huLanRaw.contains("/") || huLanRaw.contains(" ") || huLanRaw.contains(":"))) {
            toast("Enter Head-Unit LAN IP/hostname only (port 8088 is automatic)");
            return;
        }

        boolean ok = config.saveSecrets(
                relayRaw.isEmpty() ? null : relayRaw,
                otaRaw.isEmpty() ? null : otaRaw,
                lap.host, lap.port,
                ha.host, ha.port,
                huLanRaw,
                macRaw);
        if (ok) {
            populateSettingsFields();
            CompanionService svc = CompanionService.getInstance();
            if (svc != null) svc.onConfigUpdated();
            toast("Settings saved privately (0600)");
            refreshDashboard();
        } else {
            toast("Failed saving settings");
        }
    }

    private static final class HostPort {
        final String host;
        final int port;
        HostPort(String host, int port) {
            this.host = host;
            this.port = port;
        }
    }

    private static HostPort parseHostPort(String raw, int defaultPort) {
        if (raw == null || raw.isEmpty()) {
            return new HostPort("", defaultPort);
        }
        String s = raw.trim();
        if (s.startsWith("http://")) s = s.substring(7);
        if (s.startsWith("https://")) s = s.substring(8);
        if (s.contains("/") || s.contains(" ")) return null;
        int colon = s.lastIndexOf(':');
        if (colon > 0) {
            String h = s.substring(0, colon).trim();
            String pStr = s.substring(colon + 1).trim();
            if (h.isEmpty()) return null;
            try {
                int p = Integer.parseInt(pStr);
                if (p < 1 || p > 65535) return null;
                return new HostPort(h, p);
            } catch (NumberFormatException e) {
                return null;
            }
        }
        return new HostPort(s, defaultPort);
    }

    private void adjustGrace(int delta) {
        setGrace(config.getCarGracePeriodSec() + delta);
    }

    private void setGrace(int sec) {
        int clamped = CompanionConfig.clampGrace(sec);
        config.setCarGracePeriodSec(clamped);
        graceSeekBar.setProgress(clamped / 5);
        graceValueLabel.setText("Car 5 GHz AP Connection Grace Period: " + clamped + "s (default 30s)");
        refreshDashboard();
    }

    private void sendSvcAction(String action) {
        Intent i = new Intent(this, CompanionService.class);
        i.setAction(action);
        startForegroundService(i);
    }

    private void refreshDashboard() {
        updatingUi = true;
        try {
            autoLogSwitch.setChecked(config.isAutoLogCollectionEnabled());
            prioritizeCommsSwitch.setChecked(config.isPrioritizeCommsOverLogs());
            healHfpSwitch.setChecked(config.isAutoHealHandsFreeEnabled());
            healAaSwitch.setChecked(config.isAutoHealAaCommsEnabled());
            int gSec = config.getCarGracePeriodSec();
            graceValueLabel.setText("Car 5 GHz AP Connection Grace Period: " + gSec + "s (default 30s)");
            graceSeekBar.setProgress(gSec / 5);
            updateSettingsStatusLine(config.loadSecrets());

            CompanionService svc = CompanionService.getInstance();
            if (svc == null) {
                headerBadge.setText("Service starting...");
                return;
            }
            JSONObject st = svc.buildCombinedStatusJson();
            JSONObject h = st.optJSONObject("health");
            JSONObject l = st.optJSONObject("logs");
            JSONObject o = st.optJSONObject("ota");

            String netLabel = l != null && l.optBoolean("on_car_ap") ? "CAR 5 GHz AP"
                    : (l != null && l.optBoolean("on_home_lan") ? "HOME LAN" : "CELL/IDLE");
            int graceRem = h != null ? h.optInt("grace_remaining_sec", 0) : 0;
            headerBadge.setText("Status: " + netLabel
                    + (graceRem > 0 ? (" · GRACE " + graceRem + "s") : "")
                    + " · IPC 127.0.0.1:" + CompanionService.IPC_PORT);

            if (h != null) {
                JSONObject gate = h.optJSONObject("log_collection_gate");
                String gateStr = gate != null ? (gate.optBoolean("allowed") ? "ALLOW" : "DEFER")
                        + " (" + gate.optString("reason") + ")" : "unknown";
                StringBuilder hb = new StringBuilder();
                hb.append("BT HFP: ").append(h.optBoolean("phone_hfp_connected") ? "CONNECTED " : "DISCONNECTED ")
                        .append(h.optString("phone_hfp_device", "")).append('\n');
                hb.append("Audio Route: ").append(h.optString("comm_device", "NONE"))
                        .append(" · Call: ").append(h.optString("call_state", "IDLE"))
                        .append(" · Music: ").append(h.optBoolean("music_active") ? "PLAYING" : "IDLE").append('\n');
                hb.append("Car 5G AP: RSSI=").append(h.optInt("wifi_rssi_dbm", 0)).append(" dBm")
                        .append(" · RTT=").append(h.optLong("headunit_rtt_ms", -1)).append(" ms")
                        .append(" · AA=").append(h.optString("headunit_aa_state", "UNKNOWN")).append('\n');
                hb.append("Log Gate: ").append(gateStr).append('\n');
                hb.append("HFP Drops: ").append(h.optInt("handsfree_drops"))
                        .append(" · Heals: HFP=").append(h.optInt("handsfree_heals"))
                        .append(" Comms=").append(h.optInt("comms_heals")).append('\n');
                hb.append("Last: ").append(h.optString("last_heal_summary", "none"));
                healthText.setText(hb.toString());
            }

            if (l != null) {
                long usedKb = l.optLong("stored_bytes", 0L) / 1024L;
                long maxKb = l.optLong("max_store_bytes", 4194304L) / 1024L;
                String lb = "Ring Buffer: " + usedKb + " / " + maxKb + " KB (" + l.optInt("stored_bundles")
                        + " bundles, " + l.optInt("unsynced_bundles") + " unsynced)\n"
                        + "Laptop mDNS: " + (l.optBoolean("laptop_nsd_discovered") ? "FOUND " : "fallback ")
                        + l.optString("laptop_target", "") + "\n"
                        + "Pull: " + l.optString("last_pull_status", "idle") + "\n"
                        + "Push: " + l.optString("last_push_status", "idle");
                logText.setText(lb);
            }

            if (o != null) {
                JSONArray pkgs = o.optJSONArray("cached_packages");
                StringBuilder pb = new StringBuilder();
                if (pkgs != null && pkgs.length() > 0) {
                    for (int i = 0; i < pkgs.length(); i++) {
                        JSONObject p = pkgs.optJSONObject(i);
                        if (p == null) continue;
                        if (pb.length() > 0) pb.append(", ");
                        pb.append(p.optString("packageName")).append(" v").append(p.optString("versionName"));
                    }
                } else {
                    pb.append("none (clean — auto-deleted on home Wi-Fi)");
                }
                String ob = "Cached APKs: " + pb + " (" + (o.optLong("cached_bytes", 0L) / 1024L) + " KB)\n"
                        + "Home Sync: " + o.optString("last_home_sync_status", "idle") + "\n"
                        + "Car Push: " + o.optString("last_car_push_status", "idle")
                        + (o.optBoolean("xposed_reboot_pending") ? "\nNote: Xposed reboot needed on next ignition." : "");
                otaText.setText(ob);
            }
        } finally {
            updatingUi = false;
        }
    }

    private LinearLayout makeBanner(String bgHex, String strokeHex) {
        LinearLayout box = new LinearLayout(this);
        box.setOrientation(LinearLayout.VERTICAL);
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(Color.parseColor(bgHex));
        bg.setCornerRadius(dp(10));
        bg.setStroke(dp(1), Color.parseColor(strokeHex));
        box.setBackground(bg);
        int p = dp(12);
        box.setPadding(p, p, p, p);
        return box;
    }

    private LinearLayout makeCard(String heading) {
        LinearLayout card = makeBanner("#161B22", "#30363D");
        TextView tv = new TextView(this);
        tv.setText(heading);
        tv.setTextColor(Color.parseColor("#58A6FF"));
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 14);
        tv.setTypeface(Typeface.DEFAULT_BOLD);
        tv.setPadding(0, 0, 0, dp(6));
        card.addView(tv);
        return card;
    }

    private TextView makeFieldLabel(String text) {
        TextView tv = new TextView(this);
        tv.setText(text);
        tv.setTextColor(Color.parseColor("#8B949E"));
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        tv.setPadding(0, dp(8), 0, 0);
        return tv;
    }

    private EditText makeInput(String hint, boolean secret) {
        EditText et = new EditText(this);
        et.setHint(hint);
        et.setHintTextColor(Color.parseColor("#6E7681"));
        et.setTextColor(Color.parseColor("#E6EDF3"));
        et.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        et.setTypeface(Typeface.MONOSPACE);
        et.setSingleLine(true);
        et.setInputType(secret
                ? (InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_VARIATION_PASSWORD)
                : (InputType.TYPE_CLASS_TEXT | InputType.TYPE_TEXT_FLAG_NO_SUGGESTIONS));
        GradientDrawable bg = new GradientDrawable();
        bg.setColor(Color.parseColor("#0D1117"));
        bg.setCornerRadius(dp(6));
        bg.setStroke(dp(1), Color.parseColor("#30363D"));
        et.setBackground(bg);
        et.setPadding(dp(10), dp(8), dp(10), dp(8));
        return et;
    }

    private Switch makeSwitch(String label, boolean checked, CompoundButton.OnCheckedChangeListener listener) {
        Switch sw = new Switch(this);
        sw.setText(label);
        sw.setTextColor(Color.parseColor("#E6EDF3"));
        sw.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        sw.setChecked(checked);
        sw.setPadding(0, dp(4), 0, dp(4));
        sw.setOnCheckedChangeListener(listener);
        return sw;
    }

    private TextView makeMonoBody() {
        TextView tv = new TextView(this);
        tv.setTextColor(Color.parseColor("#C9D1D9"));
        tv.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        tv.setTypeface(Typeface.MONOSPACE);
        tv.setPadding(0, dp(4), 0, 0);
        return tv;
    }

    private Button makeBtn(String label, String bgHex) {
        Button b = new Button(this);
        b.setText(label);
        b.setTextColor(Color.WHITE);
        b.setAllCaps(false);
        b.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        b.setGravity(Gravity.CENTER);
        GradientDrawable gd = new GradientDrawable();
        gd.setColor(Color.parseColor(bgHex));
        gd.setCornerRadius(dp(6));
        b.setBackground(gd);
        b.setPadding(dp(8), dp(10), dp(8), dp(10));
        return b;
    }

    private LinearLayout makeRow() {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        return row;
    }

    private LinearLayout.LayoutParams topLp(int topPx) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        lp.topMargin = topPx;
        return lp;
    }

    private LinearLayout.LayoutParams weightLp(float w, int l, int r) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(0, ViewGroup.LayoutParams.WRAP_CONTENT, w);
        lp.leftMargin = l;
        lp.rightMargin = r;
        return lp;
    }

    private void toast(String msg) {
        Toast.makeText(this, msg, Toast.LENGTH_SHORT).show();
    }

    private int dp(int v) {
        return Math.round(TypedValue.applyDimension(
                TypedValue.COMPLEX_UNIT_DIP, v, getResources().getDisplayMetrics()));
    }
}
