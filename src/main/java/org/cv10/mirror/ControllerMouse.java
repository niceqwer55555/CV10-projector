// SPDX-License-Identifier: GPL-3.0-or-later
package org.cv10.mirror;

import android.accessibilityservice.AccessibilityService;
import android.content.Context;
import android.media.AudioManager;
import android.os.Handler;
import android.os.SystemClock;
import android.util.Log;

final class ControllerMouse implements Cv10ControllerLink.Listener, AutoCloseable {
    private final Cv10ControllerLink link;
    private final MirrorRenderer renderer;
    private final AudioManager audio;
    private final Handler main;
    private final Runnable timeout = () -> reset(true);
    private final Runnable homeHold = this::recenter;
    private void recenter() {
        homeLong = true;
        anchor = null;
        renderer.recenter();
    }
    private Orientation anchor;
    private boolean initialized, triggerDown, dragging, homeLong, padActive, closed, visible, calibrating, connected;
    private int lastButtons, touchY;
    private long lastScroll, lastReportMs, lastDebugMs;
    private float x = 0.5f, y = 0.5f, pressX, pressY;
    private int width, height;
    private int rotation;

    ControllerMouse(Context context, String address, MirrorRenderer renderer, Handler main) {
        this.renderer = renderer;
        this.main = main;
        audio = context.getSystemService(AudioManager.class);
        link = new Cv10ControllerLink(context, address, this);
    }

    void source(int width, int height, int rotation) {
        if (this.width == width && this.height == height && this.rotation == rotation) return;
        reset(false);
        this.width = width;
        this.height = height;
        this.rotation = rotation;
    }

    void setCalibration(boolean calibrating) {
        if (this.calibrating == calibrating) return;
        this.calibrating = calibrating;
        reset(true);
    }

    @Override public void onReady(boolean ready) {
        if (closed) return;
        connected = ready;
        Log.i("Cv10Mirror", "CF20 connected=" + ready);
        if (!ready) reset(true);
    }

    @Override public void onInput(Cv10ControllerLink.Sample sample) {
        if (closed || sample.report == null) return;
        lastReportMs = SystemClock.uptimeMillis();
        if (calibrating || width <= 0 || height <= 0) return;
        main.removeCallbacks(timeout);
        main.postDelayed(timeout, 300);
        Cv10ControllerReport report = sample.report;
        long nowDebug = SystemClock.uptimeMillis();
        if (nowDebug - lastDebugMs >= 2000) {
            lastDebugMs = nowDebug;
            Log.i("Cv10Mirror", "CF20 input raw=0x" + Integer.toHexString(report.rawButtons)
                    + " buttons=0x" + Integer.toHexString(report.buttons)
                    + " init=" + initialized + " orient=" + report.orientationValid
                    + " a11y=" + (MouseAccessibility.connected != null)
                    + " w/h=" + width + "x" + height);
        }
        if (!initialized) {
            if (report.buttons != 0) return;
            initialized = true;
            lastButtons = 0;
            Log.i("Cv10Mirror", "CF20 input gate passed, pointer active");
        }
        updatePointer(report);
        MouseAccessibility output = MouseAccessibility.connected;
        int pressed = report.buttons & ~lastButtons;
        int released = lastButtons & ~report.buttons;
        lastButtons = report.buttons;
        if ((pressed & Cv10ControllerReport.HOME) != 0) {
            homeLong = false;
            main.postDelayed(homeHold, 850);
        }
        if ((released & Cv10ControllerReport.HOME) != 0) {
            main.removeCallbacks(homeHold);
            if (!homeLong && output != null) output.performGlobalAction(AccessibilityService.GLOBAL_ACTION_HOME);
        }
        if ((pressed & Cv10ControllerReport.BACK) != 0 && output != null) {
            output.performGlobalAction(AccessibilityService.GLOBAL_ACTION_BACK);
        }
        if ((pressed & Cv10ControllerReport.VOLUME_UP) != 0) adjust(AudioManager.ADJUST_RAISE);
        if ((pressed & Cv10ControllerReport.VOLUME_DOWN) != 0) adjust(AudioManager.ADJUST_LOWER);
        if (output == null) return;
        select(output, pressed, released);
        scroll(output, report);
    }

