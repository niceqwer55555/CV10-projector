// SPDX-License-Identifier: GPL-3.0-or-later
package org.cv10.mirror;

import java.nio.FloatBuffer;
import java.nio.ShortBuffer;

/** Checks panel conventions and the inverse projection without an Android device. */
public final class OpticsCheck {
    public static void main(String[] args) {
        FloatBuffer left = Optics.mesh(0), right = Optics.mesh(1);
        check(left.remaining() == Optics.VERTICES * 8, "left vertex count");
        check(right.remaining() == Optics.VERTICES * 8, "right vertex count");
        check(left.get(0) == -1 && left.get(1) == -1, "left physical orientation");
        check(right.get(0) == 1 && right.get(1) == 1, "right physical orientation");
        check(Optics.STEPS == 32, "stock mesh spacing");
        ShortBuffer indices = Optics.stripIndices();
        checkStockTriangles(left, indices);
        checkStockTriangles(right, indices);
        FloatBuffer uv = FloatBuffer.allocate(2);
        Optics.uv(uv, 0, 1, 0.5, 0.5);
        check(uv.get(0) > 0.5 && uv.get(1) == 0.5f, "left optical center bias");
        uv.clear();
        Optics.uv(uv, 1, 1, 0.5, 0.5);
        check(uv.get(0) == 0.5f && uv.get(1) < 0.5, "right optical center bias");
        checkControlPoints();
        checkControlPointUndo();
        checkSurround();
        checkViewOptions();
        controllerButtonFlags();
        stationaryTouchDoesNotRepeatMovement();
        touchpadReturnsToContactOriginAfterClipping();
        touchpadContinuesOnlyRecentSwipesOnRelease();
        touchpadFlingSurvivesBatchedReportsAndScreenEdges();
        triggerDragRequiresSustainedAimMotion();
        triggerDragUsesConfiguredAngle();
        controllerAim();
        controllerAimAcrossLayouts();
        controllerAimInAmbientLight();
        ambientWidthModes();
        floatingStaysUntilRecentered();
        check(close(Optics.screenExtent(0), 0.4) && close(Optics.screenExtent(86), 0.86)
                && close(Optics.screenExtent(110), 1.0), "screen size bounds and default");

        rollFromFiveToFortyFive();
        rollDuringContinuousMotion();
        perspectiveAndTrackingLoss();
        returnSpeedScalesTime();
        returnDelayStartsAfterMoving();
        smallMovementsDoNotRestartReturn();
        System.out.println("CV10 optics, surround, follow, floating, controller aim, touchpad and trigger checks passed");
    }

    private static void checkStockTriangles(FloatBuffer strip, ShortBuffer indices) {
        int triangles = 0;
        check(indices.remaining() == Optics.STRIP_INDICES, "indexed strip length");
        for (int i = 2; i < indices.limit(); i++) {
            int a = indices.get(i - 2) * 8, b = indices.get(i - 1) * 8, c = indices.get(i) * 8;
            float abX = strip.get(b) - strip.get(a), abY = strip.get(b + 1) - strip.get(a + 1);
            float acX = strip.get(c) - strip.get(a), acY = strip.get(c + 1) - strip.get(a + 1);
            float area = abX * acY - abY * acX;
            if (area == 0) continue;
            check(area * ((i & 1) == 0 ? 1 : -1) == -2f / (Optics.STEPS * Optics.STEPS),
                    "strip triangles retain their physical size and winding");
            float diagonal = Math.max(abX * abY, Math.max(acX * acY, (acX - abX) * (acY - abY)));
            check(diagonal == 2f / (Optics.STEPS * Optics.STEPS),
                    "triangles share the stock panel-space diagonal");
            triangles++;
        }
        check(triangles == 2 * Optics.STEPS * Optics.STEPS, "degenerate joins add no visible triangles");
    }

