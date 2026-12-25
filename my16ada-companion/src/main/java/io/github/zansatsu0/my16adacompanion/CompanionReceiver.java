package io.github.zansatsu0.my16adacompanion;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.util.Log;

import org.json.JSONObject;

import java.io.File;
import java.io.FileOutputStream;
import java.nio.charset.StandardCharsets;

public final class CompanionReceiver extends BroadcastReceiver {
    private static final String TAG = "MY16ADA-Rx";
    public static final String ACTION_START = "io.github.zansatsu0.my16adacompanion.ACTION_START";
    public static final String ACTION_STOP = "io.github.zansatsu0.my16adacompanion.ACTION_STOP";
    public static final String ACTION_CMD = "io.github.zansatsu0.my16adacompanion.ACTION_CMD";

    @Override
    public void onReceive(final Context context, final Intent intent) {
        if (intent == null || intent.getAction() == null) return;
        String act = intent.getAction();
        if (Intent.ACTION_BOOT_COMPLETED.equals(act)
                || Intent.ACTION_MY_PACKAGE_REPLACED.equals(act)
                || ACTION_START.equals(act)) {
            CompanionService.ensureRunning(context);
            return;
        }
        if (ACTION_STOP.equals(act)) {
            Intent si = new Intent(context, CompanionService.class);
            si.setAction(CompanionService.ACTION_STOP);
            context.stopService(si);
            return;
        }
        if (!ACTION_CMD.equals(act)) return;

        final PendingResult pending = goAsync();
        final String cmd = intent.getStringExtra("cmd") != null ? intent.getStringExtra("cmd") : "status";
        final String host = intent.getStringExtra("host");
        final int portExtra = intent.getIntExtra("port", -1);
        final Integer port = (portExtra >= 1 && portExtra <= 65535) ? Integer.valueOf(portExtra) : null;
        final boolean manual = intent.getBooleanExtra("manual", false);

        new Thread(new Runnable() {
            @Override
            public void run() {
                try {
                    CompanionService.ensureRunning(context);
                    CompanionService svc = CompanionService.getInstance();
                    int waited = 0;
                    while (svc == null && waited < 4000) {
                        Thread.sleep(150L);
                        waited += 150;
                        svc = CompanionService.getInstance();
                    }
                    JSONObject res;
                    if (svc == null) {
                        res = new JSONObject().put("ok", false).put("error", "service_not_ready");
                    } else if ("health".equalsIgnoreCase(cmd)) {
                        res = svc.getHealth().buildHealthStatusJson();
                    } else if ("set_config".equalsIgnoreCase(cmd)) {
                        JSONObject patch = new JSONObject();
                        if (intent.hasExtra("auto_log")) {
                            patch.put("auto_log_collection_enabled", intent.getBooleanExtra("auto_log", false));
                        }
                        if (intent.hasExtra("grace_sec")) {
                            patch.put("car_grace_period_sec", intent.getIntExtra("grace_sec", 30));
                        }
                        if (intent.hasExtra("prioritize_comms")) {
                            patch.put("prioritize_comms_over_logs", intent.getBooleanExtra("prioritize_comms", true));
                        }
                        res = svc.getConfig().applyConfigPatch(patch);
                    } else if ("pull".equalsIgnoreCase(cmd)) {
                        res = svc.getLogRelay().pullFromHeadUnit(host, port, "adb_cmd", manual);
                    } else if ("push".equalsIgnoreCase(cmd)) {
                        res = svc.getLogRelay().pushUnsyncedBundles(intent.getBooleanExtra("force_all", false), "adb_cmd");
                    } else if ("ota_status".equalsIgnoreCase(cmd)) {
                        res = svc.getOtaRelay().buildStatusJson();
                    } else if ("ota_sync_home".equalsIgnoreCase(cmd)) {
                        res = svc.getOtaRelay().syncWithHomeNetwork("adb_cmd");
                    } else if ("ota_push_car".equalsIgnoreCase(cmd)) {
                        res = svc.getOtaRelay().checkAndPushToCar(host, port, "adb_cmd");
                    } else if ("test_sco".equalsIgnoreCase(cmd)) {
                        res = svc.getHealth().triggerManualScoHealTest();
                    } else if ("sim_car_grace".equalsIgnoreCase(cmd)) {
                        // Diagnostic test helper: simulate car AP detection so grace-period gating can be verified live
                        svc.getHealth().onCarApDetected(svc.getActiveWifiNetwork(), -58, 433);
                        res = new JSONObject()
                                .put("ok", true)
                                .put("health", svc.getHealth().buildHealthStatusJson())
                                .put("auto_log_pull_attempt", svc.getLogRelay().pullFromHeadUnit(host, port, "sim_grace", false));
                        if (intent.getBooleanExtra("clear_after", true)) {
                            svc.getHealth().onCarApLost();
                        }
                    } else {
                        res = svc.buildCombinedStatusJson();
                    }
                    File outDir = context.getExternalFilesDir(null);
                    if (outDir == null) outDir = context.getFilesDir();
                    File outFile = new File(outDir, "last_cmd.json");
                    try (FileOutputStream fos = new FileOutputStream(outFile)) {
                        fos.write(res.toString(2).getBytes(StandardCharsets.UTF_8));
                    }
                    Log.i(TAG, "CMD=" + cmd + " saved -> " + outFile.getAbsolutePath());
                } catch (Throwable t) {
                    Log.e(TAG, "CMD=" + cmd + " error", t);
                } finally {
                    pending.finish();
                }
            }
        }).start();
    }
}
