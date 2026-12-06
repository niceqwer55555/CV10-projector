// SPDX-License-Identifier: GPL-3.0-or-later
package org.cv10.mirror;

import android.graphics.Canvas;
import android.graphics.Color;
import android.graphics.Paint;
import android.graphics.SurfaceTexture;
import android.opengl.*;
import android.os.Handler;
import android.os.HandlerThread;
import android.view.Surface;

import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.FloatBuffer;
import java.util.concurrent.CountDownLatch;
import java.util.concurrent.TimeUnit;

/** Runs against the release APK's two actual GLES passes on an Android EGL pbuffer. */
public class DepthAlignmentGlCheck {
    private static final int WIDTH = 1920, HEIGHT = 160;
    private static final int BG = Color.rgb(51,66,84), FG = Color.rgb(199,181,153);

    private static void require(boolean value, String message) {
        if (!value) throw new AssertionError(message);
    }
    private static ByteBuffer bytes(int count) {
        return ByteBuffer.allocateDirect(count).order(ByteOrder.nativeOrder());
    }
    private static ByteBuffer guide(int width, int height) {
        ByteBuffer data = bytes(width*height*4);
        for (int y=0; y<height; y++) for (int x=0; x<width; x++) {
            float edge = y < height/2 ? 960 : 840;
            float near = Math.max(0, Math.min(1, x+1-edge*width/WIDTH));
            data.put((byte)Math.round(51+148*near)).put((byte)Math.round(66+115*near))
                    .put((byte)Math.round(84+69*near)).put((byte)(1+Math.round(254*near)));
        }
        return data.flip();
    }
    private static ByteBuffer readRow(int unit, int y) {
        int[] texture = new int[1], target = new int[1];
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0+unit);
        GLES20.glGetIntegerv(GLES20.GL_TEXTURE_BINDING_2D, texture, 0);
        GLES20.glGenFramebuffers(1,target,0);
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER,target[0]);
        GLES20.glFramebufferTexture2D(GLES20.GL_FRAMEBUFFER,GLES20.GL_COLOR_ATTACHMENT0,
                GLES20.GL_TEXTURE_2D,texture[0],0);
        ByteBuffer row = bytes(WIDTH);
        GLES20.glReadPixels(0,y,WIDTH/4,1,GLES20.GL_RGBA,GLES20.GL_UNSIGNED_BYTE,row);
        GLES20.glBindFramebuffer(GLES20.GL_FRAMEBUFFER,0);
        GLES20.glDeleteFramebuffers(1,target,0);
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0);
        require(GLES20.glGetError()==GLES20.GL_NO_ERROR, "read the actual alignment texture");
        return row;
    }
    private static float edge(ByteBuffer row, int channel) {
        for (int x=1; x<WIDTH/4; x++) {
            int a = row.get(4*(x-1)+channel)&255, b = row.get(4*x+channel)&255;
            if (a<128 && b>=128) return 4*(x-.5f+(127.5f-a)/(b-a));
        }
        throw new AssertionError("no depth transition");
    }
    private static void setGate(int value) {
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0+DepthSceneGate.UNIT);
        ByteBuffer pixel = bytes(4);
        pixel.putInt(value==0 ? 0 : -1).flip();
        GLES20.glTexImage2D(GLES20.GL_TEXTURE_2D,0,GLES20.GL_RGBA,1,1,0,
                GLES20.GL_RGBA,GLES20.GL_UNSIGNED_BYTE,pixel);
        GLES20.glActiveTexture(GLES20.GL_TEXTURE0);
    }

    private static void exercise(int guideWidth, int guideHeight, float[] transform, FloatBuffer triangle) {
        DepthAlignment alignment = new DepthAlignment(WIDTH,HEIGHT);
        StereoGeometry geometry = new StereoGeometry(ScreenProjection.fit(.76f, WIDTH/(float)HEIGHT,0),2,64,50,0);
        setGate(255);
        alignment.upload(guide(guideWidth,guideHeight),guideWidth,guideHeight);
        alignment.render(transform,triangle,geometry,1,true);
        float top = edge(readRow(DepthAlignment.DEPTH_UNIT,HEIGHT/16),0);
        float bottom = edge(readRow(DepthAlignment.DEPTH_UNIT,3*HEIGHT/16),0);
        ByteBuffer eyes = readRow(DepthAlignment.OUTPUT_UNIT,HEIGHT/16);
        float left = edge(eyes,0), right = edge(eyes,3);
        System.out.println("guideWidth="+guideWidth+" top="+top+" bottom="+bottom+" left="+left+" right="+right);
        require(Math.abs(top-964)<2 && Math.abs(bottom-836)<2,"track opposite 4 px moves in the two image halves");
        require(left>top+5 && right<top-5,"near foreground moves in opposite directions in the two eyes");
        setGate(0);
        alignment.render(transform,triangle,geometry,1,false);
        eyes = readRow(DepthAlignment.OUTPUT_UNIT,HEIGHT/16);
        for (int x=0; x<WIDTH/4; x++)
            require((eyes.get(4*x)&255)==128 && (eyes.get(4*x+3)&255)==128,"scene cut has zero disparity");
        setGate(255);
        alignment.upload(bytes(4*guideWidth*guideHeight),guideWidth,guideHeight);
        StereoGeometry allFront = new StereoGeometry(geometry.screen(),2,80,100,0);
        alignment.render(transform,triangle,allFront,1,true);
        eyes = readRow(DepthAlignment.OUTPUT_UNIT,HEIGHT/16);
        for (int x=0; x<WIDTH/4; x++)
            require((eyes.get(4*x)&255)==128 && (eyes.get(4*x+3)&255)==128,"missing depth stays on the screen");
        alignment.close();
    }

    public static void main(String[] args) throws Exception {
        EGLDisplay display = EGL14.eglGetDisplay(EGL14.EGL_DEFAULT_DISPLAY);
        int[] version = new int[2];
        require(EGL14.eglInitialize(display,version,0,version,1),"initialize EGL");
        EGLConfig[] configs = new EGLConfig[1];
        int[] count = new int[1];
        require(EGL14.eglChooseConfig(display,new int[]{EGL14.EGL_SURFACE_TYPE,EGL14.EGL_PBUFFER_BIT,
                EGL14.EGL_RENDERABLE_TYPE,EGL14.EGL_OPENGL_ES2_BIT,EGL14.EGL_NONE},0,configs,0,1,count,0)
                && count[0]>0,"choose GLES2 config");
        EGLContext ctx = EGL14.eglCreateContext(display,configs[0],EGL14.EGL_NO_CONTEXT,
                new int[]{EGL14.EGL_CONTEXT_CLIENT_VERSION,2,EGL14.EGL_NONE},0);
        EGLSurface pbuffer = EGL14.eglCreatePbufferSurface(display,configs[0],
                new int[]{EGL14.EGL_WIDTH,1,EGL14.EGL_HEIGHT,1,EGL14.EGL_NONE},0);
        require(EGL14.eglMakeCurrent(display,pbuffer,pbuffer,ctx),"bind pbuffer");
        int[] textures = new int[2];
        GLES20.glGenTextures(2,textures,0);
        GLES20.glBindTexture(GLES11Ext.GL_TEXTURE_EXTERNAL_OES,textures[0]);
        SurfaceTexture source = new SurfaceTexture(textures[0]);
        source.setDefaultBufferSize(WIDTH,HEIGHT);
        HandlerThread events = new HandlerThread("test RGB");
        events.start();
        Surface surface = new Surface(source);
        try {
            CountDownLatch available = new CountDownLatch(1);
            source.setOnFrameAvailableListener(unused -> available.countDown(),new Handler(events.getLooper()));
            Canvas canvas = surface.lockCanvas(null);
            canvas.drawColor(BG);
            Paint paint = new Paint();
            paint.setColor(FG);
            canvas.drawRect(964,0,WIDTH,HEIGHT/2,paint);
            canvas.drawRect(836,HEIGHT/2,WIDTH,HEIGHT,paint);
            surface.unlockCanvasAndPost(canvas);
            require(available.await(4,TimeUnit.SECONDS),"receive RGB frame");
            source.updateTexImage();
            float[] matrix = new float[16];
            source.getTransformMatrix(matrix);
            GLES20.glActiveTexture(GLES20.GL_TEXTURE0+DepthSceneGate.UNIT);
            GLES20.glBindTexture(GLES20.GL_TEXTURE_2D,textures[1]);
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D,GLES20.GL_TEXTURE_MIN_FILTER,GLES20.GL_NEAREST);
            GLES20.glTexParameteri(GLES20.GL_TEXTURE_2D,GLES20.GL_TEXTURE_MAG_FILTER,GLES20.GL_NEAREST);
            FloatBuffer triangle = bytes(24).asFloatBuffer();
            triangle.put(new float[]{-1,-1,3,-1,-1,3}).flip();
            exercise(256,21,matrix,triangle);
            exercise(512,43,matrix,triangle);
            setGate(255);
            StereoGeometryGlCheck.run(matrix,triangle);
            System.out.println("GLES RGB alignment, stereo occlusion direction and cut checks passed");
        } finally {
            events.quitSafely();
            surface.release();
            source.release();
            GLES20.glDeleteTextures(2,textures,0);
            EGL14.eglMakeCurrent(display,EGL14.EGL_NO_SURFACE,EGL14.EGL_NO_SURFACE,EGL14.EGL_NO_CONTEXT);
            EGL14.eglDestroySurface(display,pbuffer);
            EGL14.eglDestroyContext(display,ctx);
            EGL14.eglTerminate(display);
        }
    }
}
