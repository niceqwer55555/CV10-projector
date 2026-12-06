// SPDX-License-Identifier: GPL-3.0-or-later
package org.cv10.mirror;

import android.app.PendingIntent;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.hardware.usb.UsbDevice;
import android.hardware.usb.UsbManager;
import android.util.Log;

/** Shares one pending USB request between the phone controls and the projection service. */
final class Cv10UsbPermission {
    private static final String ACTION_RESULT = "org.cv10.mirror.USB_PERMISSION";
    private static final String REQUEST_ID = "requestId";

    private final Context context;
    private final UsbManager usb;
    private UsbDevice requestedDevice;
    private PendingIntent pending;
    private int requestId;

    Cv10UsbPermission(Context context) {
        this.context = context;
        usb = context.getSystemService(UsbManager.class);
        IntentFilter filter = new IntentFilter(ACTION_RESULT);
        filter.addAction(UsbManager.ACTION_USB_DEVICE_DETACHED);
        BroadcastReceiver receiver = new BroadcastReceiver() {
            @Override public void onReceive(Context receiverContext, Intent result) {
                UsbDevice device = ApiCompat.parcelable(result, UsbManager.EXTRA_DEVICE, UsbDevice.class);
                if (!isPending(device)) return;
                if (UsbManager.ACTION_USB_DEVICE_DETACHED.equals(result.getAction())) {
                    clearPending();
                    return;
                }
                if (result.getIntExtra(REQUEST_ID, 0) != requestId) return;

                clearPending();
                boolean granted = result.getBooleanExtra(UsbManager.EXTRA_PERMISSION_GRANTED, false)
                        && usb.hasPermission(device);
                Log.i("Cv10Mirror", "CV10 USB permission " + (granted ? "granted" : "not granted"));
                if (granted && MirrorService.running != null) MirrorService.running.startHeadset(device);
            }
        };
        ApiCompat.registerReceiver(context, receiver, filter, false);
    }

    boolean isPending(UsbDevice device) {
        return device != null && device.equals(requestedDevice);
    }

    void request(UsbDevice device) {
        if (!Headset.isCv10(device) || isPending(device) || usb.hasPermission(device)) return;
        clearPending();
        Intent result = new Intent(ACTION_RESULT).setPackage(context.getPackageName())
                .putExtra(REQUEST_ID, ++requestId);
        pending = PendingIntent.getBroadcast(context, requestId, result,
                ApiCompat.pendingIntentFlags(PendingIntent.FLAG_ONE_SHOT));
        requestedDevice = device;
        try {
            usb.requestPermission(device, pending);
            Log.i("Cv10Mirror", "Requested CV10 USB permission");
        } catch (RuntimeException failure) {
            clearPending();
            Log.w("Cv10Mirror", "Could not request CV10 USB permission", failure);
        }
    }

    private void clearPending() {
        if (pending != null) pending.cancel();
        pending = null;
        requestedDevice = null;
    }
}