    private static void checkControlPoints() {
        for (int side : new int[]{3, 5}) {
            ControlPointCalibration stockField = ControlPointCalibration.FACTORY.resize(side);
            int nose = stockField.center() + side / 2;
            ControlPointCalibration adjusted = stockField.withPoint(nose, -50, 35)
                    .withPoint(stockField.center(), 12, -16);
            check(ControlPointCalibration.decode(adjusted.encode()).equals(adjusted),
                    "control-point profiles preserve the grid size and both axes");
            check(adjusted.offset(adjusted.center(), 0) == 12, "the central control point can move");
            ControlPointCalibration resized = adjusted.resize(side == 3 ? 5 : 3);
            check(resized.offset(resized.center(), 0) == 12 && resized.offset(resized.center(), 1) == -16,
                    "switching grid sizes retains shared control-point values");
            check(ControlPointCalibration.decode(resized.encode()).equals(resized),
                    "resampling preserves the valid offset bounds");
            try {
                ControlPointCalibration.decode(adjusted.encode().strip() + ",0");
                throw new AssertionError("corrupt control-point file was accepted");
            } catch (IllegalArgumentException expected) {
                // Wrong number of offsets.
            }

            double[] value = new double[2];
            adjusted.displacement(1, 0.5, value);
            check(close(value[0], -0.05) && close(value[1], 0.035), "the nasal point moves left and down");
            ControlPointCalibration mirrored = adjusted.mirrored();
            int otherNose = adjusted.mirrorPoint(nose);
            check(otherNose == side * (side / 2) && mirrored.offset(otherNose, 0) == 50
                            && mirrored.offset(otherNose, 1) == 35 && mirrored.mirrored().equals(adjusted),
                    "the other eye mirrors the column and horizontal offset, and shares the vertical offset");
            mirrored.inverse(0.05, 0.535, value);
            check(close(value[0], 0) && close(value[1], 0.5), "mirrored nasal point samples its original position");
            for (int row = -2; row <= 22; row++) {
                for (int column = -2; column <= 22; column++) {
                    double u = column / 20.0, v = row / 20.0;
                    adjusted.displacement(u, v, value);
                    adjusted.inverse(u + value[0], v + value[1], value);
                    check(close(value[0], u) && close(value[1], v), "2D warp is invertible across both axes");
                }
            }

            for (int eye = 0; eye < 2; eye++) {
                FloatBuffer stock = Optics.mesh(eye), combined = Optics.mesh(eye);
                Optics.fillMesh(combined, eye, eye == 0 ? adjusted : mirrored);
                boolean changedU = false, changedV = false;
                for (int i = 0; i < stock.limit(); i += 8) {
                    check(stock.get(i) == combined.get(i) && stock.get(i + 1) == combined.get(i + 1),
                            "control points keep the stock panel geometry");
                    for (int channel = 2; channel < 8; channel += 2) {
                        changedU |= stock.get(i + channel) != combined.get(i + channel);
                        changedV |= stock.get(i + channel + 1) != combined.get(i + channel + 1);
                    }
                }
                check(changedU && changedV, "the combined RGB mesh adjusts both axes");
                Optics.fillMesh(combined, eye, stockField);
                check(stock.equals(combined), "the Huawei preset restores the stock UVs exactly");
            }
        }

        ControlPointCalibration legacy = ControlPointCalibration.FACTORY.withPoint(14, 30, 25);
        check(ControlPointCalibration.decodeLegacy(legacy.encode().split("\n")[2]).equals(legacy),
                "5×5 control points migrate from the previous preview");
        check(ControlPointCalibration.FACTORY.withPoint(14, 80, 0).offset(14, 0) == 65,
                "large isolated movements are limited by their neighbors");
    }

    private static void checkControlPointUndo() {
        ControlPointDraft draft = new ControlPointDraft(ControlPointCalibration.FACTORY);
        for (int value = 1; value <= 24; value++) {
            ControlPointCalibration before = draft.field();
            draft.preview(before.withPoint(12, value, value));
            draft.commit(before);
        }
        for (int step = 0; step < 20; step++) {
            check(draft.canUndo(), "the last 20 operations can be undone");
            draft.undo();
        }
        check(!draft.canUndo() && draft.field().offset(12, 0) == 4, "older undo steps expire");
        ControlPointCalibration before = draft.field();
        draft.preview(before.withPoint(12, -20, 30));
        draft.preview(before);
        draft.commit(before);
        check(!draft.canUndo(), "a gesture returning to its original position does not consume an undo step");
        draft.preview(before.resize(3));
        draft.commit(before);
        check(draft.undo().equals(before), "undo restores both grid size and offsets");
        check(!new ControlPointDraft(draft.field()).canUndo(), "a new editing session has no undo history");
    }

    private static void checkSurround() {
        check(ScreenProjection.clampAngle(-1) == 0 && ScreenProjection.clampAngle(200) == 90,
                "surround angle stays within the slider limits");
        double tangentSpan = 2 * Optics.HALF_FOV;
        for (float aspect : new float[]{0.4f, 1, 2.5f}) {
            for (float extent : new float[]{0.4f, 0.86f, 1}) {
                ScreenProjection flat = ScreenProjection.fit(extent, aspect, 0);
                check(flat.halfAngle() == 0 && close(flat.width() / flat.height(), aspect),
                        "flat fit preserves portrait and landscape ratios");
                for (int degrees : new int[]{1, 60, 90}) {
                    ScreenProjection curve = ScreenProjection.fit(extent, aspect, degrees);
                    double radius = 1 / (double) curve.inverseRadius();
                    double arc = radius * 2 * curve.halfAngle() / tangentSpan;
                    check(close(arc / curve.curvedHeight(), aspect), "the unwrapped image keeps its aspect ratio");
                    double edgeDepth = 1 - radius * (1 - Math.cos(curve.halfAngle()));
                    check(edgeDepth > 0 && edgeDepth < 1, "both sides curve towards the viewer");
                    check(close(curve.curvedHeight() / edgeDepth, flat.height()),
                            "the closer corners still fit the original view height");
                    check(close(radius * Math.sin(curve.halfAngle()) / (edgeDepth * tangentSpan), curve.edgeX()),
                            "the shader's horizontal clipping limit matches the arc endpoints");
                    for (double targetU : new double[]{0.01, 0.2, 0.5, 0.8, 0.99}) {
                        // Project a content point onto the cylinder, then apply the shader's inverse.
                        double angle = (targetU - 0.5) * 2 * curve.halfAngle();
                        double depth = 1 - radius * (1 - Math.cos(angle));
                        double x = radius * Math.sin(angle) / depth;
                        double targetV = 0.23;
                        double y = (targetV - 0.5) * curve.curvedHeight() / depth;
                        double q = curve.inverseRadius();
                        double bend = (2 - q) * x * x;
                        double hit = (1 + bend / (1 + Math.sqrt(1 + q * bend))) / (1 + x * x);
                        double u = 0.5 + Math.atan2(q * x * hit, 1 + q * (hit - 1)) / (2 * curve.halfAngle());
                        double v = 0.5 + y * hit / curve.curvedHeight();
                        check(close(u, targetU) && close(v, targetV), "content and CF20 cursor share a UV");
                    }
                }
            }
        }
    }

