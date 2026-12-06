// SPDX-License-Identifier: GPL-3.0-or-later
package org.cv10.mirror;

/** Distinguishes a click from a sustained change in the controller's pointing direction. */
final class TriggerDrag {
    static final int MAX_ANGLE_TENTHS = 20;
    static final int DEFAULT_ANGLE_TENTHS = 6;
    private static final long MOTION_HOLD_MS = 45;

    private double angleCosine = Math.cos(Math.toRadians(DEFAULT_ANGLE_TENTHS / 10.0));
    private Orientation pressedWith;
    private long outsideSinceMs = -1;
    private boolean dragging;

    static int clampAngleTenths(int tenths) {
        return Math.max(0, Math.min(MAX_ANGLE_TENTHS, tenths));
    }

    void setAngleTenths(int tenths) {
        double nextCosine = Math.cos(Math.toRadians(clampAngleTenths(tenths) / 10.0));
        if (angleCosine != nextCosine) {
            angleCosine = nextCosine;
            outsideSinceMs = -1;
        }
    }

    void press(Orientation pose) {
        reset();
        pressedWith = pose;
    }

    boolean active() { return pressedWith != null; }
    boolean dragging() { return dragging; }

    void reset() {
        pressedWith = null;
        outsideSinceMs = -1;
        dragging = false;
    }

    boolean update(Orientation pose, long nowMs, boolean pastTouchSlop) {
        if (dragging) return true;
        if (pressedWith == null) return false;
        if (pose == null || !pastTouchSlop) {
            outsideSinceMs = -1;
            return false;
        }

        if (angleCosine < 1) {
            Orientation turn = pressedWith.inverse().times(pose);
            // The forward vectors ignore roll around the pointing axis.
            double cosine = 1 - 2 * (turn.x() * turn.x() + turn.y() * turn.y());
            if (cosine >= angleCosine) {
                outsideSinceMs = -1;
                return false;
            }
        }

        if (outsideSinceMs < 0) outsideSinceMs = nowMs;
        dragging = nowMs - outsideSinceMs >= MOTION_HOLD_MS;
        return dragging;
    }
}
