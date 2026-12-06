// SPDX-License-Identifier: GPL-3.0-or-later
package org.cv10.mirror;

import android.Manifest;
import android.app.Notification;
import android.app.PendingIntent;
import android.app.Service;
import android.bluetooth.BluetoothGatt;
import android.bluetooth.BluetoothGattCharacteristic;
import android.bluetooth.BluetoothGattDescriptor;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.pm.PackageManager;
import android.content.pm.ServiceInfo;
import android.media.projection.MediaProjectionConfig;
import android.media.projection.MediaProjectionManager;
import android.os.Build;
import android.os.Parcelable;
import android.view.Display;
import android.view.Surface;
import android.view.View;
import android.view.WindowInsets;

import java.lang.reflect.Method;

/**
 * Backward-compatible helpers. The app targets Android 14 APIs at build time but
 * must stay installable and functional on Android 11 (API 30).
 */
final class ApiCompat {
    static final int ANDROID_11 = Build.VERSION_CODES.R;              // 30
    static final int ANDROID_12 = Build.VERSION_CODES.S;              // 31
    static final int ANDROID_13 = Build.VERSION_CODES.TIRAMISU;       // 33
    static final int ANDROID_14 = Build.VERSION_CODES.UPSIDE_DOWN_CAKE; // 34

    private ApiCompat() {}

    static boolean atLeast(int api) { return Build.VERSION.SDK_INT >= api; }

    /** Intent#getParcelableExtra(name, Class) was added in API 33. */
    @SuppressWarnings("deprecation")
    static <T extends Parcelable> T parcelable(Intent intent, String name, Class<T> type) {
        if (Build.VERSION.SDK_INT >= ANDROID_13) return intent.getParcelableExtra(name, type);
        return type.cast(intent.getParcelableExtra(name));
    }

    /** Context#registerReceiver(receiver, filter, flags) was added in API 33. */
    static void registerReceiver(Context context, BroadcastReceiver receiver, IntentFilter filter, boolean exported) {
        if (Build.VERSION.SDK_INT >= ANDROID_13) {
            context.registerReceiver(receiver, filter,
                    exported ? Context.RECEIVER_EXPORTED : Context.RECEIVER_NOT_EXPORTED);
        } else {
            context.registerReceiver(receiver, filter);
        }
    }

    /** MediaProjectionConfig was added in API 34. */
    static Intent screenCaptureIntent(MediaProjectionManager manager) {
        if (Build.VERSION.SDK_INT >= ANDROID_14) {
            return manager.createScreenCaptureIntent(MediaProjectionConfig.createConfigForDefaultDisplay());
        }
        return manager.createScreenCaptureIntent();
    }

    /** Display#getDeviceProductInfo was added in API 31; read it reflectively. */
    static String productInfoName(Display display) {
        if (Build.VERSION.SDK_INT < ANDROID_12) return null;
        try {
            Method getInfo = display.getClass().getMethod("getDeviceProductInfo");
            Object info = getInfo.invoke(display);
            if (info == null) return null;
            Object name = info.getClass().getMethod("getName").invoke(info);
            return name instanceof String ? (String) name : null;
        } catch (ReflectiveOperationException | RuntimeException ignored) {
            return null;
        }
    }

    /**
     * Surface#setFrameRate was added in API 30 and the three-argument overload in API 31.
     * On Android 10 (API 29) the method does not exist at all, so call reflectively and
     * no-op when unavailable. Mirroring still works; only frame-rate voting is skipped.
     */
    static void setFrameRate(Surface surface, float rate) {
        if (Build.VERSION.SDK_INT >= ANDROID_12) {
            surface.setFrameRate(rate, Surface.FRAME_RATE_COMPATIBILITY_FIXED_SOURCE,
                    Surface.CHANGE_FRAME_RATE_ALWAYS);
            return;
        }
        if (Build.VERSION.SDK_INT >= ANDROID_11) {
            // API 30 two-argument overload is safe to call directly here.
            surface.setFrameRate(rate, Surface.FRAME_RATE_COMPATIBILITY_FIXED_SOURCE);
            return;
        }
        // API 29 and below: method absent. Try reflectively, ignore if not present.
        try {
            Method m = Surface.class.getMethod("setFrameRate", float.class, int.class);
            m.invoke(surface, rate, Surface.FRAME_RATE_COMPATIBILITY_FIXED_SOURCE);
        } catch (ReflectiveOperationException | RuntimeException ignored) {
            // No frame-rate voting on Android 10; safe to continue.
        }
    }

    /** PendingIntent.FLAG_MUTABLE was added in API 31. */
    static int pendingIntentFlags(int base) {
        return Build.VERSION.SDK_INT >= ANDROID_12 ? base | PendingIntent.FLAG_MUTABLE : base;
    }

