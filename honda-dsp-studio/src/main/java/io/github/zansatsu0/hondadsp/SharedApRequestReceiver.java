package io.github.zansatsu0.hondadsp;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;

/**
 * Signature-protected entry point allowing sibling head-unit apps (e.g. io.github.zansatsu0.carplay)
 * to query or request the unified 5 GHz ap0 managed by HeadUnit5gApManager + waa_ap0_ctl.
 */
public class SharedApRequestReceiver extends BroadcastReceiver {
    @Override
    public void onReceive(Context context, Intent intent) {
        if (intent == null || !DspContract.ACTION_WAA_QUERY_AP.equals(intent.getAction())) {
            return;
        }
        Intent svc = new Intent(context, WirelessAaService.class);
        svc.setAction(WirelessAaService.ACTION_SHARED_AP_QUERY);
        svc.putExtra(DspContract.EXTRA_WAA_ENSURE_AP,
                intent.getBooleanExtra(DspContract.EXTRA_WAA_ENSURE_AP, false));
        context.startService(svc);
    }
}
