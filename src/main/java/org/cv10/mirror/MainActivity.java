// SPDX-License-Identifier: GPL-3.0-or-later
package org.cv10.mirror;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.le.BluetoothLeScanner;
import android.bluetooth.le.ScanCallback;
import android.bluetooth.le.ScanResult;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.pm.PackageManager;
import android.hardware.display.DisplayManager;
import android.hardware.usb.UsbManager;
import android.media.projection.MediaProjectionManager;
import android.os.Build;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.text.InputFilter;
import android.view.Display;
import android.view.View;
import android.view.WindowInsets;
import android.widget.Button;
import android.widget.EditText;
import android.widget.LinearLayout;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.Switch;
import android.widget.TextView;

import java.util.ArrayList;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.TreeSet;
import java.util.function.IntConsumer;

import rikka.shizuku.Shizuku;

public final class MainActivity extends Activity {
    private static final int CAPTURE = 100, BLUETOOTH = 101, NOTIFICATIONS = 102, SHIZUKU = 103;
    private final Handler main = new Handler(Looper.getMainLooper());
    private SharedPreferences options;
    private LinearLayout body;
    private TextView status, controller;
    private Button start, test, siemensStar;
    private BluetoothLeScanner scanner;
    private ScanCallback scan;
    private String controllerStatus;
    private final Runnable poll = new Runnable() {
        @Override public void run() {
            refreshStatus();
            main.postDelayed(this, 650);
        }
    };

    @Override public void onCreate(Bundle saved) {
        super.onCreate(saved);
        options = MirrorApp.options(this);
        ScrollView scroll = new ScrollView(this);
        body = new LinearLayout(this);
        body.setOrientation(LinearLayout.VERTICAL);
        int padding = dp(20);
        body.setPadding(padding, padding, padding, padding);
        scroll.setOnApplyWindowInsetsListener((view, insets) -> {
            var reserved = insets.getInsets(WindowInsets.Type.systemBars() | WindowInsets.Type.displayCutout());
            view.setPadding(reserved.left, reserved.top, reserved.right, reserved.bottom);
            return insets;
        });
        scroll.addView(body);
        setContentView(scroll);

        TextView title = line("CV10 投屏");
        title.setTextSize(28);
        status = line("");
        start = button("开始整屏投屏", this::toggleProjection);

        section("画面");
        toggle("跟随防抖", MirrorApp.FOLLOW, false);
        slider("回正速度", options.getInt(MirrorApp.RETURN_SPEED, Stabilizer.DEFAULT_RETURN_SPEED),
                Stabilizer.MIN_RETURN_SPEED, Stabilizer.MAX_RETURN_SPEED, "%",
                selected -> options.edit().putInt(MirrorApp.RETURN_SPEED, selected).apply());
        slider("画面大小", options.getInt(MirrorApp.SCREEN_SIZE, Optics.DEFAULT_SCREEN_SIZE),
                Optics.MIN_SCREEN_SIZE, Optics.MAX_SCREEN_SIZE, "%",
                selected -> options.edit().putInt(MirrorApp.SCREEN_SIZE, selected).apply());
        button("重新居中", () -> { if (MirrorService.running != null) MirrorService.running.recenter(); });
        test = button("双眼校准图", () -> toggleCalibration(CalibrationPattern.EYE_GRID));
        siemensStar = button("西门子星图（瞳距校准）", () -> toggleCalibration(CalibrationPattern.SIEMENS_STAR));
        slider("双眼水平补偿", Optics.clampCompensation(options.getInt(MirrorApp.COMPENSATION_PX, 0)),
                -Optics.MAX_COMPENSATION_PX, Optics.MAX_COMPENSATION_PX, " px",
                selected -> options.edit().putInt(MirrorApp.COMPENSATION_PX, selected).apply());
        button("眼镜刷新率", this::panelChoices);
        button("手机高刷", this::phoneChoices);

        section("声音与亮度");
        button("佩戴后媒体输出", this::audioChoices);
        button("投屏后手机亮度", this::brightnessChoices);
        toggle("投屏时延长亮屏时间", MirrorApp.KEEP_ON, true);

        section("CF20 空鼠");
        controller = line("");
        button("搜索 CF20", this::scanControllers);
        button("手动填写蓝牙地址", this::editAddress);
        button("取消连接", () -> setAddress(""));
        button("开启无障碍空鼠", () -> startActivity(new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)));