    /** BluetoothStatusCodes.SUCCESS (API 31) is numerically 0. */
    private static final int GATT_SUCCESS = 0;

    /** The byte[] overloads of GATT writes were added in API 33. */
    static boolean writeDescriptor(BluetoothGatt gatt, BluetoothGattDescriptor descriptor, byte[] value) {
        if (Build.VERSION.SDK_INT >= ANDROID_13) return gatt.writeDescriptor(descriptor, value) == GATT_SUCCESS;
        descriptor.setValue(value);
        return gatt.writeDescriptor(descriptor);
    }

    static boolean writeCharacteristic(BluetoothGatt gatt, BluetoothGattCharacteristic characteristic,
                                       byte[] value, int writeType) {
        if (Build.VERSION.SDK_INT >= ANDROID_13)
            return gatt.writeCharacteristic(characteristic, value, writeType) == GATT_SUCCESS;
        characteristic.setValue(value);
        characteristic.setWriteType(writeType);
        return gatt.writeCharacteristic(characteristic);
    }

    /**
     * Read system-bar insets in a version-safe way. WindowInsets.Type / getInsets(int)
     * were added in API 30; Android 10 must use the deprecated getSystemWindowInset* methods.
     * Returns {left, top, right, bottom}.
     */
    static int[] systemBarInsets(WindowInsets insets) {
        if (Build.VERSION.SDK_INT >= ANDROID_11) {
            android.graphics.Insets bars = insets.getInsets(WindowInsets.Type.systemBars());
            return new int[]{bars.left, bars.top, bars.right, bars.bottom};
        }
        return new int[]{insets.getSystemWindowInsetLeft(), insets.getSystemWindowInsetTop(),
                insets.getSystemWindowInsetRight(), insets.getSystemWindowInsetBottom()};
    }

    /** Context#createWindowContext was added in API 30. Fall back to the display context on Android 10. */
    static android.content.Context overlayWindowContext(android.content.Context displayContext) {
        if (Build.VERSION.SDK_INT >= ANDROID_11) {
            return displayContext.createWindowContext(
                    android.view.WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY, null);
        }
        return displayContext;
    }

    /** LayoutParams#setFitInsetsTypes was added in API 30; no-op on Android 10. */
    static void clearFitInsetsTypes(android.view.WindowManager.LayoutParams params) {
        if (Build.VERSION.SDK_INT >= ANDROID_11) params.setFitInsetsTypes(0);
    }

    /** WindowInsets.hide(int) was added in API 30; no-op on Android 10. */
    static void hideSystemBars(View view) {
        if (Build.VERSION.SDK_INT >= ANDROID_11) {
            WindowInsets insets = view.getRootWindowInsets();
            if (insets != null) view.getWindowInsetsController().hide(WindowInsets.Type.systemBars());
        }
    }

    /**
     * The mediaProjection foreground-service type constant was added in API 34.
     * Android 10/11/12/13 only support the two-argument startForeground.
     */
    static void startForeground(Service service, int id, Notification notification) {
        if (Build.VERSION.SDK_INT >= ANDROID_14) {
            service.startForeground(id, notification,
                    ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION);
        } else {
            service.startForeground(id, notification);
        }
    }

    /** Android 10/11 use legacy Bluetooth + location permissions for BLE scanning. */
    static String[] bluetoothPermissions() {
        if (Build.VERSION.SDK_INT >= ANDROID_12)
            return new String[]{Manifest.permission.BLUETOOTH_CONNECT, Manifest.permission.BLUETOOTH_SCAN};
        return new String[]{Manifest.permission.ACCESS_FINE_LOCATION};
    }

    static boolean bluetoothGranted(Context context) {
        if (Build.VERSION.SDK_INT >= ANDROID_13) {
            return context.checkSelfPermission(Manifest.permission.BLUETOOTH_SCAN) == PackageManager.PERMISSION_GRANTED
                    && context.checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED;
        }
        if (Build.VERSION.SDK_INT >= ANDROID_12) {
            return context.checkSelfPermission(Manifest.permission.BLUETOOTH_SCAN) == PackageManager.PERMISSION_GRANTED;
        }
        return context.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED;
    }

    /** Android 10 BLE scanning needs fine location; Android 12+ needs BLUETOOTH_SCAN/CONNECT. */
    static boolean bluetoothScanReady(Context context) {
        return bluetoothGranted(context) && canConnect(context);
    }

    static boolean canConnect(Context context) {
        if (Build.VERSION.SDK_INT >= ANDROID_12)
            return context.checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED;
        return true; // BLUETOOTH is an install-time permission on Android 10/11.
    }
}
