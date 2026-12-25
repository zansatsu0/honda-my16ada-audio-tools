package io.github.zansatsu0.hondadsp;

import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.SharedPreferences;

public class BootReceiver extends BroadcastReceiver {
    @Override
    public void onReceive(Context context, Intent intent) {
        SharedPreferences sp = context.getSharedPreferences("dsp_overlay_prefs", Context.MODE_PRIVATE);
        if (sp.getBoolean("auto_overlay", true)) {
            context.startService(new Intent(context, DspOverlayService.class));
        }
        SharedPreferences waa = context.getSharedPreferences(DspContract.PREF_WAA, Context.MODE_PRIVATE);
        if (waa.getBoolean(DspContract.PREF_WAA_HU_AP_MODE, true)) {
            Intent wi = new Intent(context, WirelessAaService.class);
            wi.setAction(WirelessAaService.ACTION_SYNC_CONFIG);
            context.startService(wi);
        }
    }
}