        section("系统授权");
        button("授权 Shizuku 高刷与音频", this::shizuku);
        button("授权手机亮度与亮屏时间", () -> appSettings(Settings.ACTION_MANAGE_WRITE_SETTINGS));
        button("授权通知中的停止按钮", () -> {
            if (checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED)
                requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, NOTIFICATIONS);
        });
        toggle("授权后使用外屏悬浮窗", MirrorService.PREFER_OVERLAY, true);
        button("授权外屏悬浮窗", () -> appSettings(Settings.ACTION_MANAGE_OVERLAY_PERMISSION));
        refreshStatus();
    }

    @Override protected void onResume() {
        super.onResume();
        ((MirrorApp) getApplication()).settings.refresh();
        if (MirrorService.running != null) MirrorService.running.reloadOptions();
        main.removeCallbacks(poll);
        main.post(poll);
    }

    @Override protected void onPause() {
        main.removeCallbacks(poll);
        super.onPause();
    }

    @Override protected void onDestroy() {
        stopScan();
        super.onDestroy();
    }

    private void refreshStatus() {
        MirrorService session = MirrorService.running;
        String notes = ((MirrorApp) getApplication()).settings.status;
        Display phone = getSystemService(DisplayManager.class).getDisplay(Compat.DEFAULT_DISPLAY);
        Display glass = MirrorService.findGlasses(this);
        boolean usb = Headset.find(getSystemService(UsbManager.class)) != null;
        StringBuilder summary = new StringBuilder(MirrorService.state);
        summary.append("\n手机 ").append(phone == null ? "未知" : MirrorService.formatHz(phone.getMode().getRefreshRate()));
        summary.append(" · 外屏 ").append(glass == null ? "未检测到" : MirrorService.formatHz(glass.getMode().getRefreshRate()));
        summary.append(" · CV10 USB ").append(usb ? "已连接" : "未检测到");
        if (session != null && session.submitHz() >= 0) {
            summary.append("\n应用提交约 ").append(MirrorService.formatHz((float) session.submitHz()));
        }
        if (!notes.isEmpty()) summary.append('\n').append(notes);
        updateText(status, summary.toString());
        updateText(start, session == null ? "开始整屏投屏" : "停止投屏");
        CalibrationPattern pattern = session == null ? CalibrationPattern.NONE : session.calibration();
        updateText(test, pattern == CalibrationPattern.EYE_GRID ? "返回手机画面" : "双眼校准图");
        updateText(siemensStar, pattern == CalibrationPattern.SIEMENS_STAR ? "结束星图校准" : "西门子星图（瞳距校准）");
        test.setEnabled(session != null);
        siemensStar.setEnabled(session != null);
        String address = options.getString(MirrorApp.CF20, "");
        String connection = address.isEmpty() ? "未选择手柄"
                : session == null ? "已选择手柄，投屏时连接" : session.controllerStatus();
        updateText(controller, (controllerStatus == null ? connection : controllerStatus)
                + (MouseAccessibility.connected == null ? " · 无障碍未开启" : " · 无障碍已开启"));
    }

    private void toggleCalibration(CalibrationPattern pattern) {
        if (MirrorService.running != null) MirrorService.running.toggleCalibration(pattern);
        refreshStatus();
    }

    private static void updateText(TextView view, String value) {
        if (!value.contentEquals(view.getText())) view.setText(value);
    }

    private void toggleProjection() {
        if (MirrorService.running != null) {
            startService(new Intent(this, MirrorService.class).setAction(MirrorService.STOP));
            return;
        }
        MediaProjectionManager manager = getSystemService(MediaProjectionManager.class);
        Intent capture = Build.VERSION.SDK_INT >= 34
                ? manager.createScreenCaptureIntent(
                        android.media.projection.MediaProjectionConfig.createConfigForDefaultDisplay())
                : manager.createScreenCaptureIntent();
        startActivityForResult(capture, CAPTURE);
    }

    @Override protected void onActivityResult(int request, int result, Intent data) {
        super.onActivityResult(request, result, data);
        if (request == CAPTURE && result == RESULT_OK && data != null) {
            startForegroundService(new Intent(this, MirrorService.class).setAction(MirrorService.START)
                    .putExtra(MirrorService.RESULT, result).putExtra(MirrorService.CONSENT, data));
        }
    }

    private void panelChoices() {
        Display display = MirrorService.findGlasses(this);
        ArrayList<Integer> values = new ArrayList<>();
        values.add(0);
        if (display != null) {
            TreeSet<Integer> supported = new TreeSet<>();
            for (Display.Mode mode : display.getSupportedModes())
                if (mode.getPhysicalWidth() == Optics.WIDTH && mode.getPhysicalHeight() == Optics.HEIGHT)
                    supported.add(Math.round(mode.getRefreshRate()));
            values.addAll(supported);
        }
        choose("眼镜刷新率", values.stream().map(hz -> hz == 0 ? "自动（优先原生高刷）" : hz + " Hz").toArray(String[]::new),
                values.indexOf(options.getInt(MirrorApp.PANEL, 0)),
                index -> options.edit().putInt(MirrorApp.PANEL, values.get(index)).apply());
    }

    private void phoneChoices() {
        Display phone = getSystemService(DisplayManager.class).getDisplay(Compat.DEFAULT_DISPLAY);
        ArrayList<String> values = new ArrayList<>();
        values.add("");
        if (phone != null) {
            TreeSet<Float> supported = new TreeSet<>();
            for (Display.Mode mode : phone.getSupportedModes()) {
                if (mode.getPhysicalWidth() == phone.getMode().getPhysicalWidth()
                        && mode.getPhysicalHeight() == phone.getMode().getPhysicalHeight()
                        && mode.getRefreshRate() > 60.5f) supported.add((float) Math.round(mode.getRefreshRate()));
            }
            for (float hz : supported) values.add(Float.toString(hz));
        }
        choose("手机高刷（需要 Shizuku）",
                values.stream().map(hz -> hz.isEmpty() ? "系统自动" : hz + " Hz").toArray(String[]::new),
                values.indexOf(options.getString(MirrorApp.PHONE, "")),
                index -> options.edit().putString(MirrorApp.PHONE, values.get(index)).apply());
    }

    private void audioChoices() {
        var values = java.util.List.of("", "headset", "exclude");
        choose("佩戴后媒体输出（需要 Shizuku）", new String[]{"保留系统路由", "优先 CV10 扬声器", "由系统选择其他输出"},
                values.indexOf(options.getString(MirrorApp.AUDIO, "")),
                index -> options.edit().putString(MirrorApp.AUDIO, values.get(index)).apply());
    }

    private void brightnessChoices() {
        int brightness = options.getInt(MirrorApp.BRIGHTNESS, -1);
        choose("投屏后手机亮度", new String[]{"保留原亮度", "系统最低", "自定义"},
                brightness < 0 ? 0 : brightness == 1 ? 1 : 2, index -> {
                    if (index < 2) {
                        options.edit().putInt(MirrorApp.BRIGHTNESS, index == 0 ? -1 : 1).apply();
                        if (index == 1 && !Settings.System.canWrite(this)) appSettings(Settings.ACTION_MANAGE_WRITE_SETTINGS);
                        return;
                    }
                    SeekBar seek = new SeekBar(this);
                    seek.setMin(1);
                    seek.setMax(255);
                    seek.setProgress(brightness > 1 ? brightness : 64);
                    new AlertDialog.Builder(this).setTitle("手机亮度").setView(seek).setNegativeButton("取消", null)
                            .setPositiveButton("保存", (dialog, item) -> {
                                options.edit().putInt(MirrorApp.BRIGHTNESS, seek.getProgress()).apply();
                                if (!Settings.System.canWrite(this)) appSettings(Settings.ACTION_MANAGE_WRITE_SETTINGS);
                            }).show();
                });
    }

    private void shizuku() {
        try {
            if (SessionSettings.authorized()) {
                message("无线调试 Shizuku 已授权");
            } else if (Shizuku.pingBinder() && Shizuku.getUid() == 2000) {
                Shizuku.requestPermission(SHIZUKU);
            } else {
                message("请先在 Shizuku 中通过无线调试启动服务。");
            }
        } catch (RuntimeException failure) {
            message("Shizuku 服务未连接");
        }
    }

    private void appSettings(String action) {
        startActivity(new Intent(action, Uri.parse("package:" + getPackageName())));
    }

    private void scanControllers() {
        if (checkSelfPermission(Manifest.permission.BLUETOOTH_SCAN) != PackageManager.PERMISSION_GRANTED
                || !Cv10ControllerLink.canConnect(this)) {
            requestPermissions(new String[]{Manifest.permission.BLUETOOTH_CONNECT, Manifest.permission.BLUETOOTH_SCAN}, BLUETOOTH);
            return;
        }
        stopScan();
        BluetoothAdapter adapter = Cv10ControllerLink.adapter(this);
        scanner = adapter == null ? null : adapter.getBluetoothLeScanner();
        if (scanner == null) {
            message("请开启手机蓝牙并唤醒 CF20。");
            return;
        }
        LinkedHashMap<String, String> found = new LinkedHashMap<>();
        controllerStatus = "正在搜索 CF20，请唤醒手柄";
        scan = new ScanCallback() {
            @Override public void onScanResult(int callbackType, ScanResult result) {
                if (scan != this || result.getScanRecord() == null) return;
                String name = result.getScanRecord().getDeviceName();
                if (name == null && checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT) == PackageManager.PERMISSION_GRANTED) {
                    try { name = result.getDevice().getName(); } catch (SecurityException ignored) {}
                }
                if (name != null) name = name.replaceAll("[\\p{Cntrl}]", "").trim();
                var uuids = result.getScanRecord().getServiceUuids();
                String label = name == null ? "" : name.toUpperCase(Locale.ROOT);
                boolean match = label.contains("HUAWEI CONTROLLER") || label.contains("CF20")
                        || (uuids != null && uuids.stream().anyMatch(u -> Cv10ControllerLink.SERVICE.equals(u.getUuid())));
                if (match) found.put(result.getDevice().getAddress(), name == null ? "CF20" : name);
            }
            @Override public void onScanFailed(int code) {
                if (scan != this) return;
                stopScan();
                controllerStatus = "蓝牙扫描失败 " + code;
            }
        };
        try {
            scanner.startScan(scan);
        } catch (SecurityException revoked) {
            stopScan();
            controllerStatus = "蓝牙权限不可用";
            return;
        }
        ScanCallback current = scan;
        main.postDelayed(() -> {
            if (current != scan || isFinishing()) return;
            stopScan();
            if (found.isEmpty()) {
                controllerStatus = "未找到 CF20，可重新搜索或填写地址";
                return;
            }
            String[] addresses = found.keySet().toArray(new String[0]);
            choose("选择 CF20", found.entrySet().stream().map(item -> item.getValue() + " · " + item.getKey())
                    .toArray(String[]::new), -1, index -> setAddress(addresses[index]));
            controllerStatus = null;
        }, 5000);
    }

    private void stopScan() {
        if (scanner != null && scan != null) {
            try { scanner.stopScan(scan); } catch (SecurityException ignored) {}
        }
        scanner = null;
        scan = null;
    }

    @Override public void onRequestPermissionsResult(int request, String[] names, int[] grants) {
        super.onRequestPermissionsResult(request, names, grants);
        if (request == BLUETOOTH && MirrorService.running != null) MirrorService.running.reloadOptions();
        if (request == BLUETOOTH && grants.length == 2 && grants[0] == PackageManager.PERMISSION_GRANTED
                && grants[1] == PackageManager.PERMISSION_GRANTED) scanControllers();
    }

    private void editAddress() {
        EditText address = new EditText(this);
        address.setSingleLine(true);
        address.setFilters(new InputFilter[]{new InputFilter.LengthFilter(17)});
        address.setHint("00:11:22:33:44:55");
        address.setText(options.getString(MirrorApp.CF20, ""));
        new AlertDialog.Builder(this).setTitle("CF20 蓝牙地址").setView(address)
                .setNegativeButton("取消", null).setPositiveButton("保存", (dialog, item) -> {
                    String value = address.getText().toString().trim().toUpperCase(Locale.ROOT);
                    if (!BluetoothAdapter.checkBluetoothAddress(value)) {
                        message("蓝牙地址格式不正确");
                        return;
                    }
                    setAddress(value);
                    if (!Cv10ControllerLink.canConnect(this)) {
                        requestPermissions(new String[]{Manifest.permission.BLUETOOTH_CONNECT}, BLUETOOTH);
                    }
                }).show();
    }

    private void setAddress(String value) {
        controllerStatus = null;
        options.edit().putString(MirrorApp.CF20, value).apply();
        refreshStatus();
    }

    private void choose(String title, String[] labels, int selected, IntConsumer onPick) {
        new AlertDialog.Builder(this).setTitle(title)
                .setSingleChoiceItems(labels, selected, (dialog, index) -> { dialog.dismiss(); onPick.accept(index); })
                .setNegativeButton("取消", null).show();
    }

    private void toggle(String title, String key, boolean fallback) {
        Switch value = new Switch(this);
        value.setText(title);
        value.setChecked(options.getBoolean(key, fallback));
        value.setMinHeight(dp(48));
        value.setOnCheckedChangeListener((button, checked) -> options.edit().putBoolean(key, checked).apply());
        body.addView(value);
    }

    private void slider(String title, int current, int min, int max, String unit, IntConsumer changed) {
        TextView label = line(title + " · " + current + unit);
        SeekBar bar = new SeekBar(this);
        bar.setMin(min);
        bar.setMax(max);
        bar.setProgress(current);
        bar.setContentDescription(title);
        bar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            @Override public void onProgressChanged(SeekBar seek, int value, boolean user) {
                label.setText(title + " · " + value + unit);
                if (user) changed.accept(value);
            }
            @Override public void onStartTrackingTouch(SeekBar seek) {}
            @Override public void onStopTrackingTouch(SeekBar seek) {}
        });
        body.addView(bar, new LinearLayout.LayoutParams(-1, dp(42)));
    }

    private void section(String name) {
        TextView label = line(name);
        label.setTextSize(19);
        label.setPadding(0, dp(16), 0, dp(4));
    }

    private Button button(String title, Runnable action) {
        Button button = new Button(this);
        button.setAllCaps(false);
        button.setText(title);
        button.setOnClickListener(view -> action.run());
        body.addView(button, new LinearLayout.LayoutParams(-1, -2));
        return button;
    }

    private TextView line(String value) {
        TextView text = new TextView(this);
        text.setText(value);
        text.setTextSize(15);
        text.setPadding(0, dp(4), 0, dp(6));
        body.addView(text);
        return text;
    }

    private void message(String value) {
        new AlertDialog.Builder(this).setMessage(value).setPositiveButton("确定", null).show();
    }

    private int dp(int size) { return Math.round(getResources().getDisplayMetrics().density * size); }
}
