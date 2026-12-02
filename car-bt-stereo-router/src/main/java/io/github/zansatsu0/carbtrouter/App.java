package io.github.zansatsu0.carbtrouter;

import android.app.Application;
import android.os.Build;
import android.util.Log;

import org.lsposed.hiddenapibypass.HiddenApiBypass;

public class App extends Application {
    private static final String TAG = "CarBtRouter";

    @Override
    public void onCreate() {
        super.onCreate();
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.P) {
            try {
                HiddenApiBypass.addHiddenApiExemptions("");
                Log.i(TAG, "HiddenApiBypass enabled");
            } catch (Throwable t) {
                Log.e(TAG, "HiddenApiBypass failed", t);
            }
        }
    }
}
