// SPDX-License-Identifier: GPL-3.0-or-later
package org.cv10.mirror;

import android.content.Context;
import android.content.res.AssetFileDescriptor;
import android.os.Build;
import android.util.Log;

import com.qualcomm.qti.QnnDelegate;
import org.tensorflow.lite.DataType;
import org.tensorflow.lite.Delegate;
import org.tensorflow.lite.Interpreter;
import org.tensorflow.lite.Tensor;
import org.tensorflow.lite.gpu.GpuDelegate;
import org.tensorflow.lite.gpu.GpuDelegateFactory;

import java.io.FileInputStream;
import java.io.IOException;
import java.nio.ByteBuffer;
import java.nio.ByteOrder;
import java.nio.FloatBuffer;
import java.nio.MappedByteBuffer;
import java.nio.channels.FileChannel;
import java.util.Arrays;

/** All interpreter and delegate calls, including destruction, belong to the depth worker. */
final class DepthModel implements AutoCloseable {
    private static final String TAG = "Cv10Depth";
    private Interpreter interpreter;
    private Delegate delegate;
    String backend;
    int width, height;
    private ByteBuffer input, output;
    private FloatBuffer floatsIn, floatsOut;
    private byte[] bytesIn, bytesOut;
    private float[] rgb;
    private final byte[] quantize = new byte[256];
    private final float[] dequantize = new float[256];
    float[] depth;

    DepthModel(Context context, StereoOptions.Model model) throws IOException {
        try (AssetFileDescriptor asset = context.getAssets().openFd("depth/" + model.asset);
             FileInputStream stream = new FileInputStream(asset.getFileDescriptor())) {
            MappedByteBuffer weights = stream.getChannel().map(FileChannel.MapMode.READ_ONLY,
                    asset.getStartOffset(), asset.getDeclaredLength());
            try {
                String cache = context.getCodeCacheDir().getAbsolutePath();
                if (model == StereoOptions.Model.MIDAS) {
                    if (!android.os.Process.is64Bit() || !Build.SOC_MODEL.startsWith("SM"))
                        throw new IllegalStateException("当前平台使用 CPU");
                    QnnDelegate.Options qnn = new QnnDelegate.Options();
                    qnn.setBackendType(QnnDelegate.Options.BackendType.HTP_BACKEND);
                    qnn.setHtpPrecision(QnnDelegate.Options.HtpPrecision.HTP_PRECISION_QUANTIZED);
                    qnn.setHtpPerformanceMode(QnnDelegate.Options.HtpPerformanceMode.HTP_PERFORMANCE_BALANCE);
                    qnn.setSkelLibraryDir(context.getApplicationInfo().nativeLibraryDir);
                    qnn.setCacheDir(cache);
                    qnn.setModelToken("cv10-midas-w8a8-v068");
                    delegate = new QnnDelegate(qnn);
                    backend = "QNN HTP";
                } else {
                    GpuDelegateFactory.Options options = new GpuDelegateFactory.Options();
                    options.setInferencePreference(GpuDelegateFactory.Options.INFERENCE_PREFERENCE_SUSTAINED_SPEED);
                    options.setSerializationParams(cache, "cv10-zipdepth-fp16-512");
                    delegate = new GpuDelegate(options);
                    backend = "GPU";
                }
                interpreter = new Interpreter(weights, new Interpreter.Options().setNumThreads(2).addDelegate(delegate));
            } catch (RuntimeException | LinkageError unavailable) {
                Log.w(TAG, model.title + " acceleration unavailable", unavailable);
                close();
                interpreter = new Interpreter(weights, new Interpreter.Options().setUseXNNPACK(true).setNumThreads(2));
                backend = "CPU XNNPACK";
            }
            Tensor in = interpreter.getInputTensor(0), out = interpreter.getOutputTensor(0);
            int[] shape = out.shape();
            if (!Arrays.equals(in.shape(), new int[]{1, model.height, model.width, 3})
                    || shape.length < 3 || shape[0] != 1 || out.numElements() != shape[1] * shape[2])
                throw new IOException("深度张量形状不匹配");
            width = shape[2]; height = shape[1];
            input = direct(in.numBytes()); output = direct(out.numBytes());
            if (in.dataType() == DataType.FLOAT32) {
                floatsIn = input.asFloatBuffer(); rgb = new float[in.numElements()];
            } else if (in.dataType() == DataType.UINT8) {
                bytesIn = new byte[in.numElements()];
                for (int i = 0; i < 256; i++) quantize[i] = (byte) Math.min(255, Math.max(0, Math.round(
                        i / (255f * in.quantizationParams().getScale())) + in.quantizationParams().getZeroPoint()));
            } else throw new IOException("不支持的深度输入 " + in.dataType());
            depth = new float[out.numElements()];
            if (out.dataType() == DataType.FLOAT32) floatsOut = output.asFloatBuffer();
            else if (out.dataType() == DataType.UINT8) {
                bytesOut = new byte[depth.length];
                for (int i = 0; i < 256; i++)
                    dequantize[i] = (i - out.quantizationParams().getZeroPoint()) * out.quantizationParams().getScale();
            } else throw new IOException("不支持的深度输出 " + out.dataType());
            Log.i(TAG, model.title + " backend=" + backend + " output=" + Arrays.toString(shape));
        } catch (IOException | RuntimeException | LinkageError failure) {
            close(); throw failure;
        }
    }
    static ByteBuffer direct(int n) { return ByteBuffer.allocateDirect(n).order(ByteOrder.nativeOrder()); }

    long infer(byte[] rgba) {
        int j = 0;
        if (floatsIn != null) {
            for (int i = 0; i < rgba.length; i += 4) {
                rgb[j++] = (rgba[i] & 255) / 255f; rgb[j++] = (rgba[i+1] & 255) / 255f;
                rgb[j++] = (rgba[i+2] & 255) / 255f;
            }
            floatsIn.rewind(); floatsIn.put(rgb);
        } else {
            for (int i = 0; i < rgba.length; i += 4) {
                bytesIn[j++] = quantize[rgba[i] & 255]; bytesIn[j++] = quantize[rgba[i+1] & 255];
                bytesIn[j++] = quantize[rgba[i+2] & 255];
            }
            input.rewind(); input.put(bytesIn);
        }
        input.rewind(); output.rewind();
        long start = System.nanoTime();
        interpreter.run(input, output);
        long elapsed = System.nanoTime() - start;
        if (floatsOut != null) { floatsOut.rewind(); floatsOut.get(depth); }
        else {
            output.rewind(); output.get(bytesOut);
            for (int i = 0; i < depth.length; i++) depth[i] = dequantize[bytesOut[i] & 255];
        }
        return elapsed;
    }

    @Override public void close() {
        if (interpreter != null) { interpreter.close(); interpreter = null; }
        if (delegate != null) { delegate.close(); delegate = null; }
    }
}
