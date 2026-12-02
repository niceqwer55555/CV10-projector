// SPDX-License-Identifier: GPL-3.0-or-later
package org.cv10.mirror;

import android.accessibilityservice.AccessibilityService;
import android.accessibilityservice.GestureDescription;
import android.graphics.Path;
import android.graphics.PointF;
import android.os.Handler;
import android.os.Looper;
import android.view.Display;
import android.view.accessibility.AccessibilityEvent;

public final class MouseAccessibility extends AccessibilityService {
    static MouseAccessibility connected;
    private final Handler main = new Handler(Looper.getMainLooper());
    private GestureDescription.StrokeDescription stroke;
    private final PointF position = new PointF();
    private final PointF desired = new PointF();
    private boolean busy, dragging;

    @Override protected void onServiceConnected() { connected = this; }
    @Override public void onAccessibilityEvent(AccessibilityEvent event) {}
    @Override public void onInterrupt() { endDrag(); }

    @Override public void onDestroy() {
        if (connected == this) connected = null;
        super.onDestroy();
    }

    void tap(float x, float y) {
        if (!busy && stroke == null) send(new GestureDescription.StrokeDescription(path(x, y, x, y), 0, 36), false);
    }

    void scroll(float x, float y, float xEnd, float yEnd) {
        if (!busy && stroke == null) send(new GestureDescription.StrokeDescription(path(x, y, xEnd, yEnd), 0, 160), false);
    }

    void drag(float x, float y, float toX, float toY) {
        desired.set(toX, toY);
        if (dragging) return;
        if (busy || stroke != null) return;
        dragging = true;
        position.set(toX, toY);
        send(new GestureDescription.StrokeDescription(path(x, y, toX, toY), 0, 44, true), true);
    }

    void endDrag() {
        dragging = false;
        if (!busy && stroke != null) continueDrag();
    }

    private void continueDrag() {
        if (stroke == null || busy) return;
        float x = dragging ? desired.x : position.x;
        float y = dragging ? desired.y : position.y;
        Path segment = path(position.x, position.y, x, y);
        position.set(x, y);
        send(stroke.continueStroke(segment, 0, dragging ? 48 : 18, dragging), dragging);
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
            }
            @Override public void onCancelled(GestureDescription gesture) {
                busy = dragging = false;
                stroke = null;
            }
        }, main);
        if (!accepted) {
            busy = dragging = false;
            stroke = null;
        }
    }

    private static Path path(float x, float y, float endX, float endY) {
        Path path = new Path();
        path.moveTo(x, y);
        if (x == endX && y == endY) path.lineTo(x + 0.25f, y);
        path.lineTo(endX, endY);
        return path;
    }
}
