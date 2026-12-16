// SPDX-License-Identifier: GPL-3.0-or-later
package org.cv10.mirror;

import android.Manifest;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.PackageManager;
import android.os.Build;
import android.os.Parcelable;

/** API-level guards so the app can run down to Android 11 (API 30). */
final class Compat {
    /** Display.DEFAULT_DISPLAY only became public in API 34; its value is 0 on every version. */
    static final int DEFAULT_DISPLAY = 0;
    private static final int RECEIVER_EXPORTED = 2;
    private static final int RECEIVER_NOT_EXPORTED = 4;
    /** PendingIntent.FLAG_MUTABLE, added in API 31. */
    private static final int FLAG_MUTABLE = 1 << 25;

    private Compat() {}

    static <T extends Parcelable> T parcelable(Intent intent, String name, Class<T> type) {
        if (Build.VERSION.SDK_INT >= 33) return parcelableModern(intent, name, type);
        Parcelable value = intent.getParcelableExtra(name);
        return type.isInstance(value) ? type.cast(value) : null;
    }

    private static <T extends Parcelable> T parcelableModern(Intent intent, String name, Class<T> type) {
        return intent.getParcelableExtra(name, type);
    }

    static void registerReceiver(Context context, BroadcastReceiver receiver, IntentFilter filter, boolean exported) {
        if (Build.VERSION.SDK_INT >= 33) {
            context.registerReceiver(receiver, filter, exported ? RECEIVER_EXPORTED : RECEIVER_NOT_EXPORTED);
        } else {
            context.registerReceiver(receiver, filter);
        }
    }

    static int mutableFlag() { return Build.VERSION.SDK_INT >= 31 ? FLAG_MUTABLE : 0; }

    private static boolean granted(Context context, String permission) {
        return context.checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED;
    }

    /**
     * Android 12+ uses BLUETOOTH_SCAN/CONNECT. Android 11 and below use the classic
     * BLUETOOTH/BLUETOOTH_ADMIN permissions (granted at install time) and require a
     * location permission for BLE scans.
     */
    static boolean canBleScan(Context context) {
        if (Build.VERSION.SDK_INT >= 31) {
            return granted(context, Manifest.permission.BLUETOOTH_SCAN)
                    && granted(context, Manifest.permission.BLUETOOTH_CONNECT);
        }
        return granted(context, Manifest.permission.ACCESS_FINE_LOCATION)
                || granted(context, Manifest.permission.ACCESS_COARSE_LOCATION);
    }

    static boolean canBleConnect(Context context) {
        if (Build.VERSION.SDK_INT >= 31) return granted(context, Manifest.permission.BLUETOOTH_CONNECT);
        return true; // Classic BLUETOOTH permission is granted at install time on API <= 30.
    }

    static String[] bleScanPermissions() {
        if (Build.VERSION.SDK_INT >= 31) {
            return new String[]{Manifest.permission.BLUETOOTH_SCAN, Manifest.permission.BLUETOOTH_CONNECT};
        }
        return new String[]{Manifest.permission.ACCESS_FINE_LOCATION};
    }

    static String[] bleConnectPermissions() {
        if (Build.VERSION.SDK_INT >= 31) return new String[]{Manifest.permission.BLUETOOTH_CONNECT};
        return new String[]{Manifest.permission.ACCESS_FINE_LOCATION};
    }
}