    private static void checkViewOptions() {
        check(close(ScreenProjection.extent(63, 93, 823, 1920), 0.63)
                && close(ScreenProjection.extent(63, 93, 1920, 823), 0.93),
                "the captured source dimensions select the orientation's saved size");
        check(ScreenProjection.inverseDistance(0) == 0 && ScreenProjection.inverseDistance(17) == 0,
                "original and unsupported distances leave calibration and legacy viewing unchanged");
        check(close(ScreenProjection.verticalOffset(12, -26, 823, 1920), -0.12)
                && close(ScreenProjection.verticalOffset(12, -26, 1920, 823), 0.26),
                "height offset selects the saved orientation and raises the image for positive values");
        check(close(ScreenProjection.verticalOffset(100, -100, 823, 1920), -0.30)
                && close(ScreenProjection.verticalOffset(100, -100, 1920, 823), 0.30),
                "height offset stays within the slider limits");
        float near = ScreenProjection.inverseDistance(2);
        check(close(near, 0.5) && close(ScreenProjection.inverseDistance(4), near / 2)
                && close(ScreenProjection.inverseDistance(8), near / 4),
                "the same apparent size uses less binocular disparity at larger distances");
    }

    private static void controllerButtonFlags() {
        byte[] packet = new byte[Cv10ControllerReport.SIZE];
        packet[0] = (byte) 0xc0;
        check(Cv10ControllerReport.decode(packet).buttons == 0,
                "CF20 idle status flags leave all physical buttons released");
        for (int mask = Cv10ControllerReport.TRIGGER; mask <= Cv10ControllerReport.BACK; mask <<= 1) {
            packet[0] = (byte) (0xc0 | mask);
            check(Cv10ControllerReport.decode(packet).buttons == mask,
                    "CF20 status flags preserve each physical button");
        }
    }

    private static void triggerDragRequiresSustainedAimMotion() {
        TriggerDrag trigger = new TriggerDrag();
        trigger.setAngleTenths(20);
        Orientation initial = Orientation.fromYawPitch(Math.toRadians(20), Math.toRadians(-5));
        Orientation jitter = initial.times(Orientation.fromYawPitch(Math.toRadians(0.9), Math.toRadians(-1.1)));
        Orientation deliberate = initial.times(Orientation.fromYawPitch(Math.toRadians(3), 0));
        trigger.press(initial);
        for (int time = 0; time <= 200; time += 10) {
            check(!trigger.update(jitter, time, true), "mild trigger movement remains a click");
        }
        check(!trigger.update(initial.times(roll(15)), 210, true), "rolling the grip does not change the aim");
        check(!trigger.update(deliberate, 220, true) && !trigger.update(jitter, 260, true),
                "a brief bump does not start a drag");
        check(!trigger.update(deliberate, 270, true) && !trigger.update(null, 310, true),
                "invalid tracking breaks the sustained motion interval");
        check(!trigger.update(deliberate, 320, false), "drag also needs screen movement past Android touch slop");
        check(!trigger.update(deliberate, 330, true) && !trigger.update(deliberate, 374, true),
                "drag waits for sustained motion");
        check(trigger.update(deliberate, 375, true), "sustained aiming starts a drag");
        check(trigger.update(initial, 390, false), "returning toward the start continues an active drag");
        trigger.reset();
        check(!trigger.active() && !trigger.dragging() && !trigger.update(deliberate, 400, true),
                "releasing clears the trigger gesture");
    }

    private static void triggerDragUsesConfiguredAngle() {
        check(TriggerDrag.clampAngleTenths(-1) == 0 && TriggerDrag.clampAngleTenths(25) == 20,
                "configured trigger angle is bounded to 0–2 degrees");
        TriggerDrag trigger = new TriggerDrag();
        Orientation initial = Orientation.IDENTITY;
        Orientation smallMove = Orientation.fromYawPitch(Math.toRadians(0.75), 0);

        check(TriggerDrag.DEFAULT_ANGLE_TENTHS == 6, "the default trigger angle is 0.6 degrees");
        trigger.press(initial);
        trigger.setAngleTenths(5);
        check(!trigger.update(smallMove, 0, true), "configured angle still requires sustained motion");
        check(trigger.update(smallMove, 45, true), "0.75 degrees clears a configured 0.5-degree threshold");
        trigger.setAngleTenths(20);
        check(trigger.update(initial, 60, false), "adjusting the setting preserves an active drag");

        trigger.press(initial);
        check(!trigger.update(smallMove, 80, true) && !trigger.update(smallMove, 130, true),
                "the same motion remains below the 2-degree threshold");
        trigger.setAngleTenths(0);
        check(!trigger.update(initial, 140, true), "zero degrees retains the duration threshold");
        check(!trigger.update(initial, 200, false), "zero degrees still requires Android touch slop");
        check(!trigger.update(initial, 210, true) && trigger.update(initial, 255, true),
                "zero degrees disables the angular threshold only");
    }

