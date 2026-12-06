// SPDX-License-Identifier: GPL-3.0-or-later
package org.cv10.mirror;

import java.nio.ByteBuffer;
import java.util.Arrays;

/** Packs the model's colour guide and filtered depth in top-left-origin picture coordinates. */
final class DepthField {
    record Fit(int left, int top, int width, int height) {
        static Fit inside(int width, int height, int sourceW, int sourceH) {
            double scale = Math.min(width / (double)sourceW, height / (double)sourceH);
            int w = Math.min(width, Math.max(1, (int)Math.round(sourceW * scale)));
            int h = Math.min(height, Math.max(1, (int)Math.round(sourceH * scale)));
            return new Fit((width-w)/2, (height-h)/2, w, h);
        }
    }
    private final int rawWidth;
    private final Fit fit;
    private final byte[] guide;
    private final int[] sourceColumn, sourceRow;
    private final float[] samples = new float[1024];
    private boolean history;

    DepthField(int rawWidth, Fit fit, int inputWidth, Fit inputFit) {
        this.rawWidth = rawWidth; this.fit = fit;
        guide = new byte[fit.width * fit.height * 4];
        sourceColumn = new int[fit.width];
        sourceRow = new int[fit.height];
        for (int x = 0; x < fit.width; x++)
            sourceColumn[x] = 4 * (inputFit.left + (2*x+1) * inputFit.width / (2*fit.width));
        for (int y = 0; y < fit.height; y++)
            sourceRow[y] = 4 * inputWidth * (inputFit.top + (2*y+1) * inputFit.height / (2*fit.height));
    }
    static boolean cut(byte[] previous, byte[] current, int stride, Fit fit) {
        long difference = 0;
        for (int y = 0; y < 12; y++) for (int x = 0; x < 16; x++) {
            int start = ((fit.top + (2*y+1)*fit.height/24)*stride + fit.left + (2*x+1)*fit.width/32)*4;
            for (int c = 0; c < 3; c++) difference += Math.abs((previous[start+c]&255) - (current[start+c]&255));
        }
        return difference > 12 * 16 * 3 * 52L;
    }
    void update(float[] raw, boolean reset, float alpha, byte[] rgba, ByteBuffer destination) {
        int count = 0;
        for (int y = 0; y < 32; y++) for (int x = 0; x < 32; x++) {
            float value = raw[(fit.top+(2*y+1)*fit.height/64)*rawWidth + fit.left+(2*x+1)*fit.width/64];
            if (Float.isFinite(value)) samples[count++] = value;
        }
        Arrays.sort(samples, 0, count);
        float low = count == 0 ? 0 : samples[count/50];
        float high = count == 0 ? 0 : samples[count-1-count/50];
        float scale = high > low + 1e-6f ? 254f/(high-low) : 0f;
        int dst = 0;
        for (int y = 0; y < fit.height; y++) {
            int row = (fit.top+y)*rawWidth + fit.left;
            for (int x = 0; x < fit.width; x++, dst += 4) {
                float depth = raw[row+x];
                // Zero carries missing/flat depth through the guide, independent of the selected screen plane.
                int value = scale == 0 || !Float.isFinite(depth) ? 0
                        : 1 + Math.min(254, Math.max(0, Math.round((depth-low)*scale)));
                int old = guide[dst+3]&255;
                if (history && !reset && value != 0 && old != 0) {
                    int delta = value-old;
                    if (Math.abs(delta) < 3) value = old;
                    else if (Math.abs(delta) < 54) value = old + Math.round(delta*alpha);
                }
                int src = sourceRow[y] + sourceColumn[x];
                guide[dst] = rgba[src];
                guide[dst+1] = rgba[src+1];
                guide[dst+2] = rgba[src+2];
                guide[dst+3] = (byte)value;
            }
        }
        history = true;
        destination.clear(); destination.put(guide).flip();
    }
}
