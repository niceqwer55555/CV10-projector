// SPDX-License-Identifier: GPL-3.0-or-later
package org.cv10.mirror;

import java.nio.ByteBuffer;
import java.util.Arrays;

public class DepthFieldCheck {
    private static void require(boolean condition, String message) {
        if (!condition) throw new AssertionError(message);
    }

    private static void guideCheck(int width, int height, int srcW, int srcH) {
        DepthField.Fit fit = DepthField.Fit.inside(width, height, srcW, srcH);
        // Also exercise a model output smaller than the RGBA input.
        int stride = width*2;
        DepthField.Fit input = DepthField.Fit.inside(stride, height*2, srcW, srcH);
        DepthField field = new DepthField(width, fit, stride, input);
        ByteBuffer map = ByteBuffer.allocate(fit.width()*fit.height()*4);
        byte[] pixels = new byte[stride*height*2*4];
        for (int y=0; y<height*2; y++) for (int x=0; x<stride; x++) {
            int i = (y*stride+x)*4;
            pixels[i] = (byte)x;
            pixels[i+1] = (byte)y;
            pixels[i+2] = (byte)(x-y);
        }
        float[] raw = new float[width*height];
        Arrays.fill(raw, Float.NaN);
        field.update(raw, true, 1, pixels, map);
        for (int i=3; i<map.limit(); i+=4) require((map.get(i)&255)==0, "invalid depth must be planar");

        for (int y=0; y<fit.height(); y++) for (int x=0; x<fit.width(); x++)
            raw[(fit.top()+y)*width+fit.left()+x] = x < fit.width()/2 ? 0 : 1;
        field.update(raw, true, 1, pixels, map);
        for (int y=0; y<fit.height(); y++) for (int x=0; x<fit.width(); x++) {
            int i = 4*(y*fit.width()+x);
            int px = input.left()+(2*x+1)*input.width()/(2*fit.width());
            int py = input.top()+(2*y+1)*input.height()/(2*fit.height());
            require(map.get(i)==(byte)px && map.get(i+1)==(byte)py && map.get(i+2)==(byte)(px-py),
                    "reference colour must come from the same original picture position");
            require((map.get(i+3)&255)==(x < fit.width()/2 ? 1 : 255), "cropped depth and guide must coincide");
        }
        Arrays.fill(raw, 3);
        field.update(raw, true, 1, pixels, map);
        require((map.get(3)&255)==0, "constant depth must be planar");
        byte[] other = pixels.clone();
        Arrays.fill(other, 0, stride*4, (byte)255);
        require(!DepthField.cut(pixels,other,stride,input), "one border row cannot trigger a cut");
        Arrays.fill(pixels,(byte)0);
        Arrays.fill(other,(byte)210);
        require(DepthField.cut(pixels,other,stride,input), "scene cuts reset depth history");
    }

    private static void frameCheck() {
        DepthFrames frames = new DepthFrames();
        require(frames.latch(1_000_000_000L) && !frames.needsAlignment(), "no model result yet");
        long source = frames.rgbFrame, sourceNs = frames.rgbNs;
        frames.latch(1_025_000_000L);
        frames.latch(1_100_000_000L);
        frames.publish(source, sourceNs);
        require(frames.needsAlignment() && frames.gapFrames()==2 && frames.gapNs()==100_000_000L,
                "asynchronous depth uses its source frame, including variable RGB intervals");
        frames.aligned();
        for (int i=0; i<90; i++)
            require(!frames.latch(frames.rgbNs) && !frames.needsAlignment(), "head redraw reuses picture-space alignment");
        frames.publish(2, 1_025_000_000L);
        require(frames.needsAlignment() && frames.gapFrames()==1, "new depth on stationary RGB invalidates alignment");
        frames.aligned();
        frames.latch(1_300_000_000L);
        require(frames.needsAlignment() && frames.freshness()==0, "new RGB invalidates cached alignment and stale depth fades");
        frames.aligned();
        frames.confirmIdentical(frames.rgbNs);
        require(frames.freshness()==1 && !frames.needsAlignment() && frames.gapFrames()==2
                        && frames.gapNs()==275_000_000L && frames.depthNs==1_025_000_000L,
                "identical input restores validity and preserves the true inference frame");
    }

    public static void main(String[] args) {
        require(DepthField.Fit.inside(240,140,1600,900).equals(new DepthField.Fit(0,2,240,135)), "landscape fit");
        require(DepthField.Fit.inside(256,256,900,1600).equals(new DepthField.Fit(56,0,144,256)), "portrait fit");
        guideCheck(256,256,1920,1080);
        guideCheck(512,288,823,1791);
        frameCheck();
        System.out.println("Colour/depth pairing, portrait and landscape crop, static reuse, source frame gaps and cut checks passed");
    }
}
