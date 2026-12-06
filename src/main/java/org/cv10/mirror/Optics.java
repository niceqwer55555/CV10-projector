// SPDX-License-Identifier: GPL-3.0-or-later
package org.cv10.mirror;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.FloatBuffer;
import java.nio.ShortBuffer;

/** Halliday panel-to-eye map, based on Monado CV10's cv10_compute_distortion. */
final class Optics {
    static final int WIDTH = 3200;
    static final int HEIGHT = 1600;
    static final int MIN_SCREEN_SIZE = 40;
    static final int DEFAULT_SCREEN_SIZE = 86;
    static final int MAX_SCREEN_SIZE = 100;
    static final double HALF_FOV = Math.tan(Math.toRadians(47.5));
    static final double TANGENT_SPAN = 2 * HALF_FOV;
    private static final double EYE_WIDTH_METERS = 0.0384;
    private static final double PIXEL_METERS = EYE_WIDTH_METERS / HEIGHT;
    // The stock runtime uses 33 × 33 vertices for each eye.
    static final int STEPS = 32;
    private static final int GRID_SIDE = STEPS + 1;
    static final int VERTICES = GRID_SIDE * GRID_SIDE;
    static final int STRIP_INDICES = STEPS * 2 * GRID_SIDE + 2 * (STEPS - 1);
    private static final double[] RADII = {0.01807, 0.01800, 0.01787};
    private static final double[] COEFFICIENTS = {0.9989, 0.3699, -0.4853, 2.306, -3.277, 1.604};

    static float screenExtent(int percent) {
        return Math.max(MIN_SCREEN_SIZE, Math.min(MAX_SCREEN_SIZE, percent)) / 100f;
    }

    static FloatBuffer mesh(int eye) {
        FloatBuffer result = ByteBuffer.allocateDirect(VERTICES * 8 * Float.BYTES)
                .order(ByteOrder.nativeOrder()).asFloatBuffer();
        fillMesh(result, eye, ControlPointCalibration.FACTORY);
        return result;
    }

    static void fillMesh(FloatBuffer result, int eye, ControlPointCalibration field) {
        double[] adjusted = field.isEmpty() ? null : new double[2];
        result.clear();
        for (int row = 0; row < GRID_SIDE; row++) {
            for (int column = 0; column < GRID_SIDE; column++) {
                vertex(result, eye, column / (double) STEPS, row / (double) STEPS, field, adjusted);
            }
        }
        result.flip();
    }

    static ShortBuffer stripIndices() {
        ShortBuffer result = ByteBuffer.allocateDirect(STRIP_INDICES * Short.BYTES)
                .order(ByteOrder.nativeOrder()).asShortBuffer();
        for (int row = 0; row < STEPS; row++) {
            int upper = row * GRID_SIDE;
            int lower = upper + GRID_SIDE;
            if (row > 0) {
                // Degenerate triangles join adjacent rows in one strip.
                result.put((short) (upper - 1));
                result.put((short) lower);
            }
            for (int column = 0; column < GRID_SIDE; column++) {
                // Match the diagonal of the OEM index buffer in both rotated panels.
                result.put((short) (lower + column));
                result.put((short) (upper + column));
            }
        }
        result.flip();
        return result;
    }

    private static void vertex(FloatBuffer target, int eye, double u, double v,
                               ControlPointCalibration field, double[] adjusted) {
        // The left and right LCDs are mounted with opposite quarter turns.
        double panelX = eye == 0 ? v : 1 - v;
        double panelY = eye == 0 ? 1 - u : u;
        target.put((float) (panelX + eye - 1)).put((float) (1 - 2 * panelY));
        for (int channel = 0; channel < RADII.length; channel++) {
            uv(target, eye, channel, u, v, field, adjusted);
        }
    }

    static void uv(FloatBuffer target, int eye, int channel, double u, double v) {
        uv(target, eye, channel, u, v, ControlPointCalibration.FACTORY, null);
    }

    private static void uv(FloatBuffer target, int eye, int channel, double u, double v,
                           ControlPointCalibration field, double[] adjusted) {
        double x = (u - 0.5) * EYE_WIDTH_METERS + (eye == 0 ? PIXEL_METERS : 0);
        double y = (0.5 - v) * EYE_WIDTH_METERS + (eye == 1 ? PIXEL_METERS : 0);
        double factor = distortionFactor(x * x + y * y, RADII[channel]);
        double lensU = 0.5 + x * factor;
        double lensV = 0.5 - y * factor;
        if (adjusted != null) {
            float chartWidth = screenExtent(DEFAULT_SCREEN_SIZE);
            float chartHeight = chartWidth / ControlPointCalibration.CHART_ASPECT;
            field.inverse(0.5 + (lensU - 0.5) / chartWidth, 0.5 + (lensV - 0.5) / chartHeight, adjusted);
            lensU = 0.5 + (adjusted[0] - 0.5) * chartWidth;
            lensV = 0.5 + (adjusted[1] - 0.5) * chartHeight;
        }
        target.put((float) lensU).put((float) lensV);
    }

    private static double distortionFactor(double distanceSquared, double radius) {
        double r2 = distanceSquared / (radius * radius);
        double scale = COEFFICIENTS[5];
        for (int power = 4; power >= 0; power--) scale = COEFFICIENTS[power] + r2 * scale;
        return scale / (2 * HALF_FOV * radius * 1.5165);
    }
}
