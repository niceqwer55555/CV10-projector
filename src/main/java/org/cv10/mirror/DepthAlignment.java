// SPDX-License-Identifier: GPL-3.0-or-later
package org.cv10.mirror;

import android.opengl.GLES20;

import java.nio.ByteBuffer;
import java.nio.FloatBuffer;

/** Both eyes share these picture-space passes, independently of the pose used for the panel draw. */
final class DepthAlignment {
    static final int OUTPUT_UNIT = 3, DEPTH_UNIT = 6;
    private static final int GUIDE_UNIT = 1;
    private static final String VERTEX = """
        attribute vec2 position;
        varying highp vec2 uv;
        void main() {
            gl_Position = vec4(position, 0., 1.);
            uv = position * .5 + .5;
        }
        """;
    private static final String ALIGN = """
        #extension GL_OES_EGL_image_external : require
        precision highp float;
        varying vec2 uv;
        uniform samplerExternalOES phone;
        uniform sampler2D guide;
        uniform mat4 transform;
        uniform vec2 guideSize;
        void main() {
            vec2 st = (transform * vec4(uv.x, 1.-uv.y, 0., 1.)).xy;
            vec3 current = texture2D(phone, st).rgb;
            vec2 pos = uv * guideSize - .5;
            vec2 origin = floor(pos);
            float weightSum = 0.;
            float weightedDepth = 0.;
            float validWeight = 0.;
            for (int y = -2; y <= 2; y++) for (int x = -2; x <= 2; x++) {
                vec2 cell = clamp(origin + vec2(float(x),float(y)), vec2(0.), guideSize-1.);
                vec4 sampleValue = texture2D(guide, (cell+.5)/guideSize);
                vec2 distance = cell-pos;
                vec3 colour = sampleValue.rgb-current;
                // Gaussian sigmas are 1.5 guide texels and 0.25 in RGB.
                float weight = exp(-dot(distance,distance)/4.5 - 8.*dot(colour,colour));
                weightSum += weight;
                validWeight += weight * step(.5/255.,sampleValue.a);
                weightedDepth += weight * max(0., (255.*sampleValue.a-1.)/254.);
            }
            gl_FragColor = vec4(vec2(weightedDepth,validWeight) / max(weightSum,1.e-16), 0., 1.);
        }
        """;
    private static final String WARP = """
        precision highp float;
        varying vec2 uv;
        uniform sampler2D alignedDepth, sceneMatch;
        uniform float width;
        uniform vec3 shape;   // unit-depth arc length (plane width for flat), total angle, y offset / height
        uniform vec4 relief;  // screen inverse metres, half IPD in metres, relative depth at screen, inverse span
        uniform float maxRelief;

        float changeAt(vec2 source, float match, float border) {
            vec2 packedDepth = texture2D(alignedDepth,source).rg;
            float confidence = packedDepth.g;
            if (confidence < .002) return 0.;
            float change = clamp((packedDepth.r/confidence-relief.z)*relief.w, -relief.x, maxRelief);
            // Bring clipped foreground back to the stereo window over one predicted eye excursion.
            if (change > 0.) change *= smoothstep(0.,border,min(source.x,1.-source.x));
            return change*confidence*match;
        }

        float nearestSurface(float best, float from, float to, float prevError, float error) {
            float span = error-prevError;
            if (prevError * error > 0. || abs(span) < .00001) return best;
            if (prevError < -.5 && error > .5 && span > 2.) return max(best, min(from,to));
            return max(best, mix(from, to, clamp(-prevError/span, 0., 1.)));
        }

        float sinc(float x) { return abs(x) < .001 ? 1.-x*x/6. : sin(x)/x; }

        void main() {
            float match = texture2D(sceneMatch, vec2(.5)).r;
            float extent = max(min(relief.z*relief.w, relief.x), min((1.-relief.z)*relief.w,maxRelief))*match;
            if (extent <= 0.) { gl_FragColor=vec4(128./255.); return; }

            // At the base-screen hit, x - slope*z is eyeX / screenDistance for each reference eye.
            float u = uv.x-.5;
            float theta = u*shape.y;
            float x0 = shape.x*u*sinc(theta);
            float z0 = 1.-x0*tan(theta*.5);
            vec2 eye = vec2(-relief.y,relief.y);
            vec2 slope = (vec2(x0)-eye*relief.x)/z0;
            float scale = width/shape.x;
            float excursion = extent*relief.y/shape.x * (shape.y > 0. ? 1.8 : 1.);
            float border = max(1./width,excursion);
            float radius = min(32., ceil(width*excursion)+2.);

            // Walk neighbouring source columns on the real cylinder. Both eyes share the same
            // candidate row because their reference baseline is horizontal. Height follows actual z.
            float angleStep = shape.y/width;
            float t = -radius;
            float halfStep = .5*t*angleStep;
            vec2 delta = shape.x*(t/width)*sinc(halfStep)*vec2(cos(theta+halfStep),-sin(theta+halfStep));
            float ySlope = (uv.y-.5+shape.z)/z0;
            float prev = changeAt(uv+vec2(t/width,ySlope*delta.y),match,border);
            vec2 prevError = scale*(vec2(delta.x)-slope*delta.y-eye*prev);
            vec2 best = vec2(-1.);
            float mid = theta+(t+.5)*angleStep;
            vec2 tangent = vec2(cos(mid),sin(mid));
            vec2 rotation = vec2(cos(angleStep),sin(angleStep));
            float chord = shape.x/width*sinc(.5*angleStep);
            for (int i=0; i<64; i++) {
                if (t >= radius) break;
                t += 1.;
                delta += chord*vec2(tangent.x,-tangent.y);
                tangent = vec2(tangent.x*rotation.x-tangent.y*rotation.y,
                               tangent.y*rotation.x+tangent.x*rotation.y);
                float d = changeAt(uv+vec2(t/width,ySlope*delta.y),match,border);
                vec2 error = scale*(vec2(delta.x)-slope*delta.y-eye*d);
                best.x = nearestSurface(best.x,prev,d,prevError.x,error.x);
                best.y = nearestSurface(best.y,prev,d,prevError.y,error.y);
                prev = d;
                prevError = error;
            }
            float fallback = changeAt(uv,match,border);
            if (best.x < -maxRelief) best.x = fallback;
            if (best.y < -maxRelief) best.y = fallback;
            vec2 field = (128.+(127./maxRelief)*best)/255.;
            gl_FragColor = vec4(field.x,0.,0.,field.y);
        }
        """;

