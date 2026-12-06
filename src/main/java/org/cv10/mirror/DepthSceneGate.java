// SPDX-License-Identifier: GPL-3.0-or-later
package org.cv10.mirror;

import android.opengl.GLES20;
import java.nio.ByteBuffer;
import java.nio.FloatBuffer;

/** Compare current colour to the source of the published depth, including while the next inference is busy. */
final class DepthSceneGate {
    static final int UNIT = 5;
    private static final int REFERENCE_UNIT = 4, COLS = 8, ROWS = 6;
    private final ByteBuffer reference = DepthModel.direct(COLS * ROWS * 4);
    private final int[] textures = new int[2], framebuffer = new int[1];
    private int program, transform;
    private boolean changed;

    // Worker writes only before handoff; the render thread consumes this before accepting another image.
    void sample(byte[] rgba, int stride, DepthField.Fit fit) {
        reference.clear();
        for (int y = 0; y < ROWS; y++) for (int x = 0; x < COLS; x++) {
            int px = fit.left() + (2*x+1)*fit.width()/(2*COLS);
            int py = fit.top() + (2*y+1)*fit.height()/(2*ROWS);
            reference.put(rgba, 4*(py*stride+px), 4);
        }
        reference.flip();
    }
    void publish() { changed = true; }
    void update(float[] matrix, boolean newFrame, FloatBuffer triangle) {
        if (!changed && (!newFrame || program == 0)) return;
        if (program == 0) initialize();
        if (changed) {
            GLES20.glActiveTexture(GLES20.GL_TEXTURE0 + REFERENCE_UNIT);
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D, textures[0]);
            GLES20.glTexSubImage2D(GLES20.GL_TEXTURE_2D, 0, 0, 0, COLS, ROWS, GLES20.GL_RGBA, GLES20.GL_UNSIGNED_BYTE, reference);
            GLES20.glActiveTexture(GLES20.GL_TEXTURE0);
            changed = false;
        }
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, framebuffer[0]);
        GLES20.glViewport(0, 0, 1, 1);
        GLES20.glUseProgram(program);
        GLES20.glUniformMatrix4fv(transform, 1, false, matrix, 0);
        GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, 0);
        GLES20.glEnableVertexAttribArray(0);
        GLES20.glVertexAttribPointer(0, 2, GLES20.GL_FLOAT, false, 0, triangle);
        GLES20.glDrawArrays(GLES20.GL_TRIANGLES, 0, 3);
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER, 0);
    }
    private void initialize() {
        String vertex = "attribute vec2 position; void main(){gl_Position=vec4(position,0.,1.);}";
        String fragment = """
            #extension GL_OES_EGL_image_external : require
            precision highp float;
            uniform samplerExternalOES phone;
            uniform sampler2D reference;
            uniform mat4 transform;
            void main() {
                float difference = 0.;
                for (int y = 0; y < 6; y++) for (int x = 0; x < 8; x++) {
                    vec2 uv = (vec2(float(x),float(y)) + .5) / vec2(8.,6.);
                    vec2 st = (transform * vec4(uv.x,1.-uv.y,0.,1.)).xy;
                    vec3 delta = abs(texture2D(phone,st).rgb - texture2D(reference,uv).rgb);
                    difference += dot(delta,vec3(1./144.));
                }
                gl_FragColor = vec4(1.-smoothstep(.14,.21,difference));
            }
            """;
        program = MirrorRenderer.linkProgram(vertex, fragment, "position");
        GLES20.glUseProgram(program);
        transform = GLES20.glGetUniformLocation(program, "transform");
        GLES20.glUniform1i(GLES20.glGetUniformLocation(program,"reference"), REFERENCE_UNIT);
        GLES20.glGenTextures(2,textures,0);
        for (int i=0; i<2; i++) {
            GLES20.glActiveTexture(GLES20.GL_TEXTURE0+(i==0 ? REFERENCE_UNIT : UNIT));
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D,textures[i]);
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D,GLES20.GL_TEXTURE_MIN_FILTER,GLES20.GL_NEAREST);
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D,GLES20.GL_TEXTURE_MAG_FILTER,GLES20.GL_NEAREST);
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D,GLES20.GL_TEXTURE_WRAP_S,GLES20.GL_CLAMP_TO_EDGE);
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D,GLES20.GL_TEXTURE_WRAP_T,GLES20.GL_CLAMP_TO_EDGE);
            GLES20.glTexImage2D(GLES20.GL_TEXTURE_2D,0,GLES20.GL_RGBA,i==0?COLS:1,i==0?ROWS:1,0,
                    GLES20.GL_RGBA,GLES20.GL_UNSIGNED_BYTE,null);
        }
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0);
        GLES20.glGenFramebuffers(1,framebuffer,0);
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER,framebuffer[0]);
        GLES20.glFramebufferTexture2D(GLES20.GL_FRAMEBUFFER,GLES20.GL_COLOR_ATTACHMENT0,GLES20.GL_TEXTURE_2D,textures[1],0);
        int status = GLES20.glCheckFramebufferStatus(GLES20.GL_FRAMEBUFFER);
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER,0);
        if (status != GLES20.GL_FRAMEBUFFER_COMPLETE) throw new IllegalStateException("切镜检测缓冲区创建失败");
    }
    void close() {
        if (program == 0) return;
        GLES20.glDeleteProgram(program);
        GLES20.glDeleteTextures(2,textures,0);
        GLES20.glDeleteFramebuffers(1,framebuffer,0);
    }
}
