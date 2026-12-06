// SPDX-License-Identifier: GPL-3.0-or-later
package org.cv10.mirror;

import android.hardware.usb.UsbConstants;
import android.hardware.usb.UsbDevice;
import android.hardware.usb.UsbDeviceConnection;
import android.hardware.usb.UsbEndpoint;
import android.hardware.usb.UsbInterface;
import android.hardware.usb.UsbManager;
import android.hardware.usb.UsbRequest;
import android.os.SystemClock;
import android.util.Log;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.util.concurrent.TimeoutException;
import java.util.function.IntConsumer;

final class Headset implements AutoCloseable {
    static final int UNKNOWN = -1;
    static final int OFF = 0;
    static final int WORN = 1;
    static final int BRIGHTNESS_MAX = Cv10Brightness.MAX;
    static final int BRIGHTNESS_UNAVAILABLE = Cv10Brightness.UNAVAILABLE;
    private static final long WEAR_POLL_MS = 200, IMU_RETRY_MS = 2000;
    private final UsbManager usb;
    private final UsbDevice device;
    private final Cv10PanelWake panel = new Cv10PanelWake();
    private final MirrorRenderer renderer;
    private final IntConsumer wearChanged;
    private final Thread worker;
    private final int savedBrightness;
    private final Object trackingSignal = new Object();
    private volatile boolean running = true, tracking;

    Headset(UsbManager usb, UsbDevice device, MirrorRenderer renderer, IntConsumer wearChanged, boolean tracking,
            int savedBrightness) {
        this.usb = usb;
        this.device = device;
        this.renderer = renderer;
        this.wearChanged = wearChanged;
        this.tracking = tracking;
        this.savedBrightness = savedBrightness;
        worker = new Thread(this::run, "CV10 headset USB");
        worker.start();
    }

    static boolean isCv10(UsbDevice device) {
        return device != null && device.getVendorId() == 0x12d1 && device.getProductId() == 0x107e;
    }

    static UsbDevice find(UsbManager usb) {
        for (UsbDevice device : usb.getDeviceList().values()) if (isCv10(device)) return device;
        return null;
    }

    static void readBrightness(UsbManager usb, IntConsumer result) { Cv10Brightness.read(usb, result); }

    static void setBrightness(UsbManager usb, int level, IntConsumer result) { Cv10Brightness.set(usb, level, result); }

    void setTracking(boolean enabled) {
        synchronized (trackingSignal) {
            if (tracking != enabled) {
                tracking = enabled;
                trackingSignal.notify();
            }
        }
    }

    private void run() {
        UsbDeviceConnection port = null;
        try {
            port = usb.openDevice(device);
            if (port == null) throw new IllegalStateException("USB open failed");
            for (int i = 0; running && i < device.getInterfaceCount(); i++) {
                UsbInterface hid = device.getInterface(i);
                if (!Cv10Brightness.matches(hid)) continue;
                for (int e = 0; e < hid.getEndpointCount(); e++) {
                    UsbEndpoint endpoint = hid.getEndpoint(e);
                    if (endpoint.getAddress() != 0x84 || endpoint.getType() != UsbConstants.USB_ENDPOINT_XFER_INT) continue;
                    if (!Cv10Brightness.claim(device, port, hid)) {
                        throw new IllegalStateException("CV10 HID interface busy");
                    }
                    try {
                        read(port, hid, endpoint);
                    } finally {
                        Cv10Brightness.release(port, hid);
                    }
                    return;
                }
            }
        } catch (InterruptedException stopped) {
            Thread.currentThread().interrupt();
        } catch (RuntimeException error) {
            Log.w("Cv10Mirror", "CV10 headset access", error);
        } finally {
            if (port != null) port.close();
            if (running) panel.request(usb, device, false);
            wearChanged.accept(UNKNOWN);
        }
    }

