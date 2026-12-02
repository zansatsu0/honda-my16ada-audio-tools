package io.github.zansatsu0.carbtrouter;

import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.BluetoothHeadset;
import android.bluetooth.BluetoothProfile;
import android.content.AttributionSource;
import android.content.Context;
import android.content.pm.PackageManager;
import android.os.Build;
import android.os.IBinder;
import android.os.IInterface;
import android.util.Log;

import java.lang.reflect.Field;
import java.lang.reflect.Method;

import rikka.shizuku.Shizuku;
import rikka.shizuku.ShizukuBinderWrapper;

/**
 * Controls HFP (Phone Calls) vs A2DP (Stereo Media) Bluetooth profile connection policy
 * on Android 12/13/14+ using Shizuku (BLUETOOTH_PRIVILEGED via shell UID 2000).
 */
public final class ShizukuBluetoothController {
    private static final String TAG = "CarBtRouter";

    // android.bluetooth.BluetoothProfile constants (@SystemApi)
    public static final int CONNECTION_POLICY_FORBIDDEN = 0;
    public static final int CONNECTION_POLICY_ALLOWED = 100;

    private ShizukuBluetoothController() {}

    public static boolean isShizukuReady() {
        try {
            if (!Shizuku.pingBinder()) return false;
            if (Shizuku.isPreV11()) return false;
            return Shizuku.checkSelfPermission() == PackageManager.PERMISSION_GRANTED;
        } catch (Throwable t) {
            return false;
        }
    }

    public static boolean isShizukuRunning() {
        try {
            return Shizuku.pingBinder();
        } catch (Throwable t) {
            return false;
        }
    }

    public static String getShizukuStatusText() {
        try {
            if (!Shizuku.pingBinder()) {
                return "NOT RUNNING (Install & start Shizuku via Wireless Debugging for auto HFP control)";
            }
            if (Shizuku.checkSelfPermission() != PackageManager.PERMISSION_GRANTED) {
                return "RUNNING (UID " + Shizuku.getUid() + ") — Permission NOT granted yet";
            }
            return "READY (UID " + Shizuku.getUid() + " — Auto HFP/A2DP Control Active)";
        } catch (Throwable t) {
            return "Unavailable: " + t.getMessage();
        }
    }

    /**
     * Wraps a BluetoothHeadset proxy's underlying IBluetoothHeadset binder with ShizukuBinderWrapper
     * and sets its AttributionSource to Shizuku's UID (2000 = com.android.shell) so BLUETOOTH_PRIVILEGED
     * calls succeed on Android 12/13/14+.
     */
    private static boolean patchProxyForShizuku(BluetoothHeadset proxy) throws Exception {
        if (proxy == null) return false;
        int shizukuUid = Shizuku.getUid();
        String shizukuPkg = (shizukuUid == 0) ? "android" : "com.android.shell";

        // 1. Replace mAttributionSource (Android 12+)
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            AttributionSource shellAttr = new AttributionSource.Builder(shizukuUid)
                    .setPackageName(shizukuPkg)
                    .build();
            Field attrField = findField(proxy.getClass(), "mAttributionSource");
            if (attrField != null) {
                attrField.setAccessible(true);
                attrField.set(proxy, shellAttr);
            }
        }

        // 2. Obtain current IBluetoothHeadset service (handles both Android 12-13 mProfileConnector & Android 14+ mService)
        Method getService = findMethod(proxy.getClass(), "getService");
        Object rawService = null;
        if (getService != null) {
            getService.setAccessible(true);
            rawService = getService.invoke(proxy);
        }
        if (rawService == null) {
            Field f = findField(proxy.getClass(), "mService");
            if (f != null) {
                f.setAccessible(true);
                rawService = f.get(proxy);
            }
        }
        if (!(rawService instanceof IInterface)) {
            throw new IllegalStateException("IBluetoothHeadset service is null (wait for profile proxy connection)");
        }