    private static void stationaryTouchDoesNotRepeatMovement() {
        int position = 110;
        for (int input = 111; input <= 140; input++) {
            position = Cv10ControllerReport.stableTouchCoordinate(position, input);
        }
        check(position == 137, "slow touchpad motion passes through the noise band");
        for (int repeat = 0; repeat < 500; repeat++) {
            int held = Cv10ControllerReport.stableTouchCoordinate(position, 140);
            check(held == position, "a fixed touchpad coordinate cannot repeat the earlier swipe");
        }
        position = Cv10ControllerReport.stableTouchCoordinate(position, 142);
        check(position == 139, "residual movement after stopping is bounded by the sensor variation");
        for (int repeat = 0; repeat < 500; repeat++) {
            int held = Cv10ControllerReport.stableTouchCoordinate(position, 138 + repeat % 5);
            check(held == position, "stationary sensor jitter cannot oscillate the touch point");
        }
        check(Cv10ControllerReport.stableTouchCoordinate(position, 128) == 131, "deliberate movement back can resume");

        byte[] packet = new byte[Cv10ControllerReport.SIZE];
        packet[15] = (byte) 240;
        Cv10ControllerReport touch = Cv10ControllerReport.decode(packet);
        check(touch.isTouched() && touch.buttons == 0 && touch.touchX == 240,
                "touchpad contact without a physical button is still a touch");
        packet[15] = 0;
        check(!Cv10ControllerReport.decode(packet).isTouched(), "lifting the finger ends contact");
    }

    private static void touchpadReturnsToContactOriginAfterClipping() {
        ControllerTouchpad pad = new ControllerTouchpad();
        ScreenProjection.Point origin = new ScreenProjection.Point(0.9, 0.1);
        long time = 0;
        pad.start(origin.x(), origin.y(), 100, 130, 1920, 1080, 2.5f, time);
        for (int repeated = 0; repeated < 100; repeated++) {
            ScreenProjection.Point clipped = pad.move(230, 20, time += 10_000_000);
            check(close(clipped.x(), 1 - 27.0 / 1920) && close(clipped.y(), 27.0 / 1080),
                    "large motion clips with room for a release near both screen edges");
            ScreenProjection.Point inside = pad.move(106, 124, time += 10_000_000);
            check(inside.x() > origin.x() && inside.x() < 1
                    && inside.y() < origin.y() && inside.y() > 0, "reversing continues from the same anchor");
            check(pad.move(100, 130, time += 10_000_000).equals(origin), "repeated edge swipes leave no drift at the contact origin");
            check(pad.move(102, 128, time += 10_000_000).equals(origin), "contact jitter stays at the origin");
        }

        ScreenProjection.Point next = new ScreenProjection.Point(0.2, 0.7);
        pad.start(next.x(), next.y(), 40, 160, 1080, 1920, 0.8f, time);
        check(pad.move(40, 160, time += 10_000_000).equals(next), "new portrait contact starts at the current aim");
        ScreenProjection.Point moved = pad.move(90, 120, time += 10_000_000);
        check(moved.x() > next.x() && moved.y() < next.y(), "touch remains responsive after a layout change");
        check(pad.move(40, 160, time + 10_000_000).equals(next), "new contact returns to its own anchor");
    }

    private static void touchpadContinuesOnlyRecentSwipesOnRelease() {
        ControllerTouchpad pad = new ControllerTouchpad();
        pad.start(0.4, 0.6, 70, 150, 1080, 1920, 0.8f, 0);
        pad.move(82, 138, 16_000_000);
        ScreenProjection.Point last = pad.move(94, 126, 32_000_000);
        for (int i = 1; i <= 9; i++) {
            check(pad.move(94, 126, (32 + i * 10) * 1_000_000L).equals(last),
                    "repeated CF20 coordinates stay stationary while the pad reports contact");
        }
        ScreenProjection.Point release = pad.release(129_000_000, 100);
        check(release != null && release.x() > last.x() && release.y() < last.y(),
                "fast diagonal release continues in the last motion direction");
        check(Math.hypot((release.x() - last.x()) * 1080, (release.y() - last.y()) * 1920) <= 27.001,
                "release travel is bounded");
        check(pad.release(182_000_000, 100) == null, "an intentional hold times out the swipe velocity");
        for (int i = 10; i <= 13; i++) pad.move(94, 126, (32 + i * 10) * 1_000_000L);
        check(pad.release(167_000_000, 100) == null, "additional held reports cancel the fling inside the grace period");

        pad.start(0.4, 0.6, 70, 150, 1080, 1920, 0.8f, 0);
        pad.move(82, 138, 16_000_000);
        pad.move(94, 126, 32_000_000);
        pad.move(83, 136, 48_000_000);
        check(pad.release(56_000_000, 100) == null, "an abrupt reversal does not reuse the swipe velocity");
        pad.start(0.5, 0.5, 70, 70, 1920, 1080, 0.25f, 0);
        pad.move(74, 70, 25_000_000);
        pad.move(75, 70, 50_000_000);
        check(pad.release(55_000_000, 100) == null, "slow drag releases at the last touch point");
        pad.start(0.5, 0.5, 70, 70, 1920, 1080, 0.8f, 100_000_000);
        check(pad.release(115_000_000, 100) == null, "the next touch cannot inherit a previous swipe");
    }

    private static void touchpadFlingSurvivesBatchedReportsAndScreenEdges() {
        ControllerTouchpad pad = new ControllerTouchpad();
        pad.start(0.46, 0.36, 141, 178, 1080, 2520, 0.65f, 0);
        pad.move(142, 170, 15_000_000);
        pad.move(147, 154, 30_000_000);
        pad.move(154, 131, 41_000_000);
        pad.move(160, 105, 44_000_000);
        ScreenProjection.Point last = pad.move(164, 80, 60_000_000);
        for (int i = 1; i <= 9; i++) pad.move(164, 80, (60 + i * 10) * 1_000_000L);
        ScreenProjection.Point release = pad.release(157_000_000, 150);
        check(release != null && release.x() > last.x() && release.y() < last.y(),
                "bunched Bluetooth reports do not discard the observed swipe");

        pad.start(0.45, 0.07, 122, 210, 1080, 2520, 0.65f, 0);
        pad.move(122, 190, 10_000_000);
        pad.move(122, 140, 24_000_000);
        ScreenProjection.Point edge = pad.move(122, 120, 36_000_000);
        ScreenProjection.Point edgeRelease = pad.release(135_000_000, 150);
        check(close(edge.y(), 27.0 / 2520) && edgeRelease != null && edgeRelease.y() < edge.y(),
                "a fling approaching an edge still has room for its last touch samples");
    }

