// SPDX-License-Identifier: GPL-3.0-or-later
package org.cv10.mirror;

import android.hardware.usb.UsbConstants;
import android.hardware.usb.UsbDevice;
import android.hardware.usb.UsbDeviceConnection;
import android.hardware.usb.UsbInterface;
import android.hardware.usb.UsbManager;
import android.os.SystemClock;
import android.util.Log;

import java.util.concurrent.Executor;
import java.util.concurrent.Executors;
import java.util.function.IntConsumer;

/** CV10 physical backlight over the same HID interface as headset tracking. */
final class Cv10Brightness {
    static final int MAX = 4;
    static final int UNAVAILABLE = -2;
    static final int FAILED = -3;
    private static final int READ = -1;
    private static final String TAG = "Cv10Mirror";
    private static final int TIMEOUT_MS = 350;
    private static final Executor worker = Executors.newSingleThreadExecutor(
            task -> new Thread(task, "CV10 brightness USB"));
    private static UsbDevice activeDevice;
    private static UsbDeviceConnection activePort;
    private static UsbDevice lastSetDevice;
    private static int lastSetLevel;

    private Cv10Brightness() {}

    static boolean matches(UsbInterface hid) {
        return hid.getId() == 3 && hid.getAlternateSetting() == 0
                && hid.getInterfaceClass() == UsbConstants.USB_CLASS_HID
                && hid.getInterfaceSubclass() == 0 && hid.getInterfaceProtocol() == 0;
    }

    static synchronized boolean claim(UsbDevice device, UsbDeviceConnection port, UsbInterface hid) {
        if (!claimInterface(port, hid)) return false;
        activeDevice = device;
        activePort = port;
        return true;
    }

    static synchronized void release(UsbDeviceConnection port, UsbInterface hid) {
        if (activePort == port) {
            activePort = null;
            activeDevice = null;
        }
        port.releaseInterface(hid);
    }

    static synchronized void restore(UsbDeviceConnection port, int iface, int savedLevel) {
        if (activePort != port) return;
        // A confirmed USB choice can arrive before the Activity has saved it.
        int level = activeDevice.equals(lastSetDevice) ? lastSetLevel : savedLevel;
        if (level < 0 || level > MAX) return;
        try {
            transfer(port, iface, level);
        } catch (RuntimeException error) {
            Log.w(TAG, "Could not restore CV10 brightness", error);
        }
    }

    static void read(UsbManager usb, IntConsumer result) {
        worker.execute(() -> result.accept(access(usb, READ)));
    }

    static void set(UsbManager usb, int level, IntConsumer result) {
        worker.execute(() -> result.accept(level < 0 || level > MAX ? FAILED : access(usb, level)));
    }

    private static synchronized int access(UsbManager usb, int level) {
        UsbDevice device = null;
        try {
            device = usb == null ? null : Headset.find(usb);
            if (device == null || !usb.hasPermission(device)) return UNAVAILABLE;
            for (int i = 0; i < device.getInterfaceCount(); i++) {
                UsbInterface hid = device.getInterface(i);
                if (!matches(hid)) continue;
                // Share the claimed interface with tracking, or claim it briefly while idle.
                int result = device.equals(activeDevice) ? transfer(activePort, hid.getId(), level)
                        : accessIdleDevice(usb, device, hid, level);
                if (result != FAILED) {
                    if (level >= 0) {
                        lastSetDevice = device;
                        lastSetLevel = result;
                    }
                    return result;
                }
                break;
            }
        } catch (RuntimeException error) {
            Log.w(TAG, "Could not access CV10 brightness", error);
        }
        return failureStatus(usb, device);
    }

    private static int accessIdleDevice(UsbManager usb, UsbDevice device, UsbInterface hid, int level) {
        UsbDeviceConnection port = usb.openDevice(device);
        if (port == null) return FAILED;
        try {
            if (!claimInterface(port, hid)) return FAILED;
            try {
                return transfer(port, hid.getId(), level);
            } finally {
                port.releaseInterface(hid);
            }
        } finally {
            port.close();
        }
    }

    private static int failureStatus(UsbManager usb, UsbDevice device) {
        if (device != null) {
            try {
                if (!usb.getDeviceList().containsKey(device.getDeviceName()) || !usb.hasPermission(device)) {
                    return UNAVAILABLE;
                }
            } catch (RuntimeException error) {
                Log.w(TAG, "Could not recheck CV10 connection", error);
            }
        }
        return FAILED;
    }

    private static boolean claimInterface(UsbDeviceConnection port, UsbInterface hid) {
        return port.claimInterface(hid, false) || port.claimInterface(hid, true);
    }

    private static int transfer(UsbDeviceConnection port, int iface, int level) {
        if (level >= 0) {
            byte[] report = {3, (byte) level};
            if (Headset.setFeatureReport(port, iface, 3, report, TIMEOUT_MS) != report.length) {
                Log.w(TAG, "CV10 brightness write failed for level " + level);
                return FAILED;
            }
            // EP0 acknowledges before the headset firmware updates its brightness cache.
            SystemClock.sleep(60);
        }
        byte[] value = new byte[1];
        int bytes = Headset.getFeatureReport(port, iface, 0x0a, value, TIMEOUT_MS);
        if (bytes != value.length || value[0] < 0 || value[0] > MAX || (level >= 0 && value[0] != level)) {
            Log.w(TAG, "CV10 brightness readback failed: requested=" + level + " bytes=" + bytes + " value=" + value[0]);
            return FAILED;
        }
        Log.i(TAG, (level < 0 ? "Read" : "Set and verified") + " CV10 brightness " + value[0]);
        return value[0];
    }
}