    private final int width, height;
    private final int[] textures = new int[3], targets = new int[2];
    private int alignProgram, warpProgram, transform, warpShape, warpRelief;

    DepthAlignment(int sourceWidth, int sourceHeight) {
        width = Math.max(1, (sourceWidth+3)/4);
        height = Math.max(1, (sourceHeight+3)/4);
    }

    void upload(ByteBuffer guide, int guideWidth, int guideHeight) {
        if (alignProgram == 0) initialize(guideWidth, guideHeight);
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0 + GUIDE_UNIT);
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, textures[0]);
        GLES20.glTexSubImage2D(GLES20.GL_TEXTURE_2D, 0, 0, 0, guideWidth, guideHeight,
                GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, guide);
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0);
    }

    private void initialize(int guideWidth, int guideHeight) {
        alignProgram = MirrorRenderer.linkProgram(VERTEX, ALIGN, "position");
        warpProgram = MirrorRenderer.linkProgram(VERTEX, WARP, "position");
        GLES20.glUseProgram(alignProgram);
        GLES20.glUniform1i(GLES20.glGetUniformLocation(alignProgram,"guide"), GUIDE_UNIT);
        GLES20.glUniform2f(GLES20.glGetUniformLocation(alignProgram,"guideSize"), guideWidth, guideHeight);
        transform = GLES20.glGetUniformLocation(alignProgram,"transform");
        GLES20.glUseProgram(warpProgram);
        GLES20.glUniform1i(GLES20.glGetUniformLocation(warpProgram,"alignedDepth"), DEPTH_UNIT);
        GLES20.glUniform1i(GLES20.glGetUniformLocation(warpProgram,"sceneMatch"), DepthSceneGate.UNIT);
        GLES20.glUniform1f(GLES20.glGetUniformLocation(warpProgram,"width"), width);
        GLES20.glUniform1f(GLES20.glGetUniformLocation(warpProgram,"maxRelief"), StereoGeometry.MAX_RELIEF);
        warpShape = GLES20.glGetUniformLocation(warpProgram,"shape");
        warpRelief = GLES20.glGetUniformLocation(warpProgram,"relief");

        GLES20.glGenTextures(textures.length, textures, 0);
        GLES20.glGenFramebuffers(targets.length, targets, 0);
        try {
            texture(textures[0], GUIDE_UNIT, guideWidth, guideHeight, GLES20.GL_NEAREST);
            texture(textures[1], DEPTH_UNIT, width, height, GLES20.GL_LINEAR);
            texture(textures[2], OUTPUT_UNIT, width, height, GLES20.GL_LINEAR);
            for (int i=0; i<targets.length; i++) {
                GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, targets[i]);
                GLES20.glFramebufferTexture2D(GLES20.GL_FRAMEBUFFER, GLES20.GL_COLOR_ATTACHMENT0,
                        GLES20.GL_TEXTURE_2D, textures[i+1], 0);
                if (GLES20.glCheckFramebufferStatus(GLES20.GL_FRAMEBUFFER) != GLES20.GL_FRAMEBUFFER_COMPLETE)
                    throw new IllegalStateException("深度轮廓对齐缓冲区创建失败");
            }
        } finally {
            GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0);
            GLES20.glActiveTexture(GLES20.GL_TEXTURE0);
        }
    }

    private static void texture(int texture, int unit, int width, int height, int filter) {
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0 + unit);
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, texture);
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, filter);
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, filter);
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE);
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE);
        GLES20.glTexImage2D(GLES20.GL_TEXTURE_2D, 0, GLES20.GL_RGBA, width, height, 0,
                GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, null);
    }

    void render(float[] matrix, FloatBuffer triangle, StereoGeometry geometry, float strength, boolean align) {
        GLES20.glViewport(0, 0, width, height);
        GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, 0);
        GLES20.glEnableVertexAttribArray(0);
        GLES20.glVertexAttribPointer(0, 2, GLES20.GL_FLOAT, false, 0, triangle);
        if (align) {
            GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, targets[0]);
            GLES20.glUseProgram(alignProgram);
            GLES20.glUniformMatrix4fv(transform, 1, false, matrix, 0);
            GLES20.glDrawArrays(GLES20.GL_TRIANGLES, 0, 3);
        }
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, targets[1]);
        GLES20.glUseProgram(warpProgram);
        ScreenProjection screen = geometry.screen();
        GLES20.glUniform3f(warpShape, geometry.arcWidth(), 2*screen.halfAngle(), geometry.yOffset()/screen.curvedHeight());
        GLES20.glUniform4f(warpRelief, geometry.inverseDistance(), geometry.halfIpd(), geometry.pivot(),
                geometry.reliefSpan(strength));
        GLES20.glDrawArrays(GLES20.GL_TRIANGLES, 0, 3);
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0);
    }

    void close() {
        if (alignProgram != 0) GLES20.glDeleteProgram(alignProgram);
        if (warpProgram != 0) GLES20.glDeleteProgram(warpProgram);
        GLES20.glDeleteFramebuffers(targets.length, targets, 0);
        GLES20.glDeleteTextures(textures.length, textures, 0);
    }
}