    private static void controllerAim() {
        Orientation zero = Orientation.IDENTITY;
        double angle = Math.toRadians(5);
        for (float aspect : new float[]{0.4f, 1f, 2.5f}) {
            ScreenProjection flat = ScreenProjection.fit(0.86f, aspect, 0);
            ControllerAim.Frame plane = new ControllerAim.Frame(flat, 0f, null, zero, ScreenProjection.Margin.NONE);
            ControllerAim aim = new ControllerAim();
            aim.update(plane, zero);
            ScreenProjection.Point x = aim.update(plane, Orientation.fromYawPitch(-angle, 0));
            ScreenProjection.Point y = aim.update(plane, Orientation.fromYawPitch(0, -angle));
            double expected = Math.tan(angle) / (2 * Optics.HALF_FOV);
            check(close((x.x() - 0.5) * flat.width(), expected) && close((y.y() - 0.5) * flat.height(), expected),
                    "the same absolute horizontal and vertical angle has the same tangent displacement");
            for (int curvature : new int[]{0, 1, 26, 90}) {
                ScreenProjection screen = ScreenProjection.fit(0.65f, aspect, curvature);
                for (float offset : new float[]{-0.3f, 0, 0.3f}) {
                    ControllerAim.Frame frame = new ControllerAim.Frame(screen, offset, null, zero, ScreenProjection.Margin.NONE);
                    aim.reset();
                    aim.update(frame, screen.aimAt(new ScreenProjection.Point(0.5, 0.5), offset));
                    for (ScreenProjection.Point point : new ScreenProjection.Point[]{
                            new ScreenProjection.Point(0.08, 0.12), new ScreenProjection.Point(0.91, 0.9)}) {
                        ScreenProjection.Point result = aim.update(frame, screen.aimAt(point, offset));
                        check(close(result.x(), point.x()) && close(result.y(), point.y()),
                                "the aim ray uses the same plane or cylinder with the current height offset");
                    }
                }
            }
        }

        ScreenProjection flat = ScreenProjection.fit(0.8f, 1, 0);
        ControllerAim.Frame plane = new ControllerAim.Frame(flat, 0, zero, zero, ScreenProjection.Margin.NONE);
        ControllerAim aim = new ControllerAim();
        aim.update(plane, zero);
        Orientation outside = Orientation.towards(Optics.TANGENT_SPAN * 0.8, Optics.TANGENT_SPAN * 0.4);
        ScreenProjection.Point edge = aim.update(plane, outside);
        check(aim.pastEdge() && close(edge.x(), 1) && close(edge.y(), 0.75), "freeze at diagonal exit");
        check(aim.update(plane, Orientation.towards(-1, -1)).equals(edge) && aim.pastEdge(),
                "outside motion must not slide the cursor along an edge");
        check(aim.update(plane, Orientation.fromYawPitch(Math.PI, 0)).equals(edge) && aim.pastEdge(),
                "a backward ray remains outside");
        check(close(aim.update(plane, zero).x(), 0.5) && !aim.pastEdge(), "re-entry releases the cursor");

        aim.reset();
        check(close(aim.update(plane, outside).x(), 0.5), "manual pointing reset centres the current hand direction");

        aim.reset();
        aim.update(plane, zero);
        Orientation head = Orientation.fromYawPitch(angle, 0);
        ControllerAim.Frame anchored = new ControllerAim.Frame(flat, 0, head, head, ScreenProjection.Margin.NONE);
        check(close(aim.update(anchored, zero).x(), 0.5), "head rotation does not move a stationary hand on an anchored screen");
    }