    String status() {
        if (!connected) return "正在连接，请唤醒 CF20";
        if (calibrating) return "已连接，校准时暂停空鼠";
        if (lastReportMs == 0 || SystemClock.uptimeMillis() - lastReportMs > 300) return "已连接，等待输入";
        return "已连接并收到输入";
    }

    private void updatePointer(Cv10ControllerReport report) {
        if (!report.orientationValid) return;
        Orientation pose = new Orientation(report.x, report.y, report.z, report.w).normalized();
        if (anchor == null) {
            anchor = pose;
            x = y = 0.5f;
        }
        Orientation local = anchor.inverse().times(pose);
        float targetX = bound(0.5 - local.yaw() / Math.toRadians(42));
        float targetY = bound(0.5 - local.pitch() / Math.toRadians(32));
        float nextX = Math.abs(targetX - x) > 0.0015 ? x + 0.28f * (targetX - x) : x;
        float nextY = Math.abs(targetY - y) > 0.0015 ? y + 0.28f * (targetY - y) : y;
        if (!visible || nextX != x || nextY != y) {
            x = nextX;
            y = nextY;
            visible = true;
            renderer.cursor(true, x, y);
        }
    }

    private void select(MouseAccessibility output, int pressed, int released) {
        if ((pressed & Cv10ControllerReport.TRIGGER) != 0) {
            triggerDown = true;
            pressX = pixelX(x);
            pressY = pixelY(y);
        }
        if (triggerDown && (released & Cv10ControllerReport.TRIGGER) != 0) {
            if (dragging) output.endDrag();
            else output.tap(pixelX(x), pixelY(y));
            triggerDown = dragging = false;
            return;
        }
        if (triggerDown && (dragging || Math.hypot(pixelX(x) - pressX, pixelY(y) - pressY) > 16)) {
            dragging = true;
            output.drag(pressX, pressY, pixelX(x), pixelY(y));
        }
        if ((pressed & Cv10ControllerReport.CONFIRM) != 0 && !triggerDown) output.tap(pixelX(x), pixelY(y));
    }

    private void scroll(MouseAccessibility output, Cv10ControllerReport report) {
        if (!report.isTouched() || triggerDown) {
            padActive = false;
            return;
        }
        int delta = report.touchY - touchY;
        if (!padActive) {
            padActive = true;
            touchY = report.touchY;
            return;
        }
        long now = SystemClock.uptimeMillis();
        if (Math.abs(delta) >= 28 && now - lastScroll >= 180) {
            float from = (float) Orientation.clamp(y, 0.35, 0.65);
            float to = from + Math.copySign(0.27f, delta);
            output.scroll(pixelX(x), pixelY(from), pixelX(x), pixelY(to));
            touchY = report.touchY;
            lastScroll = now;
        }
    }

    private void adjust(int direction) { audio.adjustStreamVolume(AudioManager.STREAM_MUSIC, direction, 0); }
    private float pixelX(float value) { return Math.min(width - 2, Math.max(1, value * width)); }
    private float pixelY(float value) { return Math.min(height - 2, Math.max(1, value * height)); }
    private static float bound(double value) { return (float) Orientation.clamp(value, 0.004, 0.996); }

    private void reset(boolean hide) {
        MouseAccessibility output = MouseAccessibility.connected;
        if (output != null) output.endDrag();
        main.removeCallbacks(homeHold);
        main.removeCallbacks(timeout);
        initialized = triggerDown = dragging = padActive = false;
        anchor = null;
        if (hide) {
            visible = false;
            renderer.cursor(false, x, y);
        }
    }

    @Override public void close() {
        closed = true;
        reset(true);
        link.close();
    }
}
