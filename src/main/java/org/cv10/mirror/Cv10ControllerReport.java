// SPDX-License-Identifier: GPL-3.0-or-later
package org.cv10.mirror;

/** Huawei CF20 input notification, as decoded by Huawei's DefaultController. */
final class Cv10ControllerReport {
    static final int SIZE = 20;
    static final int TRIGGER = 0x01;
    static final int CONFIRM = 0x02;
    static final int VOLUME_DOWN = 0x04;
    static final int VOLUME_UP = 0x08;
    static final int HOME = 0x10;
    static final int BACK = 0x20;
    static final int TOUCH_JITTER_RADIUS = 3;
    private static final int BUTTON_MASK = TRIGGER | CONFIRM | VOLUME_DOWN | VOLUME_UP | HOME | BACK;

    final int buttons;
    final float x, y, z, w;
    final float accelX, accelY, accelZ;
    final float gyroX, gyroY, gyroZ;
    final int touchX, touchY, battery;
    final boolean orientationValid;
    final boolean figureEightDone, stillnessDone;

    private Cv10ControllerReport(byte[] data) {
        // Some CF20 reports set the upper bits even while all physical buttons are released.
        buttons = data[0] & BUTTON_MASK;
        x = s16be(data, 1) / 32767f;
        y = -s16be(data, 3) / 32767f;
        z = s16be(data, 7) / 32767f;
        w = -s16be(data, 5) / 32767f;
        float normSquared = x * x + y * y + z * z + w * w;
        orientationValid = normSquared >= 0.81f && normSquared <= 1.21f;
        accelX = data[9] * 16f / 127f;
        accelY = data[10] * 16f / 127f;
        accelZ = data[11] * 16f / 127f;
        gyroX = data[12] * 2000f / 127f;
        gyroY = data[13] * 2000f / 127f;
        gyroZ = data[14] * 2000f / 127f;
        stillnessDone = (data[12] & 1) != 0;
        figureEightDone = (data[14] & 1) != 0;
        touchX = data[15] & 0xff;
        touchY = data[16] & 0xff;
        battery = data[17];
    }

    private static short s16be(byte[] data, int offset) {
        return (short) ((data[offset] & 0xff) << 8 | (data[offset + 1] & 0xff));
    }

    static Cv10ControllerReport decode(byte[] data) {
        return data != null && data.length == SIZE ? new Cv10ControllerReport(data) : null;
    }

    boolean isPressed(int mask) {
        return (buttons & mask) != 0;
    }

    // Keep the last position inside the sensor's noise band and pass through motion beyond it.
    static int stableTouchCoordinate(int previous, int sample) {
        return Math.max(sample - TOUCH_JITTER_RADIUS, Math.min(previous, sample + TOUCH_JITTER_RADIUS));
    }

    boolean isTouched() {
        return touchX != 0 || touchY != 0;
    }
}
