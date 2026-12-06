// SPDX-License-Identifier: GPL-3.0-or-later
package org.cv10.mirror;

import android.opengl.GLES20;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.FloatBuffer;

/** A GPU-only palette with one row per edge of the captured frame. */
final class AmbientPalette {
    static final int TEXTURE_UNIT = 2;
    private static final int COLUMNS = 12, SIDES = 4, UPDATE_MS = 40, SMOOTH_MS = 200;
    private static final String VERTEX = """
        attribute vec2 position;
        void main() { gl_Position = vec4(position, 0.0, 1.0); }
        """;
    private static final String FRAGMENT = """
        #extension GL_OES_EGL_image_external : require
        precision highp float;
        uniform samplerExternalOES phone;
        uniform mat4 transform;
        uniform float columns, blend;
        uniform vec3 parameters; // sample fraction, gain, dark-lift flag

        vec3 sampleEdge(float side, float along, float depth) {
            vec2 uv = side < 0.5 ? vec2(along, depth) :
                      side < 1.5 ? vec2(along, 1.0 - depth) :
                      side < 2.5 ? vec2(depth, along) : vec2(1.0 - depth, along);
            vec2 st = (transform * vec4(uv.x, 1.0 - uv.y, 0.0, 1.0)).xy;
            return texture2D(phone, st).rgb;
        }

        float brightest(vec3 color) { return max(max(color.r, color.g), color.b); }

        void main() {
            float side = floor(gl_FragCoord.y);
            float along = gl_FragCoord.x / columns;
            float rimPeak = 0.0;
            for (int i = -2; i <= 2; i++) {
                float t = clamp(along + float(i) * 0.05, 0.0, 1.0);
                rimPeak = max(rimPeak, brightest(sampleEdge(side, t, 0.0)));
            }
            if (rimPeak <= 1.0 / 255.0) {
                // Letterboxing stays black even when the sample strip reaches the picture.
                gl_FragColor = vec4(0.0, 0.0, 0.0, 1.0);
                return;
            }
            vec3 sum = vec3(0.0);
            for (int i = -2; i <= 2; i++) {
                float t = clamp(along + float(i) * 0.05, 0.0, 1.0);
                for (int j = 0; j < 3; j++) {
                    float depth = parameters.x * ((float(j) + 0.5) / 3.0);
                    sum += sampleEdge(side, t, depth);
                }
            }
            vec3 color = sum / 15.0;
            float peak = brightest(color);
            float mapped = parameters.z > 0.5 ? sqrt(max(0.0, peak - 1.0 / 255.0)) : peak;
            float level = min(1.0, 0.36 * parameters.y * mapped);
            // Map brightness while retaining the sampled hue.
            gl_FragColor = vec4(color * (level / max(peak, 1.0 / 255.0)), blend);
        }
        """;
    private final FloatBuffer triangle = ByteBuffer.allocateDirect(6 * Float.BYTES)
            .order(ByteOrder.nativeOrder()).asFloatBuffer();
    private int program, framebuffer, transform, blend, parameters;
    private long lastUpdateMs, settleAtMs;

    boolean update(float[] textureTransform, long now, boolean newFrame, AmbientOptions options) {
        if (lastUpdateMs != 0 && newFrame) settleAtMs = now + 5 * SMOOTH_MS;
        boolean pending = settleAtMs != 0;
        if (lastUpdateMs != 0 && (!pending || now < nextUpdateMs())) return pending;
        if (program == 0) initialize();

        float weight = lastUpdateMs == 0 || now >= settleAtMs ? 1
                : (float) -Math.expm1((lastUpdateMs - now) / (double) SMOOTH_MS);
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, framebuffer);
        GLES20.glViewport(0, 0, COLUMNS, SIDES);
        GLES20.glUseProgram(program);
        GLES20.glUniformMatrix4fv(transform, 1, false, textureTransform, 0);
        GLES20.glUniform1f(blend, weight);
        GLES20.glUniform3f(parameters, options.samplePercent() / 100f, options.gainPercent() / 100f,
                options.liftDark() ? 1 : 0);
        if (weight < 1) {
            GLES20.glEnable(GLES20.GL_BLEND);
            GLES20.glBlendFunc(GLES20.GL_SRC_ALPHA, GLES20.GL_ONE_MINUS_SRC_ALPHA);
        }
        GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, 0);
        GLES20.glEnableVertexAttribArray(0);
        GLES20.glVertexAttribPointer(0, 2, GLES20.GL_FLOAT, false, 0, triangle);
        GLES20.glDrawArrays(GLES20.GL_TRIANGLES, 0, 3);
        GLES20.glDisable(GLES20.GL_BLEND);
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0);
        lastUpdateMs = now;
        if (now >= settleAtMs) settleAtMs = 0;
        return settleAtMs != 0;
    }

    long nextUpdateMs() { return lastUpdateMs + UPDATE_MS; }
    void reset() { lastUpdateMs = settleAtMs = 0; }

    private void initialize() {
        triangle.put(new float[]{-1, -1, 3, -1, -1, 3});
        triangle.position(0);
        program = MirrorRenderer.linkProgram(VERTEX, FRAGMENT, "position");
        GLES20.glUseProgram(program);
        transform = GLES20.glGetUniformLocation(program, "transform");
        blend = GLES20.glGetUniformLocation(program, "blend");
        parameters = GLES20.glGetUniformLocation(program, "parameters");
        GLES20.glUniform1f(GLES20.glGetUniformLocation(program, "columns"), COLUMNS);

        int[] name = new int[1];
        GLES20.glGenTextures(1, name, 0);
        int paletteTexture = name[0];
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0 + TEXTURE_UNIT);
        GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, paletteTexture);
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MIN_FILTER, GLES20.GL_LINEAR);
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_MAG_FILTER, GLES20.GL_LINEAR);
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_S, GLES20.GL_CLAMP_TO_EDGE);
        GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D, GLES20.GL_TEXTURE_WRAP_T, GLES20.GL_CLAMP_TO_EDGE);
        GLES20.glTexImage2D(GLES20.GL_TEXTURE_2D, 0, GLES20.GL_RGBA, COLUMNS, SIDES, 0,
                GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, null);
        GLES20.glGenFramebuffers(1, name, 0);
        framebuffer = name[0];
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, framebuffer);
        GLES20.glFramebufferTexture2D(GLES20.GL_FRAMEBUFFER, GLES20.GL_COLOR_ATTACHMENT0,
                GLES20.GL_TEXTURE_2D, paletteTexture, 0);
        int status = GLES20.glCheckFramebufferStatus(GLES20.GL_FRAMEBUFFER);
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0);
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0);
        if (status != GLES20.GL_FRAMEBUFFER_COMPLETE) {
            throw new IllegalStateException("沉浸模式缓冲区创建失败 (0x" + Integer.toHexString(status) + ")");
        }
    }
}
