// SPDX-License-Identifier: GPL-3.0-or-later
package org.cv10.mirror;

/** Source frame identities for one capture surface. Only the render thread advances them. */
final class DepthFrames {
    long rgbFrame, rgbNs, depthFrame, depthNs;
    private long verifiedNs, alignedRgb, alignedDepth;

    boolean latch(long stamp) {
        if (rgbFrame != 0 && stamp == rgbNs) return false;
        rgbFrame++;
        rgbNs = stamp;
        return true;
    }

    void publish(long frame, long stamp) {
        depthFrame = frame;
        depthNs = verifiedNs = stamp;
    }

    // An identical model input extends validity. Its timestamp is not the inference provenance.
    void confirmIdentical(long stamp) { verifiedNs = stamp; }

    float freshness() {
        if (depthFrame == 0) return 0;
        return Math.max(0, Math.min(1, (220_000_000L - (rgbNs - verifiedNs))/100_000_000f));
    }

    boolean needsAlignment() {
        return depthFrame != 0 && (alignedRgb != rgbFrame || alignedDepth != depthFrame);
    }

    void aligned() { alignedRgb = rgbFrame; alignedDepth = depthFrame; }
    long gapFrames() { return rgbFrame - depthFrame; }
    long gapNs() { return rgbNs - depthNs; }
}
