package io.github.zansatsu0.headunitdiag;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.util.Log;

/**
 * Zero-touch boot, LP0 sleep/wake, and headless probe receiver for {@link WaaFlightRecorderService}.
 *
 * Triggerable headlessly via:
 *   {@code adb shell am broadcast -a io.github.zansatsu0.headunitdiag.ACTION_RUN_PROBE}
 */
public final class DiagBootReceiver extends BroadcastReceiver {

    @Override
    public void onReceive(Context context, Intent intent) {
        if (context == null || intent == null || intent.getAction() == null) return;
        String act = intent.getAction();
        Log.i(DiagContract.LOG_TAG, "DiagBootReceiver received: " + act);

        Intent svc = new Intent(context, WaaFlightRecorderService.class);
        svc.putExtra("trigger_action", act);
        if (intent.hasExtra(DiagContract.EXTRA_PROBE_REASON)) {
            svc.putExtra(DiagContract.EXTRA_PROBE_REASON,
                    intent.getStringExtra(DiagContract.EXTRA_PROBE_REASON));
        }
        if (intent.hasExtra(DiagContract.EXTRA_ALLOW_MIC_ROUNDTRIP)) {
            svc.putExtra(DiagContract.EXTRA_ALLOW_MIC_ROUNDTRIP,
                    intent.getBooleanExtra(DiagContract.EXTRA_ALLOW_MIC_ROUNDTRIP, true));
        }
        WaaFlightRecorderService.startCompat(context, svc);
    }
}
