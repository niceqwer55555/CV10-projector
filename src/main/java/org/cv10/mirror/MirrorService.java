// SPDX-License-Identifier: GPL-3.0-or-later
package org.cv10.mirror;

import android.app.Notification;
import android.app.NotificationChannel;
import android.app.NotificationManager;
import android.app.PendingIntent;
import android.app.Presentation;
import android.app.Service;
import android.content.BroadcastReceiver;
import android.content.Context;
import android.content.Intent;
import android.content.IntentFilter;
import android.content.SharedPreferences;
import android.os.Build;
import android.content.pm.ServiceInfo;
import android.graphics.PixelFormat;
import android.graphics.Point;
import android.hardware.display.DisplayManager;
import android.hardware.display.VirtualDisplay;
import android.hardware.usb.UsbDevice;
import android.hardware.usb.UsbManager;
import android.media.projection.MediaProjection;
import android.media.projection.MediaProjectionManager;
import android.os.Handler;
import android.os.IBinder;
import android.os.Looper;
import android.provider.Settings;
import android.util.Log;
import android.view.Display;
import android.view.Surface;
import android.view.SurfaceHolder;
import android.view.SurfaceView;
import android.view.View;
import android.view.Window;
import android.view.WindowInsets;
import android.view.WindowManager;

public final class MirrorService extends Service implements DisplayManager.DisplayListener {
    static final String START = "org.cv10.mirror.START";
    static final String STOP = "org.cv10.mirror.STOP";
    static final String USB_PERMISSION = "org.cv10.mirror.USB_PERMISSION";
    static final String CONSENT = "consent";
    static final String RESULT = "result";
    static final String PREFER_OVERLAY = "useOverlay";
    private static final String CHANNEL = "cv10_projection";
    private static final String TAG = "Cv10Mirror";
    private static final int NOTIFICATION = 16;

    static MirrorService running;
    static String state = "未投屏";

    private final Handler main = new Handler(Looper.getMainLooper());
    private final Runnable removed = () -> stop("CV10 外屏已断开");
    private final SharedPreferences.OnSharedPreferenceChangeListener optionsChanged = (p, k) -> applyOptions();
    private DisplayManager displays;
    private UsbManager usb;
    private SharedPreferences options;
    private SessionSettings settings;
    private MediaProjection projection;
    private VirtualDisplay captureDisplay;
    private MirrorRenderer renderer;
    private GlassWindow output;
    private Headset headset;
    private ControllerMouse mouse;
    private String mouseAddress = "";
    private int sourceWidth, sourceHeight, usbId = -1, captureWidth, captureHeight;
    private boolean ending, receiverRegistered, sessionStarted;
    private CalibrationPattern calibration = CalibrationPattern.NONE;

    private final MediaProjection.Callback projectionCallbacks = new MediaProjection.Callback() {
        @Override public void onStop() { stop("屏幕共享已结束"); }
        @Override public void onCapturedContentResize(int width, int height) { resize(width, height); }
    };

    private final BroadcastReceiver usbEvents = new BroadcastReceiver() {
        @Override public void onReceive(Context context, Intent intent) {
            UsbDevice device = Compat.parcelable(intent, UsbManager.EXTRA_DEVICE, UsbDevice.class);
            if (!Headset.isCv10(device) || ending) return;
            if (UsbManager.ACTION_USB_DEVICE_DETACHED.equals(intent.getAction())) {
                stop("CV10 USB 已断开");
            } else if (usb.hasPermission(device)) {
                startHeadset(device);
            } else {
                state = "未授予 CV10 USB 权限。开屏、佩戴检测和防抖可能不可用";
                Log.i(TAG, state);
            }
        }
    };

    @Override public IBinder onBind(Intent intent) { return null; }

    @Override public void onCreate() {
        super.onCreate();
        displays = getSystemService(DisplayManager.class);
        usb = getSystemService(UsbManager.class);
        options = MirrorApp.options(this);
        settings = ((MirrorApp) getApplication()).settings;
        options.registerOnSharedPreferenceChangeListener(optionsChanged);
        IntentFilter filter = new IntentFilter(USB_PERMISSION);
        filter.addAction(UsbManager.ACTION_USB_DEVICE_DETACHED);
        filter.addAction(UsbManager.ACTION_USB_DEVICE_ATTACHED);
        Compat.registerReceiver(this, usbEvents, filter, false);
        receiverRegistered = true;
        displays.registerDisplayListener(this, main);
    }