    private static void controllerAimAcrossLayouts() {
        Orientation zero = Orientation.IDENTITY;
        for (int curvature : new int[]{0, 26, 90}) {
            ScreenProjection portrait = ScreenProjection.fit(0.42f, 0.45f, curvature);
            ScreenProjection landscape = ScreenProjection.fit(0.9f, 2.25f, curvature);
            float portraitOffset = -0.06f, landscapeOffset = 0.025f;
            ControllerAim.Frame tall = new ControllerAim.Frame(portrait, portraitOffset, null, zero, ScreenProjection.Margin.NONE);
            ControllerAim.Frame wide = new ControllerAim.Frame(landscape, landscapeOffset, null, zero, ScreenProjection.Margin.NONE);
            ScreenProjection.Point center = new ScreenProjection.Point(0.5, 0.5);
            Orientation start = portrait.aimAt(center, portraitOffset);
            ControllerAim aim = new ControllerAim();
            aim.update(tall, start);

            double x = 0.05, y = -0.02;
            Orientation hand = Orientation.towards(x * Optics.TANGENT_SPAN, y * Optics.TANGENT_SPAN);
            ScreenProjection.Point portraitPoint = aim.update(tall, hand);
            ScreenProjection.Point landscapePoint = aim.update(wide, hand);
            ScreenProjection.Point expected = landscape.projectAim(x, y, landscapeOffset);
            check(close(landscapePoint.x(), expected.x()) && close(landscapePoint.y(), expected.y())
                    && !close(landscapePoint.x(), portraitPoint.x()), "same ray uses the new screen size and height offset");
            check(aim.update(tall, hand).equals(portraitPoint), "rotating back preserves the original aim");

            Orientation outsidePortrait = Orientation.towards(0.24 * Optics.TANGENT_SPAN, 0);
            check(close(aim.update(tall, outsidePortrait).x(), 1) && aim.pastEdge(), "portrait locks at its right edge");
            check(aim.update(wide, outsidePortrait).x() < 1 && !aim.pastEdge(), "wider screen contains the same ray");
            ScreenProjection.Point edge = aim.update(tall, outsidePortrait);
            check(close(edge.x(), 1) && aim.pastEdge(), "returning to portrait uses the new right edge");
            check(aim.update(tall, Orientation.towards(0.26 * Optics.TANGENT_SPAN, 0.2)).equals(edge),
                    "out-of-bounds motion preserves the recalculated edge");

            Orientation trackedHead = Orientation.fromYawPitch(0.24, -0.10);
            ControllerAim.Frame wideTracked = new ControllerAim.Frame(landscape, landscapeOffset, trackedHead, zero,
                    ScreenProjection.Margin.NONE);
            ScreenProjection.Point tracked = aim.update(wideTracked, hand);
            check(close(tracked.x(), landscapePoint.x()) && close(tracked.y(), landscapePoint.y()),
                    "first IMU sample during layout change preserves the original aim");
            check(aim.update(wide, hand).equals(tracked), "a temporary headset IMU gap does not recalibrate aim");
        }
    }

    private static void controllerAimInAmbientLight() {
        Orientation zero = Orientation.IDENTITY;
        for (float aspect : new float[]{0.44f, 2.25f}) {
            for (int curvature : new int[]{0, 1, 26, 90}) {
                ScreenProjection screen = ScreenProjection.fit(0.65f, aspect, curvature);
                float yOffset = -0.08f;
                ScreenProjection.Margin margin = screen.angularMargin(10, yOffset);
                ControllerAim.Frame on = new ControllerAim.Frame(screen, yOffset, null, zero, margin);
                ControllerAim.Frame off = new ControllerAim.Frame(screen, yOffset, null, zero, ScreenProjection.Margin.NONE);
                ControllerAim aim = new ControllerAim();
                Orientation center = screen.aimAt(new ScreenProjection.Point(0.5, 0.5), yOffset);
                aim.update(on, center);

                Orientation top = screen.aimAt(new ScreenProjection.Point(0.5, -0.5 * margin.top()), yOffset);
                check(close(aim.update(on, top).y(), -0.5 * margin.top()) && aim.pastEdge(),
                        "aim moves into the upper band and marks it outside content");

                double rightRim = screen.edgeX();
                double beyondHalf = rightRim + 0.5 * margin.x() * screen.width();
                double beyondThreeQuarter = rightRim + 0.75 * margin.x() * screen.width();
                Orientation side = Orientation.towards(beyondHalf * Optics.TANGENT_SPAN, 0);
                Orientation further = Orientation.towards(beyondThreeQuarter * Optics.TANGENT_SPAN, 0);
                check(close(aim.update(on, side).x(), 1 + 0.5 * margin.x()) && aim.pastEdge(),
                        "aim crosses onto the side band in the same tangent space");
                check(close(aim.update(on, further).x(), 1 + 0.75 * margin.x()) && aim.pastEdge(),
                        "cursor moves within the side band after leaving the screen");
                ScreenProjection.Point rim = aim.update(on, Orientation.towards(3, 0));
                check(close(rim.x(), 1 + margin.x()) && aim.pastEdge(), "far aim stops at the outer boundary");
                check(aim.update(on, Orientation.towards(-3, -0.2)).equals(rim),
                        "cursor stays at its exit until the ray returns to the extended screen");
                check(close(aim.update(on, side).x(), 1 + 0.5 * margin.x()) && aim.pastEdge(),
                        "return to the band unfreezes the cursor and keeps it outside content");
                check(aim.update(on, center).inside() && !aim.pastEdge(), "return to the screen restores content aim");
                check(close(aim.update(off, side).x(), 1) && aim.pastEdge(), "disabling ends movement at the screen edge");
                check(close(aim.update(on, side).x(), 1 + 0.5 * margin.x()), "enabling updates the same aim ray");
            }
        }
    }

    private static void ambientWidthModes() {
        AmbientOptions fixed = new AmbientOptions(true, true, 18, 100, false, 10, 22);
        AmbientOptions ratio = new AmbientOptions(true, true, 18, 100, true, 10, 22);
        AmbientOptions disabled = new AmbientOptions(false, true, 18, 100, false, 10, 22);
        for (float aspect : new float[]{0.42f, 1f, 2.25f}) {
            for (int curvature : new int[]{0, 26, 90}) {
                for (float offset : new float[]{-0.3f, 0, 0.3f}) {
                    ScreenProjection screen = ScreenProjection.fit(0.9f, aspect, curvature);
                    ScreenProjection.Margin angle = fixed.margin(screen, offset);
                    checkAngle(screen.edgeX(), angle.x() * screen.width(), "each side uses ten more degrees");
                    checkAngle(screen.curvedHeight() * 0.5 - offset, angle.top() * screen.curvedHeight(),
                            "upper margin compensates for vertical offset");
                    checkAngle(screen.curvedHeight() * 0.5 + offset, angle.bottom() * screen.curvedHeight(),
                            "lower margin compensates for vertical offset");
                    ScreenProjection.Margin proportional = ratio.margin(screen, offset);
                    check(proportional.equals(new ScreenProjection.Margin(0.22, 0.22, 0.22)),
                            "relative width keeps the same percentage in each direction");
                    check(disabled.margin(screen, offset).equals(ScreenProjection.Margin.NONE),
                            "disabled ambient mode has no extension");
                }
            }
        }
        AmbientOptions clamped = new AmbientOptions(true, false, 0, 999, false, 90, -1);
        check(clamped.samplePercent() == 1 && clamped.gainPercent() == AmbientOptions.MAX_GAIN_PERCENT
                && clamped.angleDegrees() == AmbientOptions.MAX_ANGLE_DEGREES && clamped.widthPercent() == 1,
                "stored ambient settings stay inside the slider ranges");
    }

