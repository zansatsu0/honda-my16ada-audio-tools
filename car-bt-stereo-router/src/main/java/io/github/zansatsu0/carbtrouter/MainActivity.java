package io.github.zansatsu0.carbtrouter;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.content.DialogInterface;
import android.content.Intent;
import android.content.pm.PackageManager;
import android.graphics.Color;
import android.graphics.Typeface;
import android.media.AudioAttributes;
import android.media.AudioFormat;
import android.media.AudioTrack;
import android.os.Build;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.util.TypedValue;
import android.view.Gravity;
import android.view.View;
import android.view.ViewGroup;
import android.widget.Button;
import android.widget.CheckBox;
import android.widget.CompoundButton;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.TextView;
import android.widget.Toast;

import java.util.ArrayList;
import java.util.Collections;
import java.util.Comparator;
import java.util.List;
import java.util.Set;

import rikka.shizuku.Shizuku;

public class MainActivity extends Activity implements Prefs.LogListener {

    private static final int REQ_PERMS = 1001;
    private static final int REQ_SHIZUKU = 1002;

    private final Handler mainHandler = new Handler(Looper.getMainLooper());
    private TextView statusView;
    private TextView logView;
    private Button btnServiceToggle;
    private Button btnShizuku;
    private CheckBox chkAutoCall;

    private final Shizuku.OnBinderReceivedListener binderReceivedListener = new Shizuku.OnBinderReceivedListener() {
        @Override
        public void onBinderReceived() {
            Prefs.log("Shizuku binder connected");
            mainHandler.post(new Runnable() {
                @Override
                public void run() {
                    refreshStatus();
                }
            });
        }
    };

    private final Shizuku.OnBinderDeadListener binderDeadListener = new Shizuku.OnBinderDeadListener() {
        @Override
        public void onBinderDead() {
            Prefs.log("Shizuku binder disconnected");
            mainHandler.post(new Runnable() {
                @Override
                public void run() {
                    refreshStatus();
                }
            });
        }
    };

    private final Shizuku.OnRequestPermissionResultListener shizukuPermListener =
            new Shizuku.OnRequestPermissionResultListener() {
                @Override
                public void onRequestPermissionResult(int requestCode, int grantResult) {
                    if (requestCode == REQ_SHIZUKU) {
                        boolean ok = grantResult == PackageManager.PERMISSION_GRANTED;
                        Prefs.log("Shizuku permission " + (ok ? "GRANTED" : "DENIED"));
                        refreshStatus();
                    }
                }
            };

    @Override
    protected void onCreate(Bundle savedInstanceState) {
        super.onCreate(savedInstanceState);
        buildUi();
        Prefs.addLogListener(this);

        try {
            Shizuku.addBinderReceivedListenerSticky(binderReceivedListener);
            Shizuku.addBinderDeadListener(binderDeadListener);
            Shizuku.addRequestPermissionResultListener(shizukuPermListener);
        } catch (Throwable ignored) {
        }

        requestMissingPermissions();
        refreshStatus();
    }

    @Override
    protected void onResume() {
        super.onResume();
        refreshStatus();
    }

    @Override
    protected void onDestroy() {
        Prefs.removeLogListener(this);
        try {
            Shizuku.removeBinderReceivedListener(binderReceivedListener);
            Shizuku.removeBinderDeadListener(binderDeadListener);
            Shizuku.removeRequestPermissionResultListener(shizukuPermListener);
        } catch (Throwable ignored) {
        }
        super.onDestroy();
    }

    @Override
    public void onLogUpdated() {
        mainHandler.post(new Runnable() {
            @Override
            public void run() {
                if (logView != null) {
                    logView.setText(Prefs.getLogText());
                }
            }
        });
    }