    @Override public int onStartCommand(Intent intent, int flags, int id) {
        if (intent == null || STOP.equals(intent.getAction())) {
            if (!ending) stop("投屏已停止");
            return START_NOT_STICKY;
        }
        if (!START.equals(intent.getAction()) || projection != null || ending) return START_NOT_STICKY;
        try {
            startForeground(NOTIFICATION, notification(), ServiceInfo.FOREGROUND_SERVICE_TYPE_MEDIA_PROJECTION);
            Intent consent = Compat.parcelable(intent, CONSENT, Intent.class);
            if (consent == null) throw new IllegalStateException("缺少屏幕共享授权");
            projection = getSystemService(MediaProjectionManager.class)
                    .getMediaProjection(intent.getIntExtra(RESULT, 0), consent);
            if (projection == null) throw new IllegalStateException("系统未授予屏幕共享");
            projection.registerCallback(projectionCallbacks, main);
            running = this;
            state = "正在连接 CV10 外屏";
            renderer = new MirrorRenderer(main, this::stop);
            Display phone = displays.getDisplay(Compat.DEFAULT_DISPLAY);
            Point size = new Point();
            phone.getRealSize(size);
            resize(size.x, size.y);
            renderer.prepare(captureWidth, captureHeight, this::startCapture);
            attachHeadset();
        } catch (RuntimeException failure) {
            Log.e(TAG, "Start projection", failure);
            stop("无法启动投屏：" + failure.getMessage());
        }
        return START_NOT_STICKY;
    }

    private void startCapture(Surface surface) {
        if (ending) return;
        try {
            int density = getResources().getConfiguration().densityDpi;
            captureDisplay = projection.createVirtualDisplay("CV10 Mirror Capture", captureWidth, captureHeight,
                    density, DisplayManager.VIRTUAL_DISPLAY_FLAG_AUTO_MIRROR, surface, null, main);
            if (captureDisplay == null) throw new IllegalStateException("虚拟显示创建失败");
            sessionStarted = true;
            settings.session(true);
            attachDisplay();
            applyOptions();
        } catch (RuntimeException failure) {
            Log.e(TAG, "Create capture", failure);
            stop("无法捕获手机画面：" + failure.getMessage());
        }
    }

    private void resize(int width, int height) {
        if (width <= 1 || height <= 1) return;
        sourceWidth = width;
        sourceHeight = height;
        float scale = Math.min(1f, 1920f / Math.max(width, height));
        captureWidth = Math.max(2, Math.round(width * scale));
        captureHeight = Math.max(2, Math.round(height * scale));
        if (renderer != null) renderer.resize(captureWidth, captureHeight);
        if (captureDisplay != null) captureDisplay.resize(captureWidth, captureHeight, getResources().getConfiguration().densityDpi);
        if (mouse != null) mouse.source(width, height, rotation());
        Log.i(TAG, "Phone capture " + width + "x" + height + " -> " + captureWidth + "x" + captureHeight
                + " rotation=" + rotation());
    }

    private int rotation() {
        Display phone = displays.getDisplay(Compat.DEFAULT_DISPLAY);
        return phone == null ? 0 : phone.getRotation();
    }

    private void attachHeadset() {
        UsbDevice device = Headset.find(usb);
        if (device == null || headset != null) return;
        if (usb.hasPermission(device)) {
            startHeadset(device);
            return;
        }
        if (usbId != device.getDeviceId()) {
            usbId = device.getDeviceId();
            Intent permission = new Intent(USB_PERMISSION).setPackage(getPackageName());
            usb.requestPermission(device, PendingIntent.getBroadcast(this, usbId, permission,
                    PendingIntent.FLAG_UPDATE_CURRENT | Compat.mutableFlag()));
        }
    }

    private void startHeadset(UsbDevice device) {
        if (headset == null && renderer != null) {
            headset = new Headset(usb, device, renderer,
                    wear -> main.post(() -> { if (!ending) settings.wear(wear); }),
                    options.getBoolean(MirrorApp.FOLLOW, false) && calibration == CalibrationPattern.NONE);
        }
    }

