// SPDX-License-Identifier: GPL-3.0-or-later
package org.cv10.mirror;

record AmbientOptions(boolean enabled, boolean liftDark, int samplePercent, int gainPercent,
                      boolean relativeWidth, int angleDegrees, int widthPercent) {
    static final int MAX_SAMPLE_PERCENT = 40;
    static final int MAX_GAIN_PERCENT = 500;
    static final int MAX_ANGLE_DEGREES = 25;
    static final int MAX_WIDTH_PERCENT = 60;
    static final AmbientOptions DEFAULT = new AmbientOptions(true, false, 10, 300, false, 25, 60);

    AmbientOptions {
        samplePercent = Math.min(MAX_SAMPLE_PERCENT, Math.max(1, samplePercent));
        gainPercent = Math.min(MAX_GAIN_PERCENT, Math.max(0, gainPercent));
        angleDegrees = Math.min(MAX_ANGLE_DEGREES, Math.max(1, angleDegrees));
        widthPercent = Math.min(MAX_WIDTH_PERCENT, Math.max(1, widthPercent));
    }

    ScreenProjection.Margin margin(ScreenProjection screen, float yOffset) {
        if (!enabled) return ScreenProjection.Margin.NONE;
        if (relativeWidth) {
            double width = widthPercent / 100.0;
            return new ScreenProjection.Margin(width, width, width);
        }
        return screen.angularMargin(angleDegrees, yOffset);
    }
}
