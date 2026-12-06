// SPDX-License-Identifier: GPL-3.0-or-later
package org.cv10.mirror;

import android.accessibilityservice.AccessibilityService;
import android.content.Context;
import android.media.AudioManager;
import android.os.Handler;
import android.os.SystemClock;
import android.util.Log;
import android.view.ViewConfiguration;

final class ControllerMouse implements Cv10ControllerLink.Listener, AutoCloseable {
    static final int MIN_PAD_SPEED = 25;
    static final int DEFAULT_PAD_SPEED = 65;
    static final int MAX_PAD_SPEED = 250;
    private static final int REPORT_TIMEOUT_MS = 400;
    private static final int HOME_COMBO_MS = 350;
    private static final int HOME_HOLD_MS = 850;

    private final Cv10ControllerLink link;
    private final MirrorRenderer renderer;
    private final AudioManager audio;
    private final Handler main;
    private final ControllerAim aim = new ControllerAim();
    private final ControllerTouchpad touchpad = new ControllerTouchpad();
    private final TriggerDrag trigger = new TriggerDrag();
    private final int touchSlop, minFlingVelocity;
    private final Runnable timeout = this::checkInputTimeout;
    private final Runnable homeHold = this::holdHome;
    private final Runnable homeTap = () -> globalAction(AccessibilityService.GLOBAL_ACTION_HOME);
    private boolean initialized, homeLong, homeCombo, padActive;
    private boolean triggerEdge;
    private ScreenProjection.Point triggerPoint;
    private boolean lastPadTouched, suppressPad;
    private boolean closed, visible, calibrating, connected, cursorSent, lastEdge, lastPressed, timeoutScheduled;
    private int lastButtons;
    private long lastReportMs;
    private float x = 0.5f, y = 0.5f, lastX, lastY;
    private float padSpeed = DEFAULT_PAD_SPEED / 100f;
    private int width, height, rotation, captureGeneration;
    private Orientation controllerPose;

    ControllerMouse(Context context, String address, MirrorRenderer renderer, Handler main) {
        this.renderer = renderer;
        this.main = main;
        audio = context.getSystemService(AudioManager.class);
        ViewConfiguration viewConfig = ViewConfiguration.get(context);
        touchSlop = viewConfig.getScaledTouchSlop();
        minFlingVelocity = viewConfig.getScaledMinimumFlingVelocity();
        link = new Cv10ControllerLink(context, address, this);
    }

    void source(int width, int height, int rotation, int generation) {
        if (this.width == width && this.height == height && this.rotation == rotation && captureGeneration == generation) return;
        stopPointerGesture();
        this.width = width;
        this.height = height;
        this.rotation = rotation;
        captureGeneration = generation;
    }

    void setCalibration(boolean calibrating) {
        if (this.calibrating == calibrating) return;
        this.calibrating = calibrating;
        reset();
    }

    void setPadSpeed(int percent) {
        padSpeed = (float) Orientation.clamp(percent, MIN_PAD_SPEED, MAX_PAD_SPEED) / 100;
    }

    void setTriggerAngleTenths(int tenths) { trigger.setAngleTenths(tenths); }

    @Override public void onReady(boolean ready) {
        if (closed) return;
        connected = ready;
        Log.i("Cv10Mirror", "CF20 connected=" + ready);
        if (!ready) reset();
    }

