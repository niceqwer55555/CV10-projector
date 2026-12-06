// SPDX-License-Identifier: GPL-3.0-or-later
package org.cv10.mirror;

import android.accessibilityservice.AccessibilityService;
import android.accessibilityservice.GestureDescription;
import android.graphics.Path;
import android.graphics.PointF;
import android.os.Handler;
import android.os.Looper;
import android.os.SystemClock;
import android.view.Display;
import android.view.accessibility.AccessibilityEvent;

public final class MouseAccessibility extends AccessibilityService {
    private static final int DRAG_SEGMENT_MS = 16;
    private static final int RELEASE_SEGMENT_MS = 8;
    private static final int STOPPED_MOTION_MS = 45;
    static MouseAccessibility connected;
    private final Handler main = new Handler(Looper.getMainLooper());
    private GestureDescription.StrokeDescription stroke;
    private final PointF position = new PointF();
    private final PointF desired = new PointF();
    private final PointF queuedStart = new PointF(), queuedEnd = new PointF();
    private boolean busy, dragging, queued, queuedReleased;
    private long lastDragMotionMs;
    private int releaseDurationMs;

    @Override protected void onServiceConnected() { connected = this; }
    @Override public void onAccessibilityEvent(AccessibilityEvent event) {}
    @Override public void onInterrupt() { cancelDrag(); }

    @Override public void onDestroy() {
        if (connected == this) connected = null;
        super.onDestroy();
    }

    void tap(float x, float y) {
        if (!busy && stroke == null) send(new GestureDescription.StrokeDescription(path(x, y, x, y), 0, 36), false);
    }

    void drag(int x, int y, int toX, int toY) {
        if (dragging) {
            desired.set(toX, toY);
            continueDrag();
        } else if (busy || stroke != null) {
            if (!queued || queuedReleased) queuedStart.set(x, y);
            queued = true;
            queuedReleased = false;
            queuedEnd.set(toX, toY);
        } else {
            startDrag(x, y, toX, toY);
        }
    }

    private void startDrag(float x, float y, float toX, float toY) {
        desired.set(toX, toY);
        dragging = true;
        releaseDurationMs = RELEASE_SEGMENT_MS;
        lastDragMotionMs = (x == toX && y == toY) ? 0 : SystemClock.uptimeMillis() + DRAG_SEGMENT_MS;
        position.set(toX, toY);
        send(new GestureDescription.StrokeDescription(path(x, y, toX, toY), 0, DRAG_SEGMENT_MS, true), true);
    }

    void endPadSwipe(int x, int y) {
        if (queued) {
            queuedEnd.set(x, y);
        } else if (dragging) {
            desired.set(x, y);
            releaseDurationMs = ControllerTouchpad.RELEASE_MOTION_MS;
        }
        endDrag();
    }

    void endPadDrag() {
        if (dragging && !busy && lastDragMotionMs != 0
                && SystemClock.uptimeMillis() - lastDragMotionMs > STOPPED_MOTION_MS) {
            // Some views compute fling velocity before giving the tracker ACTION_UP.
            // One new movement sample after the idle gap clears their last moving estimate.
            desired.set(position.x + (position.x > 1 ? -1 : 1), position.y);
            releaseDurationMs = 1;
        }
        endDrag();
    }

    void endDrag() {
        dragging = false;
        if (queued) queuedReleased = true;
        if (!busy && stroke != null) continueDrag();
    }

    void cancelDrag() {
        queued = false;
        endDrag();
    }

    private void continueDrag() {
        if (stroke == null || busy) return;
        boolean moved = !desired.equals(position);
        // Android rejects a stationary continuation with no up event.
        if (dragging && !moved) return;
        Path segment = path(position.x, position.y, desired.x, desired.y);
        position.set(desired);
        int duration = moved ? releaseDurationMs : 1;
        if (dragging) {
            duration = DRAG_SEGMENT_MS;
            lastDragMotionMs = SystemClock.uptimeMillis() + duration;
        }
        send(stroke.continueStroke(segment, 0, duration, dragging), dragging);
    }

    private void send(GestureDescription.StrokeDescription next, boolean continues) {
        GestureDescription.Builder builder = new GestureDescription.Builder();
        if (android.os.Build.VERSION.SDK_INT >= 30) {
            builder.setDisplayId(Display.DEFAULT_DISPLAY);
        }
        GestureDescription gesture = builder.addStroke(next).build();
        busy = true;
        boolean accepted = dispatchGesture(gesture, new GestureResultCallback() {
            @Override public void onCompleted(GestureDescription gesture) {
                busy = false;
                stroke = continues ? next : null;
                if (stroke != null) continueDrag();
                else startQueued();
            }
            @Override public void onCancelled(GestureDescription gesture) {
                busy = dragging = false;
                stroke = null;
                startQueued();
            }
        }, main);
        if (!accepted) {
            busy = dragging = queued = false;
            stroke = null;
        }
    }

    private void startQueued() {
        if (!queued) return;
        queued = false;
        startDrag(queuedStart.x, queuedStart.y, queuedEnd.x, queuedEnd.y);
        if (queuedReleased) endDrag();
    }

    private static Path path(float x, float y, float endX, float endY) {
        Path path = new Path();
        path.moveTo(x, y);
        path.lineTo(endX, endY);
        return path;
    }
}
