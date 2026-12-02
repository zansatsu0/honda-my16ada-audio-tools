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
    }
}
