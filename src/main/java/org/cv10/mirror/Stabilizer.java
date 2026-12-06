// SPDX-License-Identifier: GPL-3.0-or-later
package org.cv10.mirror;

/** Holds a virtual screen orientation, then slowly turns it towards a sustained new gaze. */
final class Stabilizer {
    record Pose(Orientation orientation, long receivedNs) {}

    static final int MIN_RETURN_SPEED = 25;
    static final int DEFAULT_RETURN_SPEED = 88;
    static final int MAX_RETURN_SPEED = 200;
    static final int DEFAULT_RETURN_DELAY_MS = 0;
    static final int MAX_RETURN_DELAY_MS = 3000;
    private static final long POSE_TIMEOUT_NS = 250_000_000L;
    private static final double START_ANGLE = Math.toRadians(4);
    private static final double SETTLE_ANGLE = Math.toRadians(0.5);
    private static final double MAX_ROTATION_SPEED = Math.toRadians(45);
    private static final double MOVING_SPEED = Math.toRadians(12);
    private static final double RETURN_TIME_SECONDS = 0.60;
    private static final double EASE_IN_SECONDS = 0.20;
    // About 0.006°: under one tenth of a CV10 panel pixel near the optical center.
    private static final double IDENTITY_ANGLE = 0.0001;

    private Orientation anchor;
    private Orientation eyeToAnchor = Orientation.IDENTITY;
    private long previousNs, outsideSinceNs;
    private boolean returning;
    private double ease;
    private double returnSpeed = DEFAULT_RETURN_SPEED / 100.0;
    private long returnDelayNs = DEFAULT_RETURN_DELAY_MS * 1_000_000L;
    private Pose previousPose;
    private boolean moving;

    void setReturnSpeed(int percent) {
        returnSpeed = Orientation.clamp(percent, MIN_RETURN_SPEED, MAX_RETURN_SPEED) / 100.0;
    }

    void setReturnDelay(int milliseconds) {
        returnDelayNs = Math.max(0, Math.min(MAX_RETURN_DELAY_MS, milliseconds)) * 1_000_000L;
    }

    void recenter() {
        anchor = null;
        eyeToAnchor = Orientation.IDENTITY;
        previousNs = 0;
        clearReturn();
        previousPose = null;
        moving = false;
    }

    private void clearReturn() {
        outsideSinceNs = 0;
        returning = false;
        ease = 0;
    }

    static Orientation tracked(Pose pose, long now) {
        return pose != null && now - pose.receivedNs() <= POSE_TIMEOUT_NS ? pose.orientation() : null;
    }

    private Orientation floating(Pose pose, long now) {
        Orientation head = tracked(pose, now);
        if (head == null) return eyeToAnchor;
        if (anchor == null) anchor = head;
        return eyeToAnchor = Orientation.fromYawPitch(head.yaw() - anchor.yaw(), head.pitch() - anchor.pitch());
    }

    /** Rotation from the current eye to the anchored screen, used for inverse UV projection. */
    Orientation sample(Pose pose, long now) {
        return sample(pose, now, true);
    }

    Orientation sample(Pose pose, long now, boolean automatic) {
        if (!automatic) return floating(pose, now);
        double elapsed = previousNs == 0 ? 0 : Orientation.clamp((now - previousNs) * 1e-9, 0, 0.1);
        previousNs = now;
        Orientation head = tracked(pose, now);
        if (head == null) {
            anchor = null;
            clearReturn();
            previousPose = null;
            moving = false;
            if (eyeToAnchor != Orientation.IDENTITY) {
                eyeToAnchor = eyeToAnchor.angle() <= IDENTITY_ANGLE ? Orientation.IDENTITY
                        : eyeToAnchor.interpolate(Orientation.IDENTITY, -Math.expm1(-elapsed / 0.20));
            }
            return eyeToAnchor;
        }

        if (anchor == null) {
            anchor = head.times(eyeToAnchor.inverse()).normalized();
            // Reacquire the pose at the current displayed orientation before resuming return.
            elapsed = 0;
        }
        eyeToAnchor = anchor.inverse().times(head).normalized();
        if (previousPose != null && pose.receivedNs() > previousPose.receivedNs()) {
            double sampleSeconds = (pose.receivedNs() - previousPose.receivedNs()) * 1e-9;
            moving = previousPose.orientation().inverse().times(head).angle() > MOVING_SPEED * sampleSeconds;
        }
        previousPose = pose;
        double angle = eyeToAnchor.angle();
        if (moving || angle <= (returning ? SETTLE_ANGLE : START_ANGLE)) {
            clearReturn();
            return eyeToAnchor;
        }

        if (!returning) {
            if (outsideSinceNs == 0) outsideSinceNs = now;
            if (now - outsideSinceNs < returnDelayNs) return eyeToAnchor;
            returning = true;
        }

        // Start gently, then close the remaining angle at a bounded speed.
        double returnElapsed = elapsed * returnSpeed;
        ease += (1 - ease) * -Math.expm1(-returnElapsed / EASE_IN_SECONDS);
        double easedTime = returnElapsed * ease;
        double scaledAngle = angle * -Math.expm1(-easedTime / RETURN_TIME_SECONDS);
        double advance = Math.min(scaledAngle, MAX_ROTATION_SPEED * easedTime);
        double remaining = angle - SETTLE_ANGLE;
        anchor = anchor.interpolate(head, Math.min(advance, remaining) / angle);
        eyeToAnchor = anchor.inverse().times(head).normalized();
        if (advance >= remaining) clearReturn();
        return eyeToAnchor;
    }
}
