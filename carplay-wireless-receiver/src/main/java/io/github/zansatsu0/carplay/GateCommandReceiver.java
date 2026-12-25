package io.github.zansatsu0.carplay;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.util.Log;

/**
 * Exported receiver allowing workstation ADB (`am broadcast --user 0`) to trigger
 * Phase 1 hardware gate probes cleanly on Android 4.2.2 without UI automation.
 */
public class GateCommandReceiver extends BroadcastReceiver {

    @Override
    public void onReceive(Context context, Intent intent) {
        if (intent == null || intent.getAction() == null) return;
        String act = intent.getAction();
        Log.i(CarPlayGateService.TAG, "GateCommandReceiver received: " + act);
        Intent svc = new Intent(context, CarPlayGateService.class);
        svc.setAction(act);
        if (intent.getExtras() != null) {
            svc.putExtras(intent.getExtras());
        }
        context.startService(svc);
    }
}