    static Display findGlasses(Context context) {
        DisplayManager displays = context.getSystemService(DisplayManager.class);
        Display fallback = null;
        boolean ambiguous = false;
        for (Display display : displays.getDisplays(DisplayManager.DISPLAY_CATEGORY_PRESENTATION)) {
            if (!display.isValid() || display.getDisplayId() == Compat.DEFAULT_DISPLAY) continue;
            String productName = Build.VERSION.SDK_INT >= 31 ? productName(display) : null;
            String displayName = display.getName() == null ? "" : display.getName().trim();
            if ("HUAWEIAV03".equalsIgnoreCase(displayName)
                    || (productName != null && "HUAWEIAV03".equalsIgnoreCase(productName))) return display;
            // On Android 11 getDeviceProductInfo() is unavailable, so productName is null.
            // Fall back to the CV10 native 3200x1600 mode to identify the glass display
            // even when the localized display name is e.g. "HDMI 屏幕".
            if (bestMode(display, 0) == null) continue;
            ambiguous |= fallback != null;
            fallback = display;
        }
        return ambiguous ? null : fallback;
    }

    private static String productName(Display display) {
        android.hardware.display.DeviceProductInfo info = display.getDeviceProductInfo();
        return info == null ? null : info.getName();
    }

    static Display.Mode bestMode(Display display, int requestedHz) {
        Display.Mode best = null;
        for (Display.Mode mode : display.getSupportedModes()) {
            if (!nativeMode(mode)) continue;
            if (requestedHz != 0 && Math.abs(mode.getRefreshRate() - requestedHz) < 1) return mode;
            if (best == null || mode.getRefreshRate() > best.getRefreshRate()) best = mode;
        }
        return best;
    }

    private static boolean nativeMode(Display.Mode mode) {
        return mode.getPhysicalWidth() == Optics.WIDTH && mode.getPhysicalHeight() == Optics.HEIGHT;
    }

    private void attachDisplay() {
        if (ending || captureDisplay == null) return;
        Display glass = findGlasses(this);
        if (glass == null) {
            if (output != null) {
                output.close();
                output = null;
                main.removeCallbacks(removed);
                main.postDelayed(removed, 1300);
            } else if (!main.hasCallbacks(removed)) {
                state = "未检测到 CV10 外屏。请连接眼镜并选择三星外显「已镜像」";
                main.postDelayed(removed, 4500);
            }
            return;
        }
        main.removeCallbacks(removed);
        int requested = options.getInt(MirrorApp.PANEL, 0);
        boolean overlay = options.getBoolean(PREFER_OVERLAY, true) && Settings.canDrawOverlays(this);
        if (output == null || output.display.getDisplayId() != glass.getDisplayId() || output.overlay != overlay) {
            if (output != null) output.close();
            output = new GlassWindow(glass, overlay);
            try {
                output.open(requested);
            } catch (RuntimeException failure) {
                Log.w(TAG, "CV10 output window", failure);
                stop("外屏窗口不可用。请在设置中授权并尝试外屏悬浮窗");
                return;
            }
        } else {
            output.updateMode(requested);
        }
        Display.Mode mode = glass.getMode();
        state = nativeMode(mode)
                ? "投屏中 · CV10 " + mode.getPhysicalWidth() + "×" + mode.getPhysicalHeight() + " " + formatHz(mode.getRefreshRate())
                : "CV10 当前为 " + mode.getPhysicalWidth() + "×" + mode.getPhysicalHeight()
                + "，请在三星外显设置选择「已镜像」";
        if (nativeMode(mode) && requested != 0 && Math.abs(mode.getRefreshRate() - requested) >= 1) {
            state += "（已请求 " + requested + " Hz）";
        }
        output.updateSurface();
    }

    static String formatHz(float hz) { return String.format(java.util.Locale.ROOT, "%.2f Hz", hz); }

    void toggleCalibration(CalibrationPattern pattern) {
        calibration = calibration == pattern ? CalibrationPattern.NONE : pattern;
        applyOptions();
    }
    CalibrationPattern calibration() { return calibration; }
    void recenter() { if (renderer != null) renderer.recenter(); }
    void reloadOptions() { applyOptions(); }
    double submitHz() { return renderer == null ? -1 : renderer.submitHz; }
    String controllerStatus() {
        return mouse == null ? "等待蓝牙授权" : mouse.status();
    }