        IBinder rawBinder = ((IInterface) rawService).asBinder();
        if (!(rawBinder instanceof ShizukuBinderWrapper)) {
            IBinder wrappedBinder = new ShizukuBinderWrapper(rawBinder);
            Class<?> stubCls = Class.forName("android.bluetooth.IBluetoothHeadset$Stub");
            Method asInterface = stubCls.getDeclaredMethod("asInterface", IBinder.class);
            Object wrappedService = asInterface.invoke(null, wrappedBinder);

            // Write back into mService or mProfileConnector.mService
            boolean patched = false;
            Field directField = findField(proxy.getClass(), "mService");
            if (directField != null) {
                directField.setAccessible(true);
                directField.set(proxy, wrappedService);
                patched = true;
            }
            Field connField = findField(proxy.getClass(), "mProfileConnector");
            if (connField != null) {
                connField.setAccessible(true);
                Object connector = connField.get(proxy);
                if (connector != null) {
                    Field connSvc = findField(connector.getClass(), "mService");
                    if (connSvc != null) {
                        connSvc.setAccessible(true);
                        connSvc.set(connector, wrappedService);
                        patched = true;
                    }
                }
            }
            if (!patched) {
                throw new IllegalStateException("Could not locate mService field on BluetoothHeadset");
            }
        }
        return true;
    }

    /**
     * Enables or disables HFP (Phone Calls) for a specific car BluetoothDevice while keeping A2DP Stereo intact.
     * disableHfp=true -> CONNECTION_POLICY_FORBIDDEN (0) + disconnect(device) -> forces Gemini to A2DP Stereo!
     * disableHfp=false -> CONNECTION_POLICY_ALLOWED (100) + connect(device) -> restores hands-free calling!
     */
    public static boolean setHfpDisabled(BluetoothHeadset proxy, BluetoothDevice device, boolean disableHfp) {
        if (proxy == null || device == null) {
            Prefs.log("HFP control skipped: proxy or device null");
            return false;
        }
        if (!isShizukuReady()) {
            Prefs.log("Shizuku not ready — cannot change HFP profile automatically");
            return false;
        }
        try {
            patchProxyForShizuku(proxy);
            int policy = disableHfp ? CONNECTION_POLICY_FORBIDDEN : CONNECTION_POLICY_ALLOWED;

            boolean policyOk = false;
            Method setPolicy = findMethod(proxy.getClass(), "setConnectionPolicy", BluetoothDevice.class, int.class);
            if (setPolicy != null) {
                setPolicy.setAccessible(true);
                Object res = setPolicy.invoke(proxy, device, policy);
                policyOk = Boolean.TRUE.equals(res);
                Prefs.log("HFP setConnectionPolicy(" + device.getAddress() + ", "
                        + (disableHfp ? "FORBIDDEN/0" : "ALLOWED/100") + ") -> " + policyOk);
            }

            // Also explicitly call disconnect/connect for immediate effect
            Method actionMethod = findMethod(proxy.getClass(), disableHfp ? "disconnect" : "connect", BluetoothDevice.class);
            if (actionMethod != null) {
                actionMethod.setAccessible(true);
                Object res = actionMethod.invoke(proxy, device);
                boolean actOk = Boolean.TRUE.equals(res);
                Prefs.log("HFP " + (disableHfp ? "disconnect" : "connect") + "(" + device.getAddress() + ") -> " + actOk);
                return policyOk || actOk;
            }
            return policyOk;
        } catch (Throwable t) {
            Throwable cause = t.getCause() != null ? t.getCause() : t;
            Log.e(TAG, "setHfpDisabled failed", cause);
            Prefs.log("HFP control error: " + cause.getClass().getSimpleName() + ": " + cause.getMessage());
            return false;
        }
    }

    /**
     * Ensures A2DP (Stereo Media) is connected to the car head unit.
     */
    public static void ensureA2dpConnected(Context ctx, final BluetoothDevice device) {
        if (device == null || !isShizukuReady()) return;
        try {
            final BluetoothAdapter adapter = BluetoothAdapter.getDefaultAdapter();
            if (adapter == null) return;
            adapter.getProfileProxy(ctx.getApplicationContext(), new BluetoothProfile.ServiceListener() {
                @Override
                public void onServiceConnected(int profile, BluetoothProfile proxy) {
                    try {
                        int state = proxy.getConnectionState(device);
                        if (state != BluetoothProfile.STATE_CONNECTED && state != BluetoothProfile.STATE_CONNECTING) {
                            patchGenericProfileForShizuku(proxy, "android.bluetooth.IBluetoothA2dp$Stub");
                            Method connect = findMethod(proxy.getClass(), "connect", BluetoothDevice.class);
                            if (connect != null) {
                                connect.setAccessible(true);
                                Object ok = connect.invoke(proxy, device);
                                Prefs.log("A2DP ensureConnected(" + device.getAddress() + ") -> " + ok);
                            }
                        }
                    } catch (Throwable t) {
                        Log.w(TAG, "ensureA2dpConnected skipped: " + t.getMessage());
                    } finally {
                        adapter.closeProfileProxy(profile, proxy);
                    }
                }

                @Override
                public void onServiceDisconnected(int profile) {}
            }, BluetoothProfile.A2DP);
        } catch (Throwable ignored) {
        }
    }

    private static void patchGenericProfileForShizuku(Object proxy, String stubClassName) throws Exception {
        int shizukuUid = Shizuku.getUid();
        String shizukuPkg = (shizukuUid == 0) ? "android" : "com.android.shell";
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            AttributionSource shellAttr = new AttributionSource.Builder(shizukuUid)
                    .setPackageName(shizukuPkg)
                    .build();
            Field attrField = findField(proxy.getClass(), "mAttributionSource");
            if (attrField != null) {
                attrField.setAccessible(true);
                attrField.set(proxy, shellAttr);
            }
        }
        Method getService = findMethod(proxy.getClass(), "getService");
        Object rawService = getService != null ? getService.invoke(proxy) : null;
        if (rawService instanceof IInterface) {
            IBinder rawBinder = ((IInterface) rawService).asBinder();
            if (!(rawBinder instanceof ShizukuBinderWrapper)) {
                IBinder wrapped = new ShizukuBinderWrapper(rawBinder);
                Class<?> stubCls = Class.forName(stubClassName);
                Object wrappedSvc = stubCls.getDeclaredMethod("asInterface", IBinder.class).invoke(null, wrapped);
                Field directField = findField(proxy.getClass(), "mService");
                if (directField != null) {
                    directField.setAccessible(true);
                    directField.set(proxy, wrappedSvc);
                }
                Field connField = findField(proxy.getClass(), "mProfileConnector");
                if (connField != null) {
                    connField.setAccessible(true);
                    Object conn = connField.get(proxy);
                    if (conn != null) {
                        Field connSvc = findField(conn.getClass(), "mService");
                        if (connSvc != null) {
                            connSvc.setAccessible(true);
                            connSvc.set(conn, wrappedSvc);
                        }
                    }
                }
            }
        }
    }

    private static Field findField(Class<?> cls, String name) {
        Class<?> c = cls;
        while (c != null) {
            try {
                return c.getDeclaredField(name);
            } catch (NoSuchFieldException ignored) {
                c = c.getSuperclass();
            }
        }
        return null;
    }

    private static Method findMethod(Class<?> cls, String name, Class<?>... params) {
        Class<?> c = cls;
        while (c != null) {
            try {
                return c.getDeclaredMethod(name, params);
            } catch (NoSuchMethodException ignored) {
                c = c.getSuperclass();
            }
        }
        return null;
    }
}
