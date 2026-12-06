// SPDX-License-Identifier: GPL-3.0-or-later
package org.cv10.mirror;

import android.content.Context;
import android.graphics.PixelFormat;
import android.hardware.HardwareBuffer;
import android.media.Image;
import android.media.ImageReader;
import android.opengl.EGL14;
import android.opengl.EGLConfig;
import android.opengl.EGLDisplay;
import android.opengl.EGLExt;
import android.opengl.EGLSurface;
import android.opengl.GLES20;
import android.os.Handler;
import android.util.Log;

import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.FloatBuffer;
import java.util.Arrays;
import java.util.function.Consumer;

/** A single in-flight downsized image. The render thread never acquires a CPU image or waits for inference. */
final class StereoDepth {
    static final String TAG = "Cv10Depth";
    private static final String VERTEX = """
        attribute vec2 position;
        uniform mat4 transform;
        varying highp vec2 st;
        void main() {
            gl_Position = vec4(position, 0., 1.);
            st = (transform * vec4(position * 0.5 + 0.5, 0., 1.)).xy;
        }
        """;
    private static final String FRAGMENT = """
        #extension GL_OES_EGL_image_external : require
        precision highp float;
        uniform samplerExternalOES phone;
        uniform vec2 stepX, stepY;
        varying highp vec2 st;
        void main() {
            vec3 sum = vec3(0.);
            for (int y=0; y<4; y++) for (int x=0; x<4; x++) {
                sum += texture2D(phone, st + (float(x)-1.5)*stepX + (float(y)-1.5)*stepY).rgb;
            }
            gl_FragColor = vec4(sum/16., 1.);
        }
        """;
    final StereoOptions.Model model;
    private final Context context;
    private final Handler render, worker;
    private final Runnable wake;
    private final Consumer<String> status;
    private final int sourceW, sourceH;
    private final DepthField.Fit fit;
    private final ImageReader reader;
    private final FloatBuffer triangle = DepthModel.direct(6*4).asFloatBuffer();
    private final DepthFrames frames = new DepthFrames();
    private final DepthAlignment alignment;
    private final DepthSceneGate sceneGate = new DepthSceneGate();
    private final EGLDisplay display;
    final EGLSurface surface;
    private int downsample, transform, stepX, stepY, rate;
    private long nextCapture, lastInferenceStamp;
    private volatile Job job;
    private record Job(long frame, long stamp) {}
    private boolean pending = true, ready, failed;
    private volatile boolean closed;
    private float drawStrength, cachedStrength;
    private StereoGeometry cachedGeometry;
    private boolean muted, alignedThisDraw;
    private DepthModel engine;
    private DepthField field;
    private ByteBuffer map;
    private byte[] pixels, previous;
    private boolean previousValid;
    private DepthField.Fit outputFit;
    private boolean firstPresentation;
    private long samples, alignments, reuses, gapFrameSum, gapNsSum, maxGapFrames, maxGapNs;
    private long loggedRgb, loggedDepth;
    private long lastInferenceUs;
    private String backend = "";
    private final Runnable retry;

    StereoDepth(Context context, EGLDisplay display, EGLConfig config, Handler render, Handler worker,
                Runnable wake, Consumer<String> status, StereoOptions options, int sourceW, int sourceH) {
        this.context = context; this.display = display; this.render = render; this.worker = worker;
        this.wake = wake; this.status = status; this.sourceW = sourceW; this.sourceH = sourceH;
        retry = () -> { if (!closed) wake.run(); };
        model = options.model(); rate = options.targetRate();
        fit = DepthField.Fit.inside(model.width, model.height, sourceW, sourceH);
        alignment = new DepthAlignment(sourceW, sourceH);
        triangle.put(new float[]{-1,-1, 3,-1, -1,3}).flip();
        reader = ImageReader.newInstance(model.width, model.height, PixelFormat.RGBA_8888, 3,
                HardwareBuffer.USAGE_GPU_COLOR_OUTPUT | HardwareBuffer.USAGE_CPU_READ_OFTEN);
        surface = EGL14.eglCreateWindowSurface(display, config, reader.getSurface(), new int[]{EGL14.EGL_NONE}, 0);
        if (surface == null || surface == EGL14.EGL_NO_SURFACE) {
            reader.close(); throw new IllegalStateException("无法创建深度采样表面");
        }
        status.accept(model.title + " 正在加载");
        worker.post(this::open);
    }
    private void open() {
        if (closed) return;
        try {
            engine = new DepthModel(context, model);
            outputFit = DepthField.Fit.inside(engine.width, engine.height, sourceW, sourceH);
            field = new DepthField(engine.width, outputFit, model.width, fit);
            map = DepthModel.direct(outputFit.width() * outputFit.height() * 4);
            pixels = new byte[model.width * model.height * 4];
            previous = new byte[pixels.length];
            reader.setOnImageAvailableListener(this::receive, worker);
            render.post(() -> {
                if (closed) return;
                ready = true; backend = engine.backend;
                if (backend.startsWith("CPU")) rate = Math.min(rate, 10);
                report(); wake.run();
            });
        } catch (IOException | RuntimeException | LinkageError error) { failure(error); }
    }
    private void report() { status.accept(model.title + " · " + backend + " · 深度上限 " + rate + " 张/秒"); }