    private void applyOptions() {
        if (renderer == null || ending) return;
        boolean follow = options.getBoolean(MirrorApp.FOLLOW, false);
        renderer.options(follow, calibration, options.getInt(MirrorApp.COMPENSATION_PX, 0),
                options.getInt(MirrorApp.SCREEN_SIZE, Optics.DEFAULT_SCREEN_SIZE),
                options.getInt(MirrorApp.RETURN_SPEED, Stabilizer.DEFAULT_RETURN_SPEED));
        if (headset != null) headset.setTracking(follow && calibration == CalibrationPattern.NONE);
        String address = options.getString(MirrorApp.CF20, "");
        if (!Cv10ControllerLink.canConnect(this)) address = "";
        if (!address.equals(mouseAddress)) {
            if (mouse != null) mouse.close();
            mouseAddress = address;
            mouse = address.isEmpty() ? null : new ControllerMouse(this, address, renderer, main);
            if (mouse != null) mouse.source(sourceWidth, sourceHeight, rotation());
        }
        if (mouse != null) mouse.setCalibration(calibration != CalibrationPattern.NONE);
        settings.refresh();
        attachDisplay();
    }

    @Override public void onDisplayAdded(int id) { attachDisplay(); attachHeadset(); }
    @Override public void onDisplayRemoved(int id) { attachDisplay(); }
    @Override public void onDisplayChanged(int id) {
        if (id == Compat.DEFAULT_DISPLAY) {
            if (mouse != null) mouse.source(sourceWidth, sourceHeight, rotation());
        } else {
            attachDisplay();
        }
    }

    private Notification notification() {
        NotificationManager manager = getSystemService(NotificationManager.class);
        manager.createNotificationChannel(new NotificationChannel(CHANNEL, "CV10 投屏", NotificationManager.IMPORTANCE_LOW));
        PendingIntent open = PendingIntent.getActivity(this, 0, new Intent(this, MainActivity.class), PendingIntent.FLAG_IMMUTABLE);
        PendingIntent stop = PendingIntent.getService(this, 1, new Intent(this, MirrorService.class).setAction(STOP),
                PendingIntent.FLAG_IMMUTABLE);
        return new Notification.Builder(this, CHANNEL)
                .setSmallIcon(android.R.drawable.ic_menu_view).setContentTitle("CV10 正在投屏")
                .setContentText("打开控制面板或停止共享").setContentIntent(open)
                .addAction(new Notification.Action.Builder(null, "停止投屏", stop).build())
                .setOngoing(true).build();
    }

    private void stop(String reason) {
        if (ending) return;
        state = reason;
        Log.i(TAG, reason);
        cleanup();
        stopForeground(STOP_FOREGROUND_REMOVE);
        stopSelf();
    }

    private void cleanup() {
        if (ending) return;
        ending = true;
        running = null;
        main.removeCallbacks(removed);
        if (sessionStarted) settings.session(false);
        if (mouse != null) mouse.close();
        if (headset != null) headset.close();
        if (output != null) output.close();
        if (captureDisplay != null) captureDisplay.release();
        if (projection != null) {
            projection.unregisterCallback(projectionCallbacks);
            projection.stop();
        }
        if (renderer != null) renderer.close();
    }

    @Override public void onDestroy() {
        cleanup();
        options.unregisterOnSharedPreferenceChangeListener(optionsChanged);
        displays.unregisterDisplayListener(this);
        if (receiverRegistered) unregisterReceiver(usbEvents);
        super.onDestroy();
    }

    private final class GlassWindow implements SurfaceHolder.Callback {
        final Display display;
        final boolean overlay;
        Presentation presentation;
        WindowManager manager;
        SurfaceView view;
        int modeId = -1;
        Surface surface, lastSurface;
        float previousRate, requestedRate;

        GlassWindow(Display display, boolean overlay) { this.display = display; this.overlay = overlay; }