    @Override public void onInput(Cv10ControllerLink.Sample sample) {
        if (closed || sample.report == null) return;
        lastReportMs = SystemClock.uptimeMillis();
        if (calibrating || width <= 0 || height <= 0) return;
        if (!timeoutScheduled) timeoutScheduled = main.postAtTime(timeout, lastReportMs + REPORT_TIMEOUT_MS);
        Cv10ControllerReport report = sample.report;
        lastPadTouched = report.isTouched();
        if (!lastPadTouched) suppressPad = false;
        if (!initialized) {
            if (report.buttons != 0) return;
            initialized = true;
            lastButtons = 0;
        }
        int pressed = report.buttons & ~lastButtons;
        int released = lastButtons & ~report.buttons;
        lastButtons = report.buttons;
        if ((pressed & Cv10ControllerReport.HOME) != 0) {
            homeLong = false;
            homeCombo = main.hasCallbacks(homeTap);
            if (homeCombo) main.removeCallbacks(homeTap);
            main.postDelayed(homeHold, HOME_HOLD_MS);
        }
        if ((released & Cv10ControllerReport.HOME) != 0) {
            main.removeCallbacks(homeHold);
            if (!homeLong) {
                if (homeCombo) globalAction(AccessibilityService.GLOBAL_ACTION_RECENTS);
                else main.postDelayed(homeTap, HOME_COMBO_MS);
            }
        }
        if ((pressed & Cv10ControllerReport.BACK) != 0) globalAction(AccessibilityService.GLOBAL_ACTION_BACK);
        if ((pressed & Cv10ControllerReport.VOLUME_UP) != 0) adjust(AudioManager.ADJUST_RAISE);
        if ((pressed & Cv10ControllerReport.VOLUME_DOWN) != 0) adjust(AudioManager.ADJUST_LOWER);

        ScreenProjection.Point pointing = pointAt(report);
        if (pointing == null) {
            if (visible || padActive || trigger.active()) stopPointerGesture();
            suppressPad = lastPadTouched;
            return;
        }
        MouseAccessibility output = MouseAccessibility.connected;
        boolean outside = aim.hasExtension() && aim.pastEdge();
        if (outside && !padActive) {
            if (trigger.dragging() && output != null) output.endDrag();
            trigger.reset();
            suppressPad = lastPadTouched;
            show(pointing);
            publishCursor(report.isPressed(Cv10ControllerReport.TRIGGER | Cv10ControllerReport.CONFIRM));
            return;
        }
        if (lastPadTouched && !suppressPad) {
            if (!padActive) show(pointing);
            dragPad(output, report, sample.arrivalNs);
        } else if (padActive) {
            if (output != null) {
                ScreenProjection.Point release = touchpad.release(sample.arrivalNs, minFlingVelocity);
                if (release == null) output.endPadDrag();
                else output.endPadSwipe(pixelX(release.x()), pixelY(release.y()));
            }
            padActive = false;
            show(pointing);
        } else if (!lastPadTouched) {
            select(output, pressed, released, pointing, report.orientationValid ? controllerPose : null);
        } else {
            show(pointing);
        }
        publishCursor(padActive || report.isPressed(Cv10ControllerReport.TRIGGER | Cv10ControllerReport.CONFIRM));
    }

    String status() {
        if (!connected) return "正在连接，请唤醒 CF20";
        if (calibrating) return "已连接，校准时暂停空鼠";
        if (lastReportMs == 0 || SystemClock.uptimeMillis() - lastReportMs > REPORT_TIMEOUT_MS) return "已连接，等待输入";
        return "已连接并收到输入";
    }

    private void holdHome() {
        homeLong = true;
        if (homeCombo) aim.reset();
        else renderer.recenter();
    }

    private ScreenProjection.Point pointAt(Cv10ControllerReport report) {
        if (report.orientationValid) {
            controllerPose = new Orientation(report.x, report.y, report.z, report.w).normalized();
        }
        ControllerAim.Frame frame = renderer.aimFrame(captureGeneration);
        return controllerPose != null && frame != null ? aim.update(frame, controllerPose) : null;
    }

    private void show(ScreenProjection.Point position) {
        x = (float) position.x();
        y = (float) position.y();
        visible = true;
    }

    private void publishCursor(boolean pressed) {
        boolean edge = !padActive && (trigger.active() && !trigger.dragging() ? triggerEdge : aim.pastEdge());
        if (visible && (!cursorSent || x != lastX || y != lastY || edge != lastEdge || pressed != lastPressed)) {
            cursorSent = true;
            lastX = x;
            lastY = y;
            lastEdge = edge;
            lastPressed = pressed;
            renderer.cursor(captureGeneration, true, x, y, edge, pressed);
        }
    }