    private void read(UsbDeviceConnection port, UsbInterface hid, UsbEndpoint endpoint) throws InterruptedException {
        int iface = hid.getId();
        boolean wear = sensor(port, iface, 5, 4);
        panel.request(usb, device, true);
        Cv10Brightness.restore(port, iface, savedBrightness);
        int currentWear = UNKNOWN, stableWear = UNKNOWN, consecutive = 0;
        long lastWearMs = 0, lastValidWear = SystemClock.elapsedRealtime(), nextImuTryMs = 0;
        byte[] wearByte = new byte[1];
        boolean enabled = false, queued = false;
        ByteBuffer packet = ByteBuffer.allocateDirect(endpoint.getMaxPacketSize()).order(ByteOrder.LITTLE_ENDIAN);
        Fusion fusion = new Fusion();
        UsbRequest request = new UsbRequest();
        try {
            if (!request.initialize(port, endpoint)) return;
            while (running) {
                long now = SystemClock.elapsedRealtime();
                if (wear && now - lastWearMs >= WEAR_POLL_MS) {
                    lastWearMs = now;
                    int bytes = getFeatureReport(port, iface, 4, wearByte, 150);
                    if (bytes == 1 && (wearByte[0] == OFF || wearByte[0] == WORN)) {
                        lastValidWear = now;
                        consecutive = wearByte[0] == currentWear ? consecutive + 1 : 1;
                        currentWear = wearByte[0];
                        if (consecutive >= 3 && stableWear != currentWear) {
                            stableWear = currentWear;
                            Log.i("Cv10Mirror", "wear=" + stableWear);
                            wearChanged.accept(stableWear);
                        }
                    } else if (now - lastValidWear > 2000 && stableWear != UNKNOWN) {
                        stableWear = currentWear = UNKNOWN;
                        consecutive = 0;
                        wearChanged.accept(UNKNOWN);
                    }
                }
                if (tracking && !enabled && now >= nextImuTryMs) {
                    enabled = sensor(port, iface, 5, 2);
                    nextImuTryMs = now + IMU_RETRY_MS;
                    fusion = new Fusion();
                }
                if (!tracking && enabled) {
                    if (queued) {
                        request.cancel();
                        try { port.requestWait(100); } catch (TimeoutException ignored) {}
                    }
                    queued = false;
                    enabled = false;
                    sensor(port, iface, 6, 2);
                    nextImuTryMs = 0;
                }
                if (!enabled) {
                    waitForRead(wear ? lastWearMs + WEAR_POLL_MS : Long.MAX_VALUE, nextImuTryMs);
                    continue;
                }
                if (!queued) {
                    packet.clear();
                    if (!request.queue(packet)) break;
                    queued = true;
                }
                try {
                    if (port.requestWait(80) != request) break;
                    queued = false;
                    if (fusion.update(packet) && fusion.frames % 5 == 0) {
                        renderer.pose(fusion.orientation, System.nanoTime());
                        if (fusion.frames == 5 || fusion.frames % 10000 == 0) {
                            Log.i("Cv10Mirror", "valid headset IMU frames=" + fusion.frames);
                        }
                    }
                } catch (TimeoutException waiting) {
                    // Check session state and proximity even when the endpoint is quiet.
                }
            }
        } finally {
            if (queued) request.cancel();
            request.close();
            if (enabled) sensor(port, iface, 6, 2);
            if (wear) sensor(port, iface, 6, 4);
        }
    }

    private void waitForRead(long wearAt, long imuAt) throws InterruptedException {
        synchronized (trackingSignal) {
            if (!running) return;
            long next = tracking ? Math.min(wearAt, imuAt) : wearAt;
            if (next == Long.MAX_VALUE) {
                trackingSignal.wait();
            } else {
                long remaining = next - SystemClock.elapsedRealtime();
                if (remaining > 0) trackingSignal.wait(remaining);
            }
        }
    }

    private static boolean sensor(UsbDeviceConnection port, int iface, int code, int id) {
        byte[] bytes = {(byte) code, (byte) id, 0, 0, 0};
        return setFeatureReport(port, iface, code, bytes, 300) == bytes.length;
    }

    static int getFeatureReport(UsbDeviceConnection port, int iface, int report, byte[] bytes, int timeoutMs) {
        synchronized (port) {
            return port.controlTransfer(0xa1, 1, 0x0300 | report, iface, bytes, bytes.length, timeoutMs);
        }
    }

    static int setFeatureReport(UsbDeviceConnection port, int iface, int report, byte[] bytes, int timeoutMs) {
        synchronized (port) {
            return port.controlTransfer(0x21, 9, 0x0300 | report, iface, bytes, bytes.length, timeoutMs);
        }
    }

    @Override public void close() {
        synchronized (trackingSignal) {
            running = false;
            trackingSignal.notify();
        }
        panel.cancel();
    }

    private static final class Fusion {
        Orientation orientation = Orientation.IDENTITY;
        long stamp, frames;
        double biasX, biasY, biasZ;

        boolean update(ByteBuffer p) {
            if (p.position() != 60 || p.get(0) != 1 || p.getInt(12) != 0 || p.getInt(28) != 1) return false;
            double ax = p.getFloat(16), ay = p.getFloat(20), az = p.getFloat(24);
            double gx = Math.toRadians(p.getFloat(32)), gy = Math.toRadians(p.getFloat(36)), gz = Math.toRadians(p.getFloat(40));
            double gravity = Math.sqrt(ax*ax + ay*ay + az*az), speed = Math.sqrt(gx*gx + gy*gy + gz*gz);
            if (!Double.isFinite(gravity) || !Double.isFinite(speed) || speed > 50) return false;
            long time = ((long) p.getInt(4) << 32) | Integer.toUnsignedLong(p.getInt(8));
            double dt = stamp == 0 ? 0 : (time - stamp) * 1e-9;
            stamp = time;
            frames++;
            if (dt <= 0 || dt > 0.05) return true;
            if (speed < 0.035 && Math.abs(gravity - 1) < 0.05) {
                double weight = Math.min(1, dt / 2);
                biasX += (gx - biasX) * weight;
                biasY += (gy - biasY) * weight;
                biasZ += (gz - biasZ) * weight;
            }
            gx -= biasX; gy -= biasY; gz -= biasZ;
            if (Math.abs(gravity - 1) < 0.09) {
                Orientation up = orientation.inverse().times(new Orientation(0, 1, 0, 0)).times(orientation);
                double gain = 0.65 / gravity;
                gx += gain * (ay * up.z() - az * up.y());
                gy += gain * (az * up.x() - ax * up.z());
                gz += gain * (ax * up.y() - ay * up.x());
            }
            orientation = orientation.times(new Orientation(gx * dt * 0.5, gy * dt * 0.5, gz * dt * 0.5, 1)).normalized();
            return true;
        }
    }
}