        void open(int requested) {
            int flags = WindowManager.LayoutParams.FLAG_FULLSCREEN | WindowManager.LayoutParams.FLAG_LAYOUT_IN_SCREEN
                    | WindowManager.LayoutParams.FLAG_NOT_FOCUSABLE;
            if (overlay) {
                Context target = createDisplayContext(display).createWindowContext(WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY, null);
                manager = target.getSystemService(WindowManager.class);
                view = createSurface(target);
                WindowManager.LayoutParams params = new WindowManager.LayoutParams(-1, -1,
                        WindowManager.LayoutParams.TYPE_APPLICATION_OVERLAY, flags, PixelFormat.OPAQUE);
                params.setFitInsetsTypes(0);
                params.setTitle("CV10 Mirror");
                manager.addView(view, params);
            } else {
                presentation = new Presentation(MirrorService.this, display);
                Window window = presentation.getWindow();
                window.addFlags(flags | WindowManager.LayoutParams.FLAG_NOT_TOUCHABLE);
                WindowManager.LayoutParams params = window.getAttributes();
                params.width = params.height = -1;
                params.setFitInsetsTypes(0);
                params.setTitle("CV10 Mirror");
                window.setAttributes(params);
                view = createSurface(presentation.getContext());
                presentation.setContentView(view);
                presentation.show();
            }
            var insets = view.getWindowInsetsController();
            if (insets != null) insets.hide(WindowInsets.Type.systemBars());
            updateMode(requested);
        }

        private SurfaceView createSurface(Context context) {
            SurfaceView result = new SurfaceView(context);
            result.setKeepScreenOn(true);
            result.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
            result.getHolder().setFormat(PixelFormat.OPAQUE);
            result.getHolder().setFixedSize(Optics.WIDTH, Optics.HEIGHT);
            result.getHolder().addCallback(this);
            return result;
        }

        void updateMode(int requested) {
            Display.Mode preferred = bestMode(display, requested);
            int id = preferred == null ? 0 : preferred.getModeId();
            if (id == modeId) return;
            modeId = id;
            requestedRate = preferred == null ? 0 : preferred.getRefreshRate();
            if (presentation != null) {
                Window window = presentation.getWindow();
                WindowManager.LayoutParams params = window.getAttributes();
                params.preferredDisplayModeId = id;
                window.setAttributes(params);
            } else if (manager != null && view != null) {
                WindowManager.LayoutParams params = (WindowManager.LayoutParams) view.getLayoutParams();
                params.preferredDisplayModeId = id;
                manager.updateViewLayout(view, params);
            }
            voteForRate();
            Log.i(TAG, "Display " + display.getDisplayId() + " " + display.getName()
                    + " active=" + display.getMode() + " preferred=" + preferred);
        }

        void updateSurface() {
            if (ending || this != output) return;
            Display.Mode active = display.getMode();
            Surface target = nativeMode(active) && surface != null && surface.isValid() ? surface : null;
            float hz = active.getRefreshRate();
            if (target == lastSurface) {
                if (target != null && hz != previousRate) {
                    previousRate = hz;
                    voteForRate();
                    renderer.outputRate(hz);
                    Log.i(TAG, "CV10 displayHz=" + hz);
                }
                return;
            }
            lastSurface = target;
            previousRate = hz;
            voteForRate();
            renderer.output(target, Optics.WIDTH, Optics.HEIGHT, hz);
            Log.i(TAG, "CV10 output surface=" + (target != null) + " displayHz=" + hz);
        }

        private void voteForRate() {
            if (surface == null || !surface.isValid()) return;
            try {
                if (Build.VERSION.SDK_INT >= 31) {
                    surface.setFrameRate(requestedRate, Surface.FRAME_RATE_COMPATIBILITY_FIXED_SOURCE,
                            Surface.CHANGE_FRAME_RATE_ALWAYS);
                } else {
                    surface.setFrameRate(requestedRate, Surface.FRAME_RATE_COMPATIBILITY_FIXED_SOURCE);
                }
            } catch (IllegalStateException ignored) {
                // The holder callback will vote again on its replacement surface.
            }
        }

        @Override public void surfaceCreated(SurfaceHolder holder) {}
        @Override public void surfaceChanged(SurfaceHolder holder, int format, int width, int height) {
            surface = holder.getSurface();
            lastSurface = null;
            updateSurface();
        }
        @Override public void surfaceDestroyed(SurfaceHolder holder) {
            surface = lastSurface = null;
            if (output == this && !ending) renderer.output(null, 0, 0, 0);
        }

        void close() {
            if (view != null) view.getHolder().removeCallback(this);
            renderer.output(null, 0, 0, 0);
            if (presentation != null) presentation.dismiss();
            if (manager != null && view != null) manager.removeViewImmediate(view);
        }
    }
}