    boolean newFrame(long stamp) {
        if (!frames.latch(stamp)) return false;
        pending = true;
        return true;
    }
    boolean wantsFrame(long now) {
        if (!pending || !ready || failed || job != null || closed) return false;
        if (now < nextCapture) {
            if (!render.hasCallbacks(retry)) render.postDelayed(retry, (nextCapture - now)/1_000_000L + 1);
            return false;
        }
        return true;
    }
    // Called with our ImageReader surface current. Presentation and callback only concern this tiny image.
    void capture(float[] matrix, long now) {
        if (downsample == 0) {
            downsample = MirrorRenderer.linkProgram(VERTEX, FRAGMENT, "position");
            transform = GLES20.glGetUniformLocation(downsample, "transform");
            stepX = GLES20.glGetUniformLocation(downsample, "stepX");
            stepY = GLES20.glGetUniformLocation(downsample, "stepY");
            EGL14.eglSwapInterval(display, 0);
        }
        GLES20.glViewport(0, 0, model.width, model.height);
        GLES20.glClearColor(0.5f, 0.5f, 0.5f, 1);
        GLES20.glClear(GLES20.GL_COLOR_BUFFER_BIT);
        GLES20.glClearColor(0,0,0,1);
        GLES20.glViewport(fit.left(), model.height-fit.top()-fit.height(), fit.width(), fit.height());
        GLES20.glUseProgram(downsample);
        GLES20.glUniformMatrix4fv(transform, 1, false, matrix, 0);
        GLES20.glUniform2f(stepX, matrix[0]/(4*fit.width()), matrix[1]/(4*fit.width()));
        GLES20.glUniform2f(stepY, matrix[4]/(4*fit.height()), matrix[5]/(4*fit.height()));
        GLES20.glBindBuffer(GLES20.GL_ARRAY_BUFFER, 0);
        GLES20.glEnableVertexAttribArray(0);
        GLES20.glVertexAttribPointer(0, 2, GLES20.GL_FLOAT, false, 0, triangle);
        GLES20.glDrawArrays(GLES20.GL_TRIANGLES, 0, 3);
        pending = false;
        job = new Job(frames.rgbFrame, frames.rgbNs);
        nextCapture = now + 1_000_000_000L/rate;
        EGLExt.eglPresentationTimeANDROID(display, surface, frames.rgbNs);
        if (!EGL14.eglSwapBuffers(display, surface)) throw new IllegalStateException("深度采样提交失败");
    }
    private void receive(ImageReader source) {
        if (closed) return;
        Job task = job;
        if (task == null) return;
        try {
            try (Image image = source.acquireLatestImage()) {
                if (image == null) return;
                Image.Plane plane = image.getPlanes()[0];
                if (plane.getPixelStride() != 4) throw new IllegalStateException("深度采样像素格式不匹配");
                ByteBuffer buffer = plane.getBuffer();
                int row = model.width*4;
                if (plane.getRowStride() == row) buffer.get(pixels, 0, pixels.length);
                else for (int y = 0; y < model.height; y++) {
                    buffer.position(y*plane.getRowStride()); buffer.get(pixels, y*row, row);
                }
            }
            boolean same = previousValid && Arrays.equals(previous, pixels);
            if (same) {
                render.post(() -> {
                    if (closed || failed) return;
                    boolean faded = frames.freshness() < 1;
                    frames.confirmIdentical(task.stamp);
                    job = null;
                    if (pending || faded) wake.run();
                });
                return;
            }
            boolean cut = !previousValid || DepthField.cut(previous, pixels, model.width, fit);
            if (cut) render.post(() -> { if (!closed) { muted = true; wake.run(); } });
            long elapsed = engine.infer(pixels);
            float alpha = lastInferenceStamp == 0 ? 1f : (float) -Math.expm1(
                    -Math.max(0, task.stamp-lastInferenceStamp)/42_000_000.0);
            field.update(engine.depth, cut, alpha, pixels, map);
            sceneGate.sample(pixels, model.width, fit);
            byte[] swap = previous; previous = pixels; pixels = swap;
            previousValid = true; lastInferenceStamp = task.stamp;
            render.post(() -> deliver(task, elapsed));
        } catch (RuntimeException | LinkageError error) { failure(error); }
    }
    private void deliver(Job task, long elapsed) {
        if (closed || failed) return;
        // Upload during draw while its EGL context has a valid surface. Keep job occupied until upload.
        uploadedJob = task; lastInferenceUs = elapsed / 1000; wake.run();
    }
    private Job uploadedJob;
    void updateMap(float[] matrix, boolean newFrame, StereoGeometry geometry, float strength) {
        if (closed || failed) return;
        if (uploadedJob != null) {
            alignment.upload(map, outputFit.width(), outputFit.height());
            frames.publish(uploadedJob.frame, uploadedJob.stamp);
            sceneGate.publish();
            firstPresentation = true;
            muted = false;
            uploadedJob = null; job = null;
        }
        sceneGate.update(matrix, newFrame, triangle);
        drawStrength = muted ? 0 : strength * frames.freshness();
        alignedThisDraw = drawStrength > 0 && frames.needsAlignment();
        if (drawStrength > 0 && (alignedThisDraw || drawStrength != cachedStrength || !geometry.equals(cachedGeometry))) {
            alignment.render(matrix, triangle, geometry, drawStrength, alignedThisDraw);
            if (alignedThisDraw) frames.aligned();
            cachedGeometry = geometry;
        }
        cachedStrength = drawStrength;
    }
    boolean warpActive() { return drawStrength > 0; }

