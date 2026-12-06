// SPDX-License-Identifier: GPL-3.0-or-later
package org.cv10.mirror;

import java.util.ArrayDeque;

final class ControllerTouchpad {
    static final int RELEASE_MOTION_MS = 20;
    private static final long MOTION_WINDOW_NS = 60_000_000;
    // On CF20 a quick lift repeats the final coordinate nine times for about 100 ms.
    private static final long RELEASE_MAX_AGE_NS = 145_000_000;
    private static final int MAX_UNCHANGED_REPORTS = 12;
    private static final int MOTION_WINDOW_REPORTS = 8;
    private static final double MIN_REPORT_INTERVAL_MS = 7.5;
    private static final int MOTION_RADIUS = Cv10ControllerReport.TOUCH_JITTER_RADIUS;
    private static final int MIN_SWIPE_DISTANCE = 2 * MOTION_RADIUS;
    private static final double MAX_RELEASE_FRACTION = 0.025;

    private record Motion(int x, int y, long timeNs, int index) {}

    private final ArrayDeque<Motion> motion = new ArrayDeque<>();
    private double cursorX, cursorY, scaleX, scaleY, pixelsPerStep, releaseTravelPx;
    private double left, top, right, bottom;
    private int originX, originY, filteredX, filteredY, width, height, reportIndex;
    private long previousSampleNs;
    private Motion previousMotion;

    void start(double cursorX, double cursorY, int touchX, int touchY, int width, int height,
               float speed, long sampleNs) {
        this.cursorX = cursorX;
        this.cursorY = cursorY;
        this.width = width;
        this.height = height;
        originX = filteredX = touchX;
        originY = filteredY = touchY;
        previousSampleNs = sampleNs;
        reportIndex = 0;
        motion.clear();
        motion.add(new Motion(touchX, touchY, sampleNs, reportIndex));
        previousMotion = motion.getLast();
        pixelsPerStep = Math.min(width, height) * speed / 255.0;
        scaleX = pixelsPerStep / width;
        scaleY = pixelsPerStep / height;
        releaseTravelPx = Math.min(width, height) * MAX_RELEASE_FRACTION;
        // Preserve the original touch location and leave room for a fling near the display edges.
        double insetX = releaseTravelPx / width;
        double insetY = releaseTravelPx / height;
        left = Math.min(cursorX, insetX);
        right = Math.max(cursorX, 1 - insetX);
        top = Math.min(cursorY, insetY);
        bottom = Math.max(cursorY, 1 - insetY);
    }

    ScreenProjection.Point move(int touchX, int touchY, long sampleNs) {
        int previousX = filteredX, previousY = filteredY;
        filteredX = filter(filteredX, touchX, originX);
        filteredY = filter(filteredY, touchY, originY);
        reportIndex++;
        Motion last = motion.getLast();
        int dx = filteredX - last.x(), dy = filteredY - last.y();
        if (dx * dx + dy * dy >= MOTION_RADIUS * MOTION_RADIUS) {
            if (sampleNs - last.timeNs() > MOTION_WINDOW_NS || reportIndex - last.index() > MOTION_WINDOW_REPORTS) {
                motion.clear();
                motion.add(new Motion(previousX, previousY, previousSampleNs, reportIndex - 1));
            }
            while (motion.size() > 1 && (sampleNs - motion.getFirst().timeNs() > MOTION_WINDOW_NS
                    || reportIndex - motion.getFirst().index() > MOTION_WINDOW_REPORTS)) {
                motion.removeFirst();
            }
            previousMotion = motion.getLast();
            motion.add(new Motion(filteredX, filteredY, sampleNs, reportIndex));
        }
        previousSampleNs = sampleNs;
        return dragPoint();
    }

    ScreenProjection.Point release(long sampleNs, int minFlingPxPerSecond) {
        Motion first = motion.getFirst(), last = motion.getLast();
        long age = sampleNs - last.timeNs();
        if (motion.size() < 2 || age < 0 || age > RELEASE_MAX_AGE_NS
                || reportIndex - last.index() > MAX_UNCHANGED_REPORTS) return null;
        int dx = last.x() - first.x(), dy = last.y() - first.y();
        double distance = Math.hypot(dx, dy);
        if (distance < MIN_SWIPE_DISTANCE) return null;
        int recentX = last.x() - previousMotion.x(), recentY = last.y() - previousMotion.y();
        if (recentX * recentX + recentY * recentY >= MIN_SWIPE_DISTANCE * MIN_SWIPE_DISTANCE
                && recentX * dx + recentY * dy <= 0) return null;

        // Receiver callbacks may bunch together. Estimate over several reports and bound their cadence.
        double elapsedMs = Math.max((last.timeNs() - first.timeNs()) / 1_000_000.0,
                (last.index() - first.index()) * MIN_REPORT_INTERVAL_MS);
        double speed = distance * pixelsPerStep / elapsedMs;
        if (speed * 1000 < 1.5 * minFlingPxPerSecond) return null;
        double travel = Math.min(RELEASE_MOTION_MS * speed, releaseTravelPx) / distance;
        ScreenProjection.Point position = dragPoint();
        return new ScreenProjection.Point(position.x() + dx * travel / width,
                position.y() + dy * travel / height).bounded();
    }

    private ScreenProjection.Point dragPoint() {
        // The clipped position never feeds back into the next sample.
        return new ScreenProjection.Point(Orientation.clamp(cursorX + (filteredX - originX) * scaleX, left, right),
                Orientation.clamp(cursorY + (filteredY - originY) * scaleY, top, bottom));
    }

    private static int filter(int previous, int sample, int origin) {
        if (Math.abs(sample - origin) <= MOTION_RADIUS) return origin;
        return Cv10ControllerReport.stableTouchCoordinate(previous, sample);
    }
}