    private void buildUi() {
        int pad = dp(14);
        LinearLayout root = new LinearLayout(this);
        root.setOrientation(LinearLayout.VERTICAL);
        root.setBackgroundColor(Color.parseColor("#0D1117"));
        root.setPadding(pad, dp(28), pad, pad);

        TextView title = new TextView(this);
        title.setText("Car BT Stereo Router");
        title.setTextColor(Color.WHITE);
        title.setTextSize(TypedValue.COMPLEX_UNIT_SP, 21);
        title.setTypeface(Typeface.DEFAULT_BOLD);
        root.addView(title);

        TextView sub = new TextView(this);
        sub.setText("Forces Gemini audio to stereo A2DP (all speakers, 0–40 vol) by blocking car HFP except during real phone calls.");
        sub.setTextColor(Color.parseColor("#8B949E"));
        sub.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        root.addView(sub);

        statusView = new TextView(this);
        statusView.setTextColor(Color.parseColor("#C9D1D9"));
        statusView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        statusView.setTypeface(Typeface.MONOSPACE);
        statusView.setBackgroundColor(Color.parseColor("#161B22"));
        statusView.setPadding(dp(10), dp(10), dp(10), dp(10));
        LinearLayout.LayoutParams stLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        stLp.topMargin = dp(10);
        stLp.bottomMargin = dp(10);
        root.addView(statusView, stLp);

        // Row 1: Select Car Device + Shizuku
        LinearLayout row1 = makeRow();
        Button btnPickCar = makeButton("Select Car BT Device", "#1F6FEB");
        btnPickCar.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                showCarDevicePicker();
            }
        });
        row1.addView(btnPickCar, weightLp(1f, 0, dp(5)));

        btnShizuku = makeButton("Shizuku Permission", "#8957E5");
        btnShizuku.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                handleShizukuClick();
            }
        });
        row1.addView(btnShizuku, weightLp(1f, dp(5), 0));
        root.addView(row1);

        // Auto-start service toggle button
        btnServiceToggle = makeButton("Start Auto Stereo Router Service", "#238636");
        btnServiceToggle.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                toggleRouterService();
            }
        });
        LinearLayout.LayoutParams svcLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        svcLp.topMargin = dp(8);
        root.addView(btnServiceToggle, svcLp);

        // Auto-call restore checkbox
        chkAutoCall = new CheckBox(this);
        chkAutoCall.setText("Auto-reconnect Car HFP during incoming/outgoing phone calls");
        chkAutoCall.setTextColor(Color.parseColor("#E6EDF3"));
        chkAutoCall.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        chkAutoCall.setChecked(Prefs.isAutoCallRestore(this));
        chkAutoCall.setOnCheckedChangeListener(new CompoundButton.OnCheckedChangeListener() {
            @Override
            public void onCheckedChanged(CompoundButton buttonView, boolean isChecked) {
                Prefs.setAutoCallRestore(MainActivity.this, isChecked);
                Prefs.log("Auto-reconnect HFP for calls: " + (isChecked ? "ON" : "OFF"));
            }
        });
        LinearLayout.LayoutParams chkLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        chkLp.topMargin = dp(6);
        chkLp.bottomMargin = dp(6);
        root.addView(chkAutoCall, chkLp);

        // Row 2: Force Stereo Now + Restore Calls Now
        LinearLayout row2 = makeRow();
        Button btnForceStereo = makeButton("Force Stereo Now\n(Drop HFP)", "#2EA043");
        btnForceStereo.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                sendServiceAction(CarBtRouterService.ACTION_FORCE_STEREO);
            }
        });
        row2.addView(btnForceStereo, weightLp(1f, 0, dp(5)));

        Button btnRestoreHfp = makeButton("Restore Car Calls\n(Enable HFP)", "#9E6A03");
        btnRestoreHfp.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                sendServiceAction(CarBtRouterService.ACTION_RESTORE_HFP);
            }
        });
        row2.addView(btnRestoreHfp, weightLp(1f, dp(5), 0));
        root.addView(row2);

        // Row 3: Stereo Test Tone + BT Settings
        LinearLayout row3 = makeRow();
        LinearLayout.LayoutParams r3Lp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT);
        r3Lp.topMargin = dp(8);
        r3Lp.bottomMargin = dp(10);

        Button btnTestTone = makeButton("Test Stereo A2DP Chime", "#30363D");
        btnTestTone.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                playStereoTestChime();
            }
        });
        row3.addView(btnTestTone, weightLp(1f, 0, dp(5)));

        Button btnBtSettings = makeButton("Open BT Settings", "#30363D");
        btnBtSettings.setOnClickListener(new View.OnClickListener() {
            @Override
            public void onClick(View v) {
                startActivity(new Intent(Settings.ACTION_BLUETOOTH_SETTINGS));
            }
        });
        row3.addView(btnBtSettings, weightLp(1f, dp(5), 0));
        root.addView(row3, r3Lp);

        // Log panel
        TextView logHeader = new TextView(this);
        logHeader.setText("Live Routing Log");
        logHeader.setTextColor(Color.parseColor("#8B949E"));
        logHeader.setTextSize(TypedValue.COMPLEX_UNIT_SP, 12);
        root.addView(logHeader);

        ScrollView scroll = new ScrollView(this);
        scroll.setBackgroundColor(Color.parseColor("#161B22"));
        logView = new TextView(this);
        logView.setTextColor(Color.parseColor("#C9D1D9"));
        logView.setTextSize(TypedValue.COMPLEX_UNIT_SP, 11);
        logView.setTypeface(Typeface.MONOSPACE);
        logView.setPadding(dp(8), dp(8), dp(8), dp(8));
        logView.setText(Prefs.getLogText());
        scroll.addView(logView);

        LinearLayout.LayoutParams scLp = new LinearLayout.LayoutParams(
                ViewGroup.LayoutParams.MATCH_PARENT, 0, 1f);
        scLp.topMargin = dp(4);
        root.addView(scroll, scLp);

        setContentView(root);
    }

    private void refreshStatus() {
        String carName = Prefs.getCarName(this);
        String carMac = Prefs.getCarMac(this);
        String carStr = carMac.isEmpty() ? "(not selected — tap Select Car BT Device)" : (carName + " [" + carMac + "]");
        boolean svcRunning = CarBtRouterService.isRunning();
        boolean shizukuReady = ShizukuBluetoothController.isShizukuReady();

        StringBuilder sb = new StringBuilder();
        sb.append("Car Head Unit: ").append(carStr).append("\n");
        sb.append("Router Service: ").append(svcRunning ? "RUNNING (Foreground)" : "STOPPED").append("\n");
        sb.append("Shizuku Engine: ").append(ShizukuBluetoothController.getShizukuStatusText());

        statusView.setText(sb.toString());
        btnServiceToggle.setText(svcRunning ? "Stop Auto Stereo Router Service" : "Start Auto Stereo Router Service");
        btnServiceToggle.setBackgroundColor(Color.parseColor(svcRunning ? "#DA3633" : "#238636"));
        btnShizuku.setText(shizukuReady ? "Shizuku: Granted" : "Setup / Grant Shizuku");
        logView.setText(Prefs.getLogText());
    }

    private void requestMissingPermissions() {
        List<String> needed = new ArrayList<String>();
        if (checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) != PackageManager.PERMISSION_GRANTED) {
            needed.add(Manifest.permission.BLUETOOTH_CONNECT);
        }
        if (checkSelfPermission(Manifest.permission.READ_PHONE_STATE) != PackageManager.PERMISSION_GRANTED) {
            needed.add(Manifest.permission.READ_PHONE_STATE);
        }
        if (Build.VERSION.SDK_INT >= 33
                && checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED) {
            needed.add(Manifest.permission.POST_NOTIFICATIONS);
        }
        if (!needed.isEmpty()) {
            requestPermissions(needed.toArray(new String[0]), REQ_PERMS);
        }
    }

    @Override
    public void onRequestPermissionsResult(int requestCode, String[] permissions, int[] grantResults) {
        super.onRequestPermissionsResult(requestCode, permissions, grantResults);
        refreshStatus();
    }

    private void handleShizukuClick() {
        if (!ShizukuBluetoothController.isShizukuRunning()) {
            new AlertDialog.Builder(this)
                    .setTitle("Shizuku Setup (No Root Needed)")
                    .setMessage("To automatically disconnect Car HFP (Phone Calls) while keeping A2DP Stereo on Android 13:\n\n"
                            + "1. Install Shizuku from Play Store or GitHub.\n"
                            + "2. Open Shizuku -> Start via Wireless Debugging.\n"
                            + "3. Return here and tap 'Setup / Grant Shizuku'.\n\n"
                            + "Without Shizuku, use 'Open BT Settings' and toggle 'Phone calls' OFF on HandsFreeLink manually.")
                    .setPositiveButton("OK", null)
                    .show();
            return;
        }
        if (ShizukuBluetoothController.isShizukuReady()) {
            Toast.makeText(this, "Shizuku permission already granted!", Toast.LENGTH_SHORT).show();
            return;
        }
        try {
            Shizuku.requestPermission(REQ_SHIZUKU);
        } catch (Throwable t) {
            Toast.makeText(this, "Shizuku error: " + t.getMessage(), Toast.LENGTH_LONG).show();
        }
    }

    private void showCarDevicePicker() {
        if (checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) != PackageManager.PERMISSION_GRANTED) {
            requestMissingPermissions();
            return;
        }
        BluetoothAdapter adapter = BluetoothAdapter.getDefaultAdapter();
        if (adapter == null) {
            Toast.makeText(this, "Bluetooth adapter not found", Toast.LENGTH_SHORT).show();
            return;
        }
        Set<BluetoothDevice> bonded = adapter.getBondedDevices();
        if (bonded == null || bonded.isEmpty()) {
            Toast.makeText(this, "No paired Bluetooth devices found", Toast.LENGTH_SHORT).show();
            return;
        }

        final List<BluetoothDevice> list = new ArrayList<BluetoothDevice>(bonded);
        Collections.sort(list, new Comparator<BluetoothDevice>() {
            @Override
            public int compare(BluetoothDevice a, BluetoothDevice b) {
                int sa = carScore(a);
                int sb = carScore(b);
                if (sa != sb) return sb - sa;
                return safeDevName(a).compareToIgnoreCase(safeDevName(b));
            }
        });

        String[] labels = new String[list.size()];
        for (int i = 0; i < list.size(); i++) {
            BluetoothDevice d = list.get(i);
            labels[i] = safeDevName(d) + "\n" + d.getAddress();
        }

        new AlertDialog.Builder(this)
                .setTitle("Select Your Car Head Unit")
                .setItems(labels, new DialogInterface.OnClickListener() {
                    @Override
                    public void onClick(DialogInterface dialog, int which) {
                        BluetoothDevice chosen = list.get(which);
                        String name = safeDevName(chosen);
                        Prefs.setCarDevice(MainActivity.this, chosen.getAddress(), name);
                        Prefs.log("Selected car head unit: " + name + " (" + chosen.getAddress() + ")");
                        refreshStatus();
                    }
                })
                .setNegativeButton("Cancel", null)
                .show();
    }

    private int carScore(BluetoothDevice d) {
        String n = safeDevName(d).toLowerCase();
        if (n.contains("handsfree") || n.contains("honda") || n.contains("my16") || n.contains("car")) {
            return 2;
        }
        return 0;
    }

    private String safeDevName(BluetoothDevice d) {
        try {
            String n = d.getName();
            return (n != null && !n.isEmpty()) ? n : d.getAddress();
        } catch (SecurityException se) {
            return d.getAddress();
        }
    }

    private void toggleRouterService() {
        if (CarBtRouterService.isRunning()) {
            sendServiceAction(CarBtRouterService.ACTION_STOP);
        } else {
            if (Prefs.getCarMac(this).isEmpty()) {
                Toast.makeText(this, "Select your car head unit first", Toast.LENGTH_SHORT).show();
                showCarDevicePicker();
                return;
            }
            sendServiceAction(CarBtRouterService.ACTION_START);
        }
        mainHandler.postDelayed(new Runnable() {
            @Override
            public void run() {
                refreshStatus();
            }
        }, 300);
    }

    private void sendServiceAction(String action) {
        Intent i = new Intent(this, CarBtRouterService.class);
        i.setAction(action);
        if (CarBtRouterService.ACTION_STOP.equals(action)) {
            startService(i);
        } else {
            startForegroundService(i);
        }
    }

    private void playStereoTestChime() {
        Prefs.log("Playing 1s Stereo A2DP test chime (USAGE_MEDIA: L=440Hz, R=554Hz)");
        new Thread(new Runnable() {
            @Override
            public void run() {
                int sr = 44100;
                int frames = sr; // 1 second
                short[] pcm = new short[frames * 2];
                for (int i = 0; i < frames; i++) {
                    double env = Math.min(1.0, Math.min(i / 2000.0, (frames - i) / 4000.0));
                    double l = Math.sin(2.0 * Math.PI * 440.0 * i / sr) * 0.35 * env;
                    double r = Math.sin(2.0 * Math.PI * 554.37 * i / sr) * 0.35 * env;
                    pcm[i * 2] = (short) (l * 32767.0);
                    pcm[i * 2 + 1] = (short) (r * 32767.0);
                }
                AudioTrack track = new AudioTrack.Builder()
                        .setAudioAttributes(new AudioAttributes.Builder()
                                .setUsage(AudioAttributes.USAGE_MEDIA)
                                .setContentType(AudioAttributes.CONTENT_TYPE_MUSIC)
                                .build())
                        .setAudioFormat(new AudioFormat.Builder()
                                .setEncoding(AudioFormat.ENCODING_PCM_16BIT)
                                .setSampleRate(sr)
                                .setChannelMask(AudioFormat.CHANNEL_OUT_STEREO)
                                .build())
                        .setBufferSizeInBytes(pcm.length * 2)
                        .setTransferMode(AudioTrack.MODE_STATIC)
                        .build();
                try {
                    track.write(pcm, 0, pcm.length);
                    track.play();
                    Thread.sleep(1100);
                } catch (Throwable ignored) {
                } finally {
                    try {
                        track.stop();
                        track.release();
                    } catch (Throwable ignored) {
                    }
                }
            }
        }).start();
    }

    private LinearLayout makeRow() {
        LinearLayout row = new LinearLayout(this);
        row.setOrientation(LinearLayout.HORIZONTAL);
        return row;
    }

    private Button makeButton(String label, String bgHex) {
        Button b = new Button(this);
        b.setText(label);
        b.setTextColor(Color.WHITE);
        b.setBackgroundColor(Color.parseColor(bgHex));
        b.setAllCaps(false);
        b.setTextSize(TypedValue.COMPLEX_UNIT_SP, 13);
        b.setGravity(Gravity.CENTER);
        b.setPadding(dp(8), dp(12), dp(8), dp(12));
        return b;
    }

    private LinearLayout.LayoutParams weightLp(float w, int left, int right) {
        LinearLayout.LayoutParams lp = new LinearLayout.LayoutParams(
                0, ViewGroup.LayoutParams.WRAP_CONTENT, w);
        lp.leftMargin = left;
        lp.rightMargin = right;
        return lp;
    }

    private int dp(int v) {
        return Math.round(TypedValue.applyDimension(
                TypedValue.COMPLEX_UNIT_DIP, v, getResources().getDisplayMetrics()));
    }
}