    private static void checkAngle(double rim, double extra, String message) {
        double before = Math.atan(rim * Optics.TANGENT_SPAN);
        double after = Math.atan((rim + extra) * Optics.TANGENT_SPAN);
        check(close(Math.toDegrees(after - before), 10), message);
    }

    private static void floatingStaysUntilRecentered() {
        Stabilizer filter = new Stabilizer();
        long start = 1_000_000_000L;
        Orientation initial = Orientation.fromYawPitch(Math.toRadians(12), Math.toRadians(-5));
        Orientation offset = Orientation.fromYawPitch(Math.toRadians(43), Math.toRadians(7)).times(roll(25));
        filter.sample(new Stabilizer.Pose(initial, start), start, false);
        Orientation warp = filter.sample(new Stabilizer.Pose(offset, start + 10_000_000L), start + 10_000_000L, false);
        check(close(Math.toDegrees(warp.yaw()), 31) && close(Math.toDegrees(warp.pitch()), 12)
                && close(warp.roll(), 0), "floating follows only the yaw and pitch offsets");
        for (int frame = 2; frame < 500; frame++) {
            long now = start + frame * 10_000_000L;
            check(filter.sample(new Stabilizer.Pose(offset, now), now, false).equals(warp),
                    "floating ignores automatic return timing");
        }
        check(filter.sample(null, start + 6_000_000_000L, false).equals(warp),
                "floating holds the previous display during an IMU gap");
        filter.recenter();
        long now = start + 6_010_000_000L;
        check(close(filter.sample(new Stabilizer.Pose(offset, now), now, false).angle(), 0),
                "floating recentres on the current gaze");
    }

    private static void rollFromFiveToFortyFive() {
        Stabilizer filter = new Stabilizer();
        filter.setReturnSpeed(100);
        filter.setReturnDelay(180);
        long start = 1_000_000_000L;
        Orientation initial = roll(5), turned = roll(45);
        sample(filter, initial, start);
        Orientation correction = sample(filter, turned, start + 10_000_000L);
        check(close(Math.toDegrees(correction.angle()), 40), "full 40 degree roll compensation");
        double screenX = 0.3;
        double radians = Math.toRadians(40);
        // The original horizontal edge is seen 40 degrees clockwise in the eye's y-down view.
        double[] locked = project(correction, screenX * Math.cos(radians), screenX * Math.sin(radians));
        check(close(locked[0], screenX) && close(locked[1], 0), "original edge remains fixed in space");
        for (int i = 2; i <= 17; i++) {
            correction = sample(filter, turned, start + i * 10_000_000L);
            check(close(Math.toDegrees(correction.angle()), 40), "anchor stays fixed while looking away briefly");
        }

        double previous = correction.angle();
        for (int i = 18; i <= 550; i++) {
            long now = start + i * 10_000_000L;
            correction = sample(filter, turned, now);
            double next = correction.angle();
            check(next <= previous + 1e-7, "return is monotonic for a fixed gaze");
            check(previous - next <= Math.toRadians(0.45) + 1e-7, "return respects the speed limit");
            if (i == 22) check(next > Math.toRadians(37), "return eases in after the hold");
            previous = next;
        }
        check(close(previous, Math.toRadians(0.5)), "sustained gaze settles without an end snap");
        filter.recenter();
        check(close(sample(filter, turned, start).angle(), 0), "manual recenter");
    }

    private static void perspectiveAndTrackingLoss() {
        Stabilizer filter = new Stabilizer();
        long start = 1_000_000_000L;
        sample(filter, Orientation.IDENTITY, start);
        double yaw = Math.toRadians(25);
        Orientation turned = new Orientation(0, Math.sin(yaw / 2), 0, Math.cos(yaw / 2));
        Orientation correction = sample(filter, turned, start + 10_000_000L);
        double[] center = project(correction, 0, 0);
        check(close(center[0], -Math.tan(yaw) / (2 * Optics.HALF_FOV)), "correct direction of lateral projection");
        double rightHeight = project(correction, 0.26, 0.2)[1];
        double leftHeight = project(correction, -0.26, 0.2)[1];
        check(Math.abs(rightHeight - leftHeight) > 0.05, "yaw produces perspective keystone");

        long lost = start + 300_000_000L;
        Orientation faded = filter.sample(new Stabilizer.Pose(turned, start), lost);
        check(faded.angle() > 0 && faded.angle() < correction.angle(), "stale pose fades smoothly");
        Orientation recovered = sample(filter, turned, lost + 10_000_000L);
        check(close(recovered.angle(), faded.angle()), "new pose resumes without a jump");
        for (long now = lost + 20_000_000L; now <= lost + 4_000_000_000L; now += 10_000_000L) {
            filter.sample(null, now);
        }
        check(filter.sample(null, lost + 4_010_000_000L) == Orientation.IDENTITY,
                "tracking loss settles at identity, allowing the renderer to idle");
    }