    private String pair() {
        return " rgbFrame=" + frames.rgbFrame + " depthFrame=" + frames.depthFrame
                + " rgbSourceNs=" + frames.rgbNs + " depthSourceNs=" + frames.depthNs
                + " gapFrames=" + frames.gapFrames() + " gapUs=" + frames.gapNs()/1000;
    }
    void presented(long swapStart, long now) {
        if (failed || frames.depthFrame == 0) return;
        samples++;
        if (alignedThisDraw) alignments++;
        else if (drawStrength > 0) reuses++;
        gapFrameSum += frames.gapFrames(); gapNsSum += frames.gapNs();
        maxGapFrames = Math.max(maxGapFrames, frames.gapFrames());
        maxGapNs = Math.max(maxGapNs, frames.gapNs());
        if ((loggedRgb != frames.rgbFrame || loggedDepth != frames.depthFrame) && Log.isLoggable(TAG, Log.DEBUG)) {
            Log.d(TAG, "pair model=" + model.title + pair() + " aligned=" + alignedThisDraw);
        }
        loggedRgb = frames.rgbFrame; loggedDepth = frames.depthFrame;
        if (firstPresentation && Log.isLoggable(TAG, Log.DEBUG)) Log.d(TAG, "model=" + model.title + " backend=" + backend
                + " inferUs=" + lastInferenceUs + " ageUs=" + (now-frames.depthNs)/1000
                + " sourceNs=" + frames.depthNs + " swapNs=" + swapStart + " queuedNs=" + now);
        firstPresentation = false;
    }
    void reportPairs() {
        if (samples == 0) return;
        Log.i(TAG, "pairs model=" + model.title + pair() + " submitted=" + samples
                + " aligned=" + alignments + " reused=" + reuses
                + " meanGapFrames=" + Math.round(10.0*gapFrameSum/samples)/10.0 + " maxGapFrames=" + maxGapFrames
                + " meanGapUs=" + gapNsSum/samples/1000 + " maxGapUs=" + maxGapNs/1000);
        samples = alignments = reuses = gapFrameSum = gapNsSum = maxGapFrames = maxGapNs = 0;
    }
    void cadence(double hz, double target, int cap) {
        if (!ready || failed) return;
        if (backend.startsWith("CPU")) cap = Math.min(10, cap);
        int next = hz < target * .975 ? Math.max(8, rate-4) : hz >= target*.99 ? Math.min(cap, rate+2) : rate;
        if (next != rate) { rate = next; report(); }
    }
    private void failure(Throwable error) {
        Log.e(TAG, model.title + " unavailable", error);
        render.post(() -> {
            if (closed) return;
            failed = true; job = null; drawStrength = 0;
            status.accept(model.title + " 无法运行，当前显示 2D"); wake.run();
        });
    }
    void close() {
        closed = true; render.removeCallbacks(retry);
        reportPairs();
        EGL14.eglDestroySurface(display, surface);
        alignment.close();
        if (downsample != 0) GLES20.glDeleteProgram(downsample);
        sceneGate.close();
        worker.post(() -> {
            reader.close();
            if (engine != null) engine.close();
        });
    }
}