    private void select(MouseAccessibility output, int pressed, int released,
                        ScreenProjection.Point pointing, Orientation freshPose) {
        if ((pressed & Cv10ControllerReport.TRIGGER) != 0) {
            trigger.press(controllerPose);
            triggerPoint = pointing;
            triggerEdge = aim.pastEdge();
        }
        if (trigger.active()) {
            int pressX = pixelX(triggerPoint.x()), pressY = pixelY(triggerPoint.y());
            if ((released & Cv10ControllerReport.TRIGGER) != 0) {
                if (output != null) {
                    if (trigger.dragging()) output.endDrag();
                    else output.tap(pressX, pressY);
                }
                trigger.reset();
                show(pointing);
                return;
            }

            int toX = pixelX(pointing.x()), toY = pixelY(pointing.y());
            boolean alreadyDragging = trigger.dragging();
            boolean drag = trigger.update(freshPose, lastReportMs, Math.hypot(toX - pressX, toY - pressY) > touchSlop);
            if (drag && output != null) {
                int fromX = alreadyDragging ? pixelX(x) : pressX;
                int fromY = alreadyDragging ? pixelY(y) : pressY;
                if (fromX != toX || fromY != toY) output.drag(fromX, fromY, toX, toY);
            }
            show(drag ? pointing : triggerPoint);
            return;
        }

        show(pointing);
        if (output != null && (pressed & Cv10ControllerReport.CONFIRM) != 0) output.tap(pixelX(x), pixelY(y));
    }

    private void dragPad(MouseAccessibility output, Cv10ControllerReport report, long sampleNs) {
        boolean start = !padActive;
        int previousX = pixelX(x), previousY = pixelY(y);
        if (start) {
            padActive = true;
            trigger.reset();
            touchpad.start(x, y, report.touchX, report.touchY, width, height, padSpeed, sampleNs);
        } else {
            show(touchpad.move(report.touchX, report.touchY, sampleNs));
        }
        int nextX = pixelX(x), nextY = pixelY(y);
        if (output != null && (start || nextX != previousX || nextY != previousY)) {
            output.drag(previousX, previousY, nextX, nextY);
        }
    }

    private static void globalAction(int action) {
        MouseAccessibility output = MouseAccessibility.connected;
        if (output != null) output.performGlobalAction(action);
    }

    private void adjust(int direction) {
        audio.adjustStreamVolume(AudioManager.STREAM_MUSIC, direction, AudioManager.FLAG_SHOW_UI);
    }
    private int pixelX(double value) { return (int) Math.round(Math.min(width - 2, Math.max(1, value * width))); }
    private int pixelY(double value) { return (int) Math.round(Math.min(height - 2, Math.max(1, value * height))); }

    private void stopPointerGesture() {
        MouseAccessibility output = MouseAccessibility.connected;
        if (output != null && (trigger.dragging() || padActive)) output.cancelDrag();
        suppressPad = lastPadTouched;
        trigger.reset();
        padActive = false;
        visible = cursorSent = false;
        renderer.cursor(captureGeneration, false, x, y, false, false);
    }

    private void checkInputTimeout() {
        timeoutScheduled = false;
        long deadline = lastReportMs + REPORT_TIMEOUT_MS;
        if (SystemClock.uptimeMillis() >= deadline) pauseInput();
        else timeoutScheduled = main.postAtTime(timeout, deadline);
    }

    private void pauseInput() {
        stopPointerGesture();
        main.removeCallbacks(homeHold);
        main.removeCallbacks(homeTap);
        if (timeoutScheduled) {
            main.removeCallbacks(timeout);
            timeoutScheduled = false;
        }
        initialized = false;
        controllerPose = null;
    }

    private void reset() {
        pauseInput();
        aim.reset();
    }

    @Override public void close() {
        closed = true;
        reset();
        link.close();
    }
}