    private static void rollDuringContinuousMotion() {
        Stabilizer filter = new Stabilizer();
        long start = 1_000_000_000L;
        sample(filter, roll(5), start);
        for (int i = 1; i <= 60; i++) {
            double turned = 40 * i / 60.0;
            Orientation correction = sample(filter, roll(5 + turned), start + i * 10_000_000L);
            check(close(Math.toDegrees(correction.angle()), turned), "anchor holds through continuous roll");
        }
    }

    private static void returnSpeedScalesTime() {
        Stabilizer normal = new Stabilizer();
        normal.setReturnSpeed(100);
        Stabilizer slow = new Stabilizer();
        slow.setReturnSpeed(50);
        long start = 1_000_000_000L;
        Orientation head = roll(40);
        for (Stabilizer filter : new Stabilizer[]{normal, slow}) {
            filter.setReturnDelay(180);
            sample(filter, Orientation.IDENTITY, start);
            sample(filter, head, start + 10_000_000L);
            sample(filter, head, start + 20_000_000L);
        }
        sample(normal, head, start + 197_500_000L);
        sample(slow, head, start + 195_000_000L);
        double remaining = 0;
        long now = 0;
        for (int i = 0; i <= 200; i++) {
            now = start + 200_000_000L + i * 10_000_000L;
            remaining = sample(slow, head, now).angle();
            double normalAngle = sample(normal, head, start + 200_000_000L + i * 5_000_000L).angle();
            check(close(remaining, normalAngle), "half speed takes twice as long");
        }
        check(remaining > Math.toRadians(5) && remaining < Math.toRadians(30), "return is in progress");
        slow.setReturnSpeed(200);
        check(close(sample(slow, head, now).angle(), remaining), "setting speed does not reset the anchor");
        check(sample(slow, head, now + 10_000_000L).angle() < remaining, "new speed applies during return");
    }

    private static void returnDelayStartsAfterMoving() {
        long start = 1_000_000_000L;
        for (int requested : new int[]{Stabilizer.DEFAULT_RETURN_DELAY_MS, -1, 450, 1250, 4000}) {
            Stabilizer filter = new Stabilizer();
            if (requested != Stabilizer.DEFAULT_RETURN_DELAY_MS) filter.setReturnDelay(requested);
            long delay = Math.max(0, Math.min(3000, requested)) * 1_000_000L;
            sample(filter, Orientation.IDENTITY, start);
            Orientation turned = roll(40);
            for (int frame = 1; frame <= 40; frame++) {
                check(close(sample(filter, roll(frame), start + frame * 10_000_000L).angle(), Math.toRadians(frame)),
                        "every delay setting holds the original view during motion");
            }
            long still = start + 410_000_000L;
            if (delay == 0) {
                check(sample(filter, turned, still).angle() < turned.angle(), "zero delay starts on the first stable sample");
                continue;
            }
            for (long elapsed = 0; elapsed < delay; elapsed += 10_000_000L) {
                check(close(sample(filter, turned, still + elapsed).angle(), turned.angle()),
                        "selected delay holds the view after movement stops");
            }
            check(sample(filter, turned, still + delay).angle() < turned.angle(), "return starts at the selected delay");
        }
    }

    private static void smallMovementsDoNotRestartReturn() {
        Stabilizer filter = new Stabilizer();
        filter.setReturnDelay(0);
        filter.setReturnSpeed(100);
        long now = 1_000_000_000L;
        sample(filter, Orientation.IDENTITY, now);
        for (int i = 0; i < 100; i++) {
            now += 10_000_000L;
            check(close(sample(filter, roll(3.9), now).angle(), Math.toRadians(3.9)),
                    "a small off-centre look keeps the screen anchored");
        }
        for (int i = 0; i < 400; i++) {
            now += 10_000_000L;
            sample(filter, roll(5), now);
        }
        for (int i = 0; i < 100; i++) {
            now += 10_000_000L;
            double jitter = 0.05 * Math.sin(i * 0.2);
            check(close(sample(filter, roll(5 + jitter), now).angle(), Math.toRadians(0.5 + jitter)),
                    "small tracked jitter does not restart a completed return");
        }
    }

    private static Orientation sample(Stabilizer filter, Orientation head, long now) {
        return filter.sample(new Stabilizer.Pose(head, now), now);
    }

    private static Orientation roll(double degrees) {
        double half = Math.toRadians(degrees) / 2;
        return new Orientation(0, 0, Math.sin(half), Math.cos(half));
    }

    private static double[] project(Orientation rotation, double u, double v) {
        float[] matrix = new float[9];
        rotation.writeMatrix(matrix);
        double span = 2 * Optics.HALF_FOV;
        double x = u * span, y = -v * span;
        double planeX = matrix[0]*x + matrix[3]*y - matrix[6];
        double planeY = matrix[1]*x + matrix[4]*y - matrix[7];
        double depth = -(matrix[2]*x + matrix[5]*y - matrix[8]);
        return new double[] {planeX / (span * depth), -planeY / (span * depth)};
    }

    private static boolean close(double a, double b) { return Math.abs(a - b) < 1e-5; }

    private static void check(boolean valid, String label) {
        if (!valid) throw new AssertionError(label);
    }
}
