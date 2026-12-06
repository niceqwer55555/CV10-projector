// SPDX-License-Identifier: GPL-3.0-or-later
package org.cv10.mirror;

import android.Manifest;
import android.app.Activity;
import android.app.AlertDialog;
import android.content.ActivityNotFoundException;
import android.bluetooth.BluetoothAdapter;
import android.bluetooth.BluetoothDevice;
import android.bluetooth.le.BluetoothLeScanner;
import android.bluetooth.le.ScanCallback;
import android.bluetooth.le.ScanResult;
import android.content.Intent;
import android.content.SharedPreferences;
import android.content.res.ColorStateList;
import android.content.pm.PackageManager;
import android.graphics.Typeface;
import android.graphics.drawable.GradientDrawable;
import android.graphics.drawable.RippleDrawable;
import android.graphics.drawable.StateListDrawable;
import android.hardware.display.DisplayManager;
import android.hardware.usb.UsbDevice;
import android.hardware.usb.UsbManager;
import android.media.projection.MediaProjectionManager;
import android.net.Uri;
import android.os.Bundle;
import android.os.Handler;
import android.os.Looper;
import android.provider.Settings;
import android.text.InputFilter;
import android.text.TextUtils;
import android.view.Display;
import android.view.Gravity;
import android.view.View;
import android.view.inputmethod.EditorInfo;
import android.widget.Button;
import android.widget.ArrayAdapter;
import android.widget.EditText;
import android.widget.ImageView;
import android.widget.LinearLayout;
import android.widget.ListPopupWindow;
import android.widget.RadioButton;
import android.widget.RadioGroup;
import android.widget.ScrollView;
import android.widget.SeekBar;
import android.widget.Switch;
import android.widget.TextView;
import android.widget.Toast;

import java.io.IOException;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.HashSet;
import java.util.LinkedHashMap;
import java.util.Locale;
import java.util.Objects;
import java.util.Set;
import java.util.TreeSet;
import java.util.function.Consumer;
import java.util.function.IntConsumer;
import java.util.function.IntFunction;

import rikka.shizuku.Shizuku;

public final class MainActivity extends Activity {
    private static final int CAPTURE = 100, BLUETOOTH = 101, NOTIFICATIONS = 102, SHIZUKU = 103, BLUETOOTH_GRANT = 104;
    private static final int IMPORT_CALIBRATION = 105, EXPORT_CALIBRATION = 106;
    private static final String[] HEAD_MODES = {"居中", "跟随", "悬浮"};
    private final Handler main = new Handler(Looper.getMainLooper());
    private SharedPreferences options;
    private LinearLayout column, body, allSettings, favoriteSettings;
    private ScrollView scroll;
    private TextView status, displayStatus, controller, permissionStatus;
    private TextView emptyFavorites, brightnessStatus;
    private Button start, recenter, test, siemensStar, requestUsb, authorize, calibrate, calibrationPresets, renamePreset;
    private SeekBar headsetBrightness;
    private UsbDevice brightnessDevice;
    private boolean brightnessBusy, brightnessRead, brightnessVisible;
    private int brightnessRequest, confirmedBrightness;
    private final LinkedHashMap<String, SettingRow> settingRows = new LinkedHashMap<>();
    private final Set<String> favorites = new HashSet<>();
    private boolean showingFavorites;
    private record SettingRow(LinearLayout home, LinearLayout view, Button star, String title) {}
    private ControlPointEditor calibrationEditor;
    private int documentRequest;
    private String exportProfile;
    private final Shizuku.OnRequestPermissionResultListener shizukuResult = this::shizukuResult;
    private BluetoothLeScanner scanner;
    private ScanCallback scan;
    private String controllerStatus;
    private boolean sessionActive;
    private final Runnable poll = new Runnable() {
        @Override public void run() {
            refreshStatus();
            main.postDelayed(this, 650);
        }
    };

    @Override public void onCreate(Bundle saved) {
        super.onCreate(saved);
        options = MirrorApp.options(this);
        favorites.addAll(options.getStringSet(MirrorApp.FAVORITE_SETTINGS, java.util.Collections.emptySet()));
        if (saved != null) {
            documentRequest = saved.getInt("calibrationDocumentRequest");
            exportProfile = saved.getString("calibrationExportProfile");
        }
        Shizuku.addRequestPermissionResultListener(shizukuResult);
        LinearLayout shell = stack();
        addCalibrationPresets(shell);
        RadioGroup pages = modeSelector(new String[]{"收藏", "全部设置"});
        addTopControl(shell, pages);
        scroll = new ScrollView(this);
        column = stack();
        column.setPadding(dp(16), dp(16), dp(16), dp(16));
        scroll.setFillViewport(true);
        scroll.setClipToPadding(false);
        scroll.addView(column);
        shell.addView(scroll, new LinearLayout.LayoutParams(-1, 0, 1));
        shell.setOnApplyWindowInsetsListener((view, insets) -> {
            int[] reserved = ApiCompat.systemBarInsets(insets);
            view.setPadding(reserved[0], reserved[1], reserved[2], reserved[3]);
            return insets;
        });
        addActions(shell);
        setContentView(shell);

        addHeader();
        favoriteSettings = card(column);
        body = favoriteSettings;
        emptyFavorites = hint("还没有收藏。在「全部设置」中点选项旁的 ☆ 即可添加。");
        emptyFavorites.setPadding(0, dp(12), 0, dp(12));
        allSettings = stack();
        column.addView(allSettings);
        addSettings();
        boolean openFavorites = saved == null || saved.getBoolean("showFavorites", true);
        pages.check(pages.getChildAt(openFavorites ? 0 : 1).getId());
        pages.setOnCheckedChangeListener((group, id) -> {
            showSettings(id == group.getChildAt(0).getId());
            scroll.scrollTo(0, 0);
            refreshStatus();
        });
        showSettings(openFavorites);
        refreshCalibrationPresets();
        refreshStatus();
    }

    private void addSettings() {
        section("画面");
        addHeadMode();
        addSurroundAngle();
        addModeSelector(StereoOptions.MODE, "实时 2D 转 3D", new String[]{"关闭", "视频", "游戏"},
                StereoOptions.read(options).mode(), index -> options.edit().putInt(StereoOptions.MODE, index).apply());
        toggle("沉浸模式", MirrorApp.AMBIENT_LIGHT, AmbientOptions.DEFAULT.enabled());
        addScreenSize("竖屏画面大小", MirrorApp.PORTRAIT_SIZE);
        SeekBar portraitOffset = addHeightOffset("竖屏高度偏移", MirrorApp.PORTRAIT_HEIGHT_OFFSET);
        addScreenSize("横屏画面大小", MirrorApp.LANDSCAPE_SIZE);
        SeekBar landscapeOffset = addHeightOffset("横屏高度偏移", MirrorApp.LANDSCAPE_HEIGHT_OFFSET);
        hint("正值向上，负值向下。");
        button("resetOffsets", "高度偏移归零", () -> {
            portraitOffset.setProgress(0);
            landscapeOffset.setProgress(0);
            options.edit().putInt(MirrorApp.PORTRAIT_HEIGHT_OFFSET, 0)
                    .putInt(MirrorApp.LANDSCAPE_HEIGHT_OFFSET, 0).apply();
        });
        button(MirrorApp.VIEW_DISTANCE, "虚拟距离", this::distanceChoices);
        toggle("显示手机触点", MirrorApp.SHOW_TOUCHES, MirrorApp.DEFAULT_SHOW_TOUCHES);

        expandableSection("立体设置", false);
        slider(StereoOptions.IPD_MM, "投影瞳距", StereoOptions.read(options).ipdMm(),
                StereoGeometry.MIN_IPD, StereoGeometry.MAX_IPD, " mm",
                value -> options.edit().putInt(StereoOptions.IPD_MM, value).apply());
        for (int mode = 1; mode <= 2; mode++) {
            boolean game = mode == 2;
            StereoOptions profile = StereoOptions.profile(options, mode);
            String name = game ? "游戏" : "视频";
            String modelKey = game ? StereoOptions.GAME_MODEL : StereoOptions.VIDEO_MODEL;
            String strengthKey = game ? StereoOptions.GAME_STRENGTH : StereoOptions.VIDEO_STRENGTH;
            addModeSelector(modelKey, name + "深度模型", new String[]{"ZipDepth", "MiDaS"}, profile.model().ordinal(),
                    index -> options.edit().putInt(modelKey, index).apply());
            slider(strengthKey, name + "立体强度", profile.strength(), 0, 100, "%",
                    value -> options.edit().putInt(strengthKey, value).apply());
            String popoutKey = game ? StereoOptions.GAME_POPOUT : StereoOptions.VIDEO_POPOUT;
            slider(popoutKey, name + "出屏范围", profile.popout(), 0, 100, "%",
                    value -> options.edit().putInt(popoutKey, value).apply());
        }
        hint("出屏范围越大，越多前景会落在屏幕前。选择 2、4 或 8 米虚拟距离，可以同时看见屏前和屏后的层次。");
        expandableSection("色光设置", false);
        addAmbientSettings();

        expandableSection("跟随与回正", MirrorApp.headMode(options) != MirrorApp.HeadMode.FIXED);
        hint("悬浮保持当前方向。用底部「重新居中」或长按 CF20 Home 回正。");
        slider(MirrorApp.RETURN_DELAY_MS, "回正延迟", options.getInt(MirrorApp.RETURN_DELAY_MS, Stabilizer.DEFAULT_RETURN_DELAY_MS),
                0, Stabilizer.MAX_RETURN_DELAY_MS, " ms",
                selected -> options.edit().putInt(MirrorApp.RETURN_DELAY_MS, selected).apply());
        hint("自动跟随时，戴上眼镜立即回正。之后偏离画面约 4° 并停稳才开始计时。");
        slider(MirrorApp.RETURN_SPEED, "回正速度", options.getInt(MirrorApp.RETURN_SPEED, Stabilizer.DEFAULT_RETURN_SPEED),
                Stabilizer.MIN_RETURN_SPEED, Stabilizer.MAX_RETURN_SPEED, "%",
                selected -> options.edit().putInt(MirrorApp.RETURN_SPEED, selected).apply());

        expandableSection("双眼校准", false);
        calibrate = button("controlPoints", "控制点补偿", this::editCalibration);
        button("importCalibration", "导入配置文件", this::importCalibration);
        renamePreset = button("renameEyePreset", "重命名当前眼位配置", this::renameCalibration);
        test = button("eyeGrid", "双眼校准图", () -> toggleCalibration(CalibrationPattern.EYE_GRID));
        siemensStar = button("siemensStar", "西门子星图", () -> toggleCalibration(CalibrationPattern.SIEMENS_STAR));

        expandableSection("刷新率", false);
        button(MirrorApp.PANEL, "眼镜刷新率", this::panelChoices);
        button(MirrorApp.PHONE, "手机高刷", this::phoneChoices);

        expandableSection("声音与亮度", false);
        button(MirrorApp.AUDIO, "媒体输出", this::audioChoices);
        addHeadsetBrightness();
        button(MirrorApp.BRIGHTNESS, "投屏后手机亮度", this::brightnessChoices);
        toggle("投屏时延长亮屏时间", MirrorApp.KEEP_ON, true);

        expandableSection("CF20 空鼠", false);
        controller = line("");
        button("scanCf20", "搜索 CF20", this::scanControllers);
        button(MirrorApp.CF20, "手动填写蓝牙地址", this::editAddress);
        button("disconnectCf20", "取消连接", () -> setAddress(""));
        slider(MirrorApp.CF20_PAD_SPEED, "触摸板速度", options.getInt(MirrorApp.CF20_PAD_SPEED, ControllerMouse.DEFAULT_PAD_SPEED),
                ControllerMouse.MIN_PAD_SPEED, ControllerMouse.MAX_PAD_SPEED, "%",
                selected -> options.edit().putInt(MirrorApp.CF20_PAD_SPEED, selected).apply());
        slider(MirrorApp.CF20_TRIGGER_ANGLE_TENTHS, "扳机拖动角度阈值", MirrorApp.triggerAngleTenths(options), 0, TriggerDrag.MAX_ANGLE_TENTHS,
                tenths -> getString(R.string.slider_angle_value, tenths / 10.0),
                tenths -> options.edit().putInt(MirrorApp.CF20_TRIGGER_ANGLE_TENTHS, tenths).apply());
        hint("触摸即按住，抬手松开。Home 短按回桌面，双击打开最近任务，短按后接长按重置手柄指向。");
        button("openAccessibility", "开启无障碍空鼠", () -> startActivity(new Intent(Settings.ACTION_ACCESSIBILITY_SETTINGS)));

        expandableSection("系统授权", false);
        authorize = button("authorizeShizuku", "通过 Shizuku 一键授权", this::shizuku);
        permissionStatus = hint("可开启附近设备、通知、修改系统设置、悬浮窗和 CV10 空鼠。");
        button("authorizeBluetooth", "授权附近设备", () -> requestPermissions(
                ApiCompat.bluetoothPermissions(), BLUETOOTH_GRANT));
        button("authorizeWriteSettings", "授权手机亮度与亮屏时间", () -> appSettings(Settings.ACTION_MANAGE_WRITE_SETTINGS));
        button("authorizeNotifications", "授权通知中的停止按钮", () -> {
            if (checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED)
                requestPermissions(new String[]{Manifest.permission.POST_NOTIFICATIONS}, NOTIFICATIONS);
        });
        toggle("授权后使用外屏悬浮窗", MirrorService.PREFER_OVERLAY, true);
        button("authorizeOverlay", "授权外屏悬浮窗", () -> appSettings(Settings.ACTION_MANAGE_OVERLAY_PERMISSION));
    }

    private void addHeader() {
        LinearLayout header = new LinearLayout(this);
        header.setGravity(Gravity.CENTER_VERTICAL);
        header.setMinimumHeight(dp(56));
        ImageView icon = new ImageView(this);
        icon.setImageResource(R.mipmap.ic_launcher);
        icon.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        header.addView(icon, new LinearLayout.LayoutParams(dp(44), dp(44)));
        TextView title = text("CV10 投屏", 22, R.color.projector_text);
        title.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        title.setAccessibilityHeading(true);
        LinearLayout.LayoutParams titlePosition = new LinearLayout.LayoutParams(0, -2, 1);
        titlePosition.setMarginStart(dp(10));
        header.addView(title, titlePosition);
        column.addView(header);
        body = card(column);
        body.setMinimumHeight(dp(72));
        status = line("");
        status.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        status.setCompoundDrawablePadding(dp(8));
        statusDot(false);
        displayStatus = hint("");
        requestUsb = actionButton("申请 CV10 USB 权限", this::requestUsbPermission);
        body.addView(requestUsb, new LinearLayout.LayoutParams(-1, -2));
    }

    private void requestUsbPermission() {
        UsbDevice device = Headset.find(getSystemService(UsbManager.class));
        ((MirrorApp) getApplication()).usbPermission.request(device);
        refreshStatus();
    }

    private void addHeadMode() {
        addModeSelector(MirrorApp.HEAD_MODE, "定位模式", HEAD_MODES, MirrorApp.headMode(options).ordinal(), index -> {
            options.edit().putString(MirrorApp.HEAD_MODE, MirrorApp.HeadMode.values()[index].name()).apply();
            refreshStatus();
        });
    }

    private void addCalibrationPresets(LinearLayout shell) {
        calibrationPresets = actionButton("", this::showCalibrationPresets);
        calibrationPresets.setSingleLine(true);
        calibrationPresets.setEllipsize(TextUtils.TruncateAt.END);
        addTopControl(shell, calibrationPresets);
    }

    private void addTopControl(LinearLayout shell, View control) {
        LinearLayout.LayoutParams size = new LinearLayout.LayoutParams(-1, -2);
        size.setMargins(dp(16), dp(5), dp(16), 0);
        shell.addView(control, size);
    }

    private void showCalibrationPresets() {
        var names = CalibrationPresets.names(options);
        names.add(0, CalibrationPresets.FACTORY);
        ListPopupWindow menu = new ListPopupWindow(this);
        menu.setAnchorView(calibrationPresets);
        menu.setWidth(calibrationPresets.getWidth());
        menu.setModal(true);
        menu.setAdapter(new ArrayAdapter<>(this, android.R.layout.simple_list_item_activated_1, names));
        menu.setOnItemClickListener((parent, view, position, id) -> {
            CalibrationPresets.select(options, names.get(position));
            refreshCalibrationPresets();
            menu.dismiss();
        });
        menu.show();
        menu.setSelection(names.indexOf(CalibrationPresets.selected(options)));
    }

    private void refreshCalibrationPresets() {
        String name = CalibrationPresets.selected(options);
        updateText(calibrationPresets, "眼位预设  ·  " + name + "  ▾");
        renamePreset.setEnabled(!CalibrationPresets.FACTORY.equals(name));
    }

    private void addActions(LinearLayout shell) {
        LinearLayout actions = new LinearLayout(this);
        actions.setBackgroundColor(getColor(R.color.projector_background));
        actions.setPadding(dp(16), dp(10), dp(16), dp(10));
        start = actionButton("开始整屏投屏", this::toggleProjection);
        start.setGravity(Gravity.CENTER);
        start.setMinHeight(dp(64));
        start.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        updateProjectionAction(false);
        actions.addView(start, new LinearLayout.LayoutParams(0, -1, 1));
        recenter = actionButton("重新居中", () -> {
            if (MirrorService.running != null) MirrorService.running.recenter();
        });
        recenter.setGravity(Gravity.CENTER);
        recenter.setTextColor(enabledText(R.color.projector_accent));
        recenter.setBackground(ripple(R.color.projector_control, R.color.projector_outline, 12, R.color.projector_ripple));
        LinearLayout.LayoutParams second = new LinearLayout.LayoutParams(-2, -1);
        second.setMarginStart(dp(8));
        actions.addView(recenter, second);
        shell.addView(actions, new LinearLayout.LayoutParams(-1, -2));
    }

    private void addModeSelector(String key, String title, String[] labels, int selected, IntConsumer changed) {
        LinearLayout target = setting(key, title);
        TextView label = text(title, 15, R.color.projector_text);
        label.setPadding(0, dp(8), 0, dp(4));
        target.addView(label);
        RadioGroup modes = modeSelector(labels);
        target.addView(modes, new LinearLayout.LayoutParams(-1, -2));
        modes.check(modes.getChildAt(selected).getId());
        modes.setOnCheckedChangeListener((group, id) -> {
            int index = group.indexOfChild(group.findViewById(id));
            if (index >= 0) changed.accept(index);
        });
    }

    private RadioGroup modeSelector(String[] labels) {
        RadioGroup modes = new RadioGroup(this);
        modes.setOrientation(LinearLayout.HORIZONTAL);
        modes.setPadding(dp(3), dp(3), dp(3), dp(3));
        modes.setBackground(shape(R.color.projector_background, R.color.projector_outline, 14));
        for (String label : labels) {
            modes.addView(modeButton(label), new RadioGroup.LayoutParams(0, -2, 1));
        }
        return modes;
    }

    private void addSurroundAngle() {
        SeekBar angle = slider(MirrorApp.SURROUND_ANGLE, "环绕角", MirrorApp.surroundAngle(options),
                0, ScreenProjection.MAX_SURROUND_ANGLE, "°",
                selected -> options.edit().putInt(MirrorApp.SURROUND_ANGLE, selected).apply());
        hint("角度越大，两侧越向你弯曲。0° 为平面。");
        button("resetSurround", "恢复 " + ScreenProjection.DEFAULT_SURROUND_ANGLE + "°", () -> {
            angle.setProgress(ScreenProjection.DEFAULT_SURROUND_ANGLE);
            options.edit().putInt(MirrorApp.SURROUND_ANGLE, ScreenProjection.DEFAULT_SURROUND_ANGLE).apply();
        });
    }

    private void addAmbientSettings() {
        AmbientOptions ambient = MirrorApp.ambientOptions(options);
        addModeSelector(MirrorApp.AMBIENT_LIFT_DARK, "色光亮度映射", new String[]{"线性", "暗部提亮"}, ambient.liftDark() ? 1 : 0,
                index -> options.edit().putBoolean(MirrorApp.AMBIENT_LIFT_DARK, index == 1).apply());
        slider(MirrorApp.AMBIENT_GAIN, "色光亮度增益", ambient.gainPercent(), 0, AmbientOptions.MAX_GAIN_PERCENT, "%",
                percent -> options.edit().putInt(MirrorApp.AMBIENT_GAIN, percent).apply());
        slider(MirrorApp.AMBIENT_SAMPLE, "采样宽度", ambient.samplePercent(), 1, AmbientOptions.MAX_SAMPLE_PERCENT, "%",
                percent -> options.edit().putInt(MirrorApp.AMBIENT_SAMPLE, percent).apply());
        hint("从边缘向画面内取色，百分比按画面宽或高计算。");

        LinearLayout angle = stack();
        LinearLayout ratio = stack();
        addModeSelector(MirrorApp.AMBIENT_RELATIVE_WIDTH, "色光宽度", new String[]{"固定角度", "画面比例"}, ambient.relativeWidth() ? 1 : 0, index -> {
            boolean relative = index == 1;
            angle.setVisibility(relative ? View.GONE : View.VISIBLE);
            ratio.setVisibility(relative ? View.VISIBLE : View.GONE);
            options.edit().putBoolean(MirrorApp.AMBIENT_RELATIVE_WIDTH, relative).apply();
        });
        LinearLayout parent = body;
        parent.addView(angle);
        parent.addView(ratio);
        body = angle;
        slider(MirrorApp.AMBIENT_ANGLE, "色光角度", ambient.angleDegrees(), 1, AmbientOptions.MAX_ANGLE_DEGREES, "°",
                degrees -> options.edit().putInt(MirrorApp.AMBIENT_ANGLE, degrees).apply());
        body = ratio;
        slider(MirrorApp.AMBIENT_WIDTH, "色光比例", ambient.widthPercent(), 1, AmbientOptions.MAX_WIDTH_PERCENT, "%",
                percent -> options.edit().putInt(MirrorApp.AMBIENT_WIDTH, percent).apply());
        hint("每侧色光占画面相应宽或高的比例。");
        body = parent;
        angle.setVisibility(ambient.relativeWidth() ? View.GONE : View.VISIBLE);
        ratio.setVisibility(ambient.relativeWidth() ? View.VISIBLE : View.GONE);
    }

    private void addScreenSize(String label, String preference) {
        slider(preference, label, MirrorApp.screenSize(options, preference),
                Optics.MIN_SCREEN_SIZE, Optics.MAX_SCREEN_SIZE, "%",
                selected -> options.edit().putInt(preference, selected).apply());
    }

    private SeekBar addHeightOffset(String label, String preference) {
        return slider(preference, label, MirrorApp.heightOffset(options, preference),
                -ScreenProjection.MAX_HEIGHT_OFFSET, ScreenProjection.MAX_HEIGHT_OFFSET, "%",
                selected -> options.edit().putInt(preference, selected).apply());
    }

    private void distanceChoices() {
        var distances = java.util.Arrays.asList(0, 2, 4, 8);
        choose("虚拟距离（双眼视差）", new String[]{"原始", "约 2 米", "约 4 米", "约 8 米"},
                distances.indexOf(options.getInt(MirrorApp.VIEW_DISTANCE, 0)),
                index -> options.edit().putInt(MirrorApp.VIEW_DISTANCE, distances.get(index)).apply());
    }

    private void statusDot(boolean active) {
        GradientDrawable dot = shape(active ? R.color.projector_accent : R.color.projector_muted, 0, 4);
        dot.setBounds(0, 0, dp(8), dp(8));
        status.setCompoundDrawablesRelative(dot, null, null, null);
    }

    private void updateProjectionAction(boolean active) {
        int fill = active ? R.color.projector_stop : R.color.projector_accent;
        int ink = active ? R.color.projector_stop_ink : R.color.projector_ink;
        updateText(start, active ? "停止投屏" : "开始整屏投屏");
        start.setTextColor(getColor(ink));
        start.setBackground(ripple(fill, 0, 12, R.color.projector_dark_ripple));
    }

    private RadioButton modeButton(String label) {
        RadioButton button = new RadioButton(this);
        button.setId(View.generateViewId());
        button.setText(label);
        button.setTextSize(15);
        button.setGravity(Gravity.CENTER);
        button.setButtonDrawable(null);
        button.setMinHeight(dp(48));
        int[] checked = {android.R.attr.state_checked};
        button.setTextColor(new ColorStateList(new int[][]{checked, {}},
                new int[]{getColor(R.color.projector_ink), getColor(R.color.projector_text)}));
        StateListDrawable fill = new StateListDrawable();
        fill.addState(checked, shape(R.color.projector_accent, 0, 11));
        fill.addState(new int[0], shape(R.color.projector_background, 0, 11));
        button.setBackground(new RippleDrawable(ColorStateList.valueOf(getColor(R.color.projector_ripple)),
                fill, shape(R.color.projector_text, 0, 11)));
        return button;
    }

    @Override protected void onResume() {
        super.onResume();
        if (MirrorService.running != null) MirrorService.running.reloadOptions();
        ((MirrorApp) getApplication()).settings.retryAudio();
        main.removeCallbacks(poll);
        main.post(poll);
    }

    @Override protected void onPause() {
        main.removeCallbacks(poll);
        super.onPause();
    }

    @Override protected void onStop() {
        if (calibrationEditor != null && documentRequest != EXPORT_CALIBRATION) calibrationEditor.dismiss();
        super.onStop();
    }

    @Override protected void onSaveInstanceState(Bundle out) {
        super.onSaveInstanceState(out);
        out.putBoolean("showFavorites", showingFavorites);
        out.putInt("calibrationDocumentRequest", documentRequest);
        out.putString("calibrationExportProfile", exportProfile);
    }

    @Override protected void onDestroy() {
        if (calibrationEditor != null) calibrationEditor.dismiss();
        Shizuku.removeRequestPermissionResultListener(shizukuResult);
        stopScan();
        super.onDestroy();
    }

    private void refreshStatus() {
        MirrorService session = MirrorService.running;
        String notes = ((MirrorApp) getApplication()).settings.status;
        Display phone = getSystemService(DisplayManager.class).getDisplay(Display.DEFAULT_DISPLAY);
        Display glass = MirrorService.findGlasses(this);
        UsbManager usb = getSystemService(UsbManager.class);
        UsbDevice device = Headset.find(usb);
        boolean authorized = device != null && usb.hasPermission(device);
        boolean requesting = ((MirrorApp) getApplication()).usbPermission.isPending(device);
        updateText(status, MirrorService.state);
        StringBuilder summary = new StringBuilder("手机 ");
        summary.append(phone == null ? "未知" : MirrorService.formatHz(phone.getMode().getRefreshRate()));
        summary.append(" · 外屏 ").append(glass == null ? "未检测到" : MirrorService.formatHz(glass.getMode().getRefreshRate()));
        String usbStatus = device == null ? "未检测到"
                : authorized ? "已授权" : requesting ? "正在申请" : "已连接，待授权";
        summary.append(" · CV10 USB ").append(usbStatus);
        requestUsb.setVisibility(device != null && !authorized ? View.VISIBLE : View.GONE);
        requestUsb.setEnabled(!requesting);
        refreshHeadsetBrightness(usb, authorized ? device : null);
        if (session != null && session.submitHz() >= 0) {
            summary.append("\n应用提交约 ").append(MirrorService.formatHz((float) session.submitHz()));
        }
        if (session != null && !session.stereoStatus().isEmpty()) summary.append('\n').append(session.stereoStatus());
        if (!notes.isEmpty()) summary.append('\n').append(notes);
        updateText(displayStatus, summary.toString());
        if (sessionActive != (session != null)) {
            sessionActive = session != null;
            brightnessRead = false;
            updateProjectionAction(sessionActive);
            statusDot(sessionActive);
        }
        recenter.setEnabled(session != null && MirrorApp.headMode(options) != MirrorApp.HeadMode.FIXED);
        CalibrationPattern pattern = session == null ? CalibrationPattern.NONE : session.calibration();
        updateText(test, pattern == CalibrationPattern.EYE_GRID ? "返回手机画面" : "双眼校准图");
        updateText(siemensStar, pattern == CalibrationPattern.SIEMENS_STAR ? "结束星图预览" : "西门子星图");
        test.setEnabled(session != null);
        siemensStar.setEnabled(session != null);
        calibrate.setEnabled(session != null);
        if (session == null && calibrationEditor != null) calibrationEditor.dismiss();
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

    private void editCalibration() {
        MirrorService session = MirrorService.running;
        if (session == null || calibrationEditor != null) return;
        calibrationEditor = new ControlPointEditor(this, CalibrationPresets.active(options),
                session::previewCalibration, this::saveCalibration, this::exportCalibration, () -> {
                    calibrationEditor = null;
                    session.finishCalibration();
                });
        calibrationEditor.show();
    }

    private void saveCalibration(ControlPointCalibration field) {
        ControlPointEditor editor = calibrationEditor;
        if (editor == null) return;
        String selected = CalibrationPresets.selected(options);
        String replacing = CalibrationPresets.FACTORY.equals(selected) ? null : selected;
        String suggested = replacing == null ? CalibrationPresets.nextName(options) : replacing;
        askPresetName("保存眼位配置", suggested, replacing, name -> {
            if (editor != calibrationEditor) return;
            storeCalibration(name, field);
            editor.dismiss();
        });
    }

    private void storeCalibration(String name, ControlPointCalibration field) {
        CalibrationPresets.save(options, name, field);
        refreshCalibrationPresets();
        Toast.makeText(this, "已保存并应用配置", Toast.LENGTH_SHORT).show();
    }

    private void renameCalibration() {
        String selected = CalibrationPresets.selected(options);
        if (CalibrationPresets.FACTORY.equals(selected)) return;
        askPresetName("重命名眼位配置", selected, selected, name -> {
            CalibrationPresets.rename(options, selected, name);
            refreshCalibrationPresets();
        });
    }

    private void askPresetName(String title, String suggested, String replacing, Consumer<String> confirmed) {
        LinearLayout content = stack();
        content.setPadding(dp(20), 0, dp(20), 0);
        EditText input = new EditText(this);
        input.setSingleLine(true);
        input.setHint("配置名称");
        input.setFilters(new InputFilter[]{new InputFilter.LengthFilter(CalibrationPresets.NAME_LIMIT)});
        input.setText(suggested);
        input.selectAll();
        content.addView(input);
        AlertDialog dialog = new AlertDialog.Builder(this).setTitle(title).setView(content)
                .setNegativeButton("取消", null).setPositiveButton("保存", null).create();
        dialog.setOnShowListener(window -> {
            Runnable save = () -> {
                String name = input.getText().toString().strip();
                if (!CalibrationPresets.nameAvailable(options, name, replacing)) {
                    input.setError(name.isEmpty() ? "请输入配置名称" : "请使用未被占用的名称");
                    return;
                }
                dialog.dismiss();
                confirmed.accept(name);
            };
            dialog.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener(view -> save.run());
            input.setOnEditorActionListener((view, action, event) -> {
                if (action != EditorInfo.IME_ACTION_DONE) return false;
                save.run();
                return true;
            });
            input.requestFocus();
        });
        input.setImeOptions(EditorInfo.IME_ACTION_DONE);
        dialog.show();
    }

    private void importCalibration() {
        chooseCalibrationDocument(IMPORT_CALIBRATION, new Intent(Intent.ACTION_OPEN_DOCUMENT)
                .addCategory(Intent.CATEGORY_OPENABLE).setType("*/*"), null);
    }

    private void exportCalibration(ControlPointCalibration field) {
        chooseCalibrationDocument(EXPORT_CALIBRATION, new Intent(Intent.ACTION_CREATE_DOCUMENT)
                .addCategory(Intent.CATEGORY_OPENABLE).setType("application/octet-stream")
                .putExtra(Intent.EXTRA_TITLE, "CV10-校准.cv10"), field.encode());
    }

    private void chooseCalibrationDocument(int request, Intent intent, String profile) {
        if (documentRequest != 0) return;
        documentRequest = request;
        exportProfile = profile;
        try {
            startActivityForResult(intent, request);
        } catch (ActivityNotFoundException unavailable) {
            documentRequest = 0;
            exportProfile = null;
            Toast.makeText(this, "无法打开系统文件选择器", Toast.LENGTH_SHORT).show();
        }
    }

    private void readCalibrationFile(Uri uri) {
        new Thread(() -> {
            try (var input = getContentResolver().openInputStream(uri)) {
                if (input == null) throw new IOException("Unable to open profile");
                byte[] bytes = input.readNBytes(ControlPointCalibration.MAX_FILE_BYTES + 1);
                if (bytes.length > ControlPointCalibration.MAX_FILE_BYTES) throw new IOException("Profile too large");
                ControlPointCalibration field = ControlPointCalibration.decode(new String(bytes, StandardCharsets.UTF_8));
                main.post(() -> {
                    if (isDestroyed()) return;
                    askPresetName("命名导入的眼位配置", CalibrationPresets.nextName(options), null,
                            name -> storeCalibration(name, field));
                });
            } catch (IOException | IllegalArgumentException | SecurityException invalid) {
                calibrationFileMessage("导入失败。请选择有效的 CV10 校准文件。");
            }
        }, "CV10 calibration import").start();
    }

    private void writeCalibrationFile(Uri uri, String profile) {
        new Thread(() -> {
            try (var output = getContentResolver().openOutputStream(uri, "wt")) {
                if (output == null) throw new IOException("Unable to open destination");
                output.write(profile.getBytes(StandardCharsets.UTF_8));
                output.flush();
            } catch (IOException | SecurityException failed) {
                calibrationFileMessage("未能写入校准文件");
                return;
            }
            calibrationFileMessage("已导出校准文件");
        }, "CV10 calibration export").start();
    }

    private void calibrationFileMessage(String message) {
        main.post(() -> {
            if (!isDestroyed()) Toast.makeText(this, message, Toast.LENGTH_SHORT).show();
        });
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
        startActivityForResult(ApiCompat.screenCaptureIntent(manager), CAPTURE);
    }

    @Override protected void onActivityResult(int request, int result, Intent data) {
        super.onActivityResult(request, result, data);
        if (request == CAPTURE && result == RESULT_OK && data != null) {
            startForegroundService(new Intent(this, MirrorService.class).setAction(MirrorService.START)
                    .putExtra(MirrorService.RESULT, result).putExtra(MirrorService.CONSENT, data));
        }
        if (request == IMPORT_CALIBRATION || request == EXPORT_CALIBRATION) {
            documentRequest = 0;
            String profile = exportProfile;
            exportProfile = null;
            Uri uri = result == RESULT_OK && data != null ? data.getData() : null;
            if (uri == null) return;
            if (request == IMPORT_CALIBRATION) readCalibrationFile(uri);
            else if (profile != null) writeCalibrationFile(uri, profile);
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
        Display phone = getSystemService(DisplayManager.class).getDisplay(Display.DEFAULT_DISPLAY);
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
                values.indexOf(MirrorApp.phoneRate(options, phone)),
                index -> options.edit().putString(MirrorApp.PHONE, values.get(index)).apply());
    }

    private void audioChoices() {
        var values = java.util.Arrays.asList("", "usb", "speaker", "headset", "exclude");
        choose("媒体输出（需要 Shizuku）",
                new String[]{"保留系统路由", "连接时使用 CV10 USB 扬声器", "投屏时使用手机扬声器",
                        "佩戴后优先 CV10 USB 扬声器", "佩戴后由系统选择其他输出"},
                values.indexOf(options.getString(MirrorApp.AUDIO, MirrorApp.DEFAULT_AUDIO)), index -> {
                    options.edit().putString(MirrorApp.AUDIO, values.get(index)).apply();
                    if (MirrorService.running == null) ((MirrorApp) getApplication()).settings.refresh();
                });
    }

    private void addHeadsetBrightness() {
        String title = "眼镜亮度";
        LinearLayout field = setting(MirrorApp.HEADSET_BRIGHTNESS, title);
        confirmedBrightness = savedHeadsetBrightness();
        headsetBrightness = seekBar(field, title, confirmedBrightness, 0, Headset.BRIGHTNESS_MAX,
                level -> getString(R.string.slider_value, level + 1, " 档"), true, this::applyHeadsetBrightness);
        brightnessStatus = text("连接 CV10 并允许 USB 访问后可调节。", 13, R.color.projector_muted);
        brightnessStatus.setPadding(0, 0, 0, dp(6));
        field.addView(brightnessStatus);
    }

    private int savedHeadsetBrightness() {
        int saved = MirrorApp.headsetBrightness(options);
        return saved >= 0 ? saved : Headset.BRIGHTNESS_MAX;
    }

    private void refreshHeadsetBrightness(UsbManager usb, UsbDevice device) {
        if (!Objects.equals(brightnessDevice, device)) {
            brightnessRequest++;
            brightnessDevice = device;
            brightnessRead = brightnessBusy = false;
            confirmedBrightness = savedHeadsetBrightness();
            headsetBrightness.setProgress(confirmedBrightness);
            showBrightnessStatus(device == null ? "连接 CV10 并允许 USB 访问后可调节。" : "");
        }
        boolean visible = headsetBrightness.isShown();
        if (visible && !brightnessVisible) brightnessRead = false;
        brightnessVisible = visible;
        if (device != null && !brightnessRead && !brightnessBusy && visible) {
            int request = ++brightnessRequest;
            brightnessRead = brightnessBusy = true;
            Headset.readBrightness(usb, result -> main.post(() -> {
                if (isFinishing() || isDestroyed() || request != brightnessRequest) return;
                brightnessBusy = false;
                if (result >= 0) confirmedBrightness = result;
                headsetBrightness.setProgress(confirmedBrightness);
                headsetBrightness.setEnabled(true);
                showBrightnessStatus(result >= 0 ? "" : "暂时无法读取眼镜亮度，可拖动滑条重试。");
            }));
        }
        headsetBrightness.setEnabled(device != null && !brightnessBusy);
    }

    private void applyHeadsetBrightness(int level) {
        if (brightnessDevice == null || brightnessBusy) return;
        if (brightnessRead && level == confirmedBrightness && brightnessStatus.getText().length() == 0) {
            options.edit().putInt(MirrorApp.HEADSET_BRIGHTNESS, level).apply();
            return;
        }
        int request = ++brightnessRequest;
        brightnessRead = brightnessBusy = true;
        headsetBrightness.setEnabled(false);
        UsbManager usb = getSystemService(UsbManager.class);
        Headset.setBrightness(usb, level, result -> main.post(() -> {
            if (result >= 0) options.edit().putInt(MirrorApp.HEADSET_BRIGHTNESS, result).apply();
            if (isFinishing() || isDestroyed() || request != brightnessRequest) return;
            brightnessBusy = false;
            if (result >= 0) confirmedBrightness = result;
            headsetBrightness.setProgress(confirmedBrightness);
            headsetBrightness.setEnabled(true);
            String feedback = "";
            if (result == Headset.BRIGHTNESS_UNAVAILABLE) feedback = "请确认 CV10 已连接并允许 USB 访问。";
            else if (result < 0) feedback = "眼镜亮度设置失败，请重试。";
            showBrightnessStatus(feedback);
        }));
    }

    private void showBrightnessStatus(String feedback) {
        updateText(brightnessStatus, feedback);
        brightnessStatus.setVisibility(feedback.isEmpty() ? View.GONE : View.VISIBLE);
    }

    private void brightnessChoices() {
        int brightness = options.getInt(MirrorApp.BRIGHTNESS, MirrorApp.DEFAULT_PHONE_BRIGHTNESS);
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
        if (((MirrorApp) getApplication()).settings.shizukuPaused) {
            permissionStatus.setText("外屏切换中，请稍后重试授权");
            return;
        }
        try {
            if (SessionSettings.authorized()) {
                grantPermissions();
            } else if (Shizuku.pingBinder() && Shizuku.getUid() == 2000) {
                Shizuku.requestPermission(SHIZUKU);
            } else {
                permissionStatus.setText(missingPermissions().isEmpty() ? R.string.permissions_retained : R.string.shizuku_start);
                requestUsbPermission();
            }
        } catch (RuntimeException failure) {
            permissionStatus.setText(R.string.shizuku_disconnected);
        }
    }

    private void shizukuResult(int code, int result) {
        if (code != SHIZUKU) return;
        main.post(() -> {
            if (isFinishing() || isDestroyed()) return;
            if (result == PackageManager.PERMISSION_GRANTED) grantPermissions();
            else permissionStatus.setText(R.string.shizuku_denied);
        });
    }

    private void grantPermissions() {
        authorize.setEnabled(false);
        permissionStatus.setText("正在设置权限…");
        ((MirrorApp) getApplication()).settings.grantPermissions(result -> main.postDelayed(() -> {
            if (isFinishing() || isDestroyed()) return;
            authorize.setEnabled(true);
            if (MirrorService.running != null) MirrorService.running.reloadOptions();

            ArrayList<String> missing = missingPermissions();
            String statusText = result.isEmpty() ? "已检查系统授权。" : result + "。";
            if (!missing.isEmpty()) statusText += "仍待开启或连接：" + String.join("、", missing) + "。";
            permissionStatus.setText(statusText);
            requestUsbPermission();
        }, 700));
    }

    private ArrayList<String> missingPermissions() {
        ArrayList<String> missing = new ArrayList<>();
        if (!ApiCompat.bluetoothScanReady(this)) missing.add("附近设备");
        if (!granted(Manifest.permission.POST_NOTIFICATIONS)) missing.add("通知");
        if (!Settings.System.canWrite(this)) missing.add("修改系统设置");
        if (!Settings.canDrawOverlays(this)) missing.add("悬浮窗");
        if (MouseAccessibility.connected == null) missing.add("CV10 空鼠无障碍");
        return missing;
    }

    private boolean granted(String permission) {
        return checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED;
    }

    private void appSettings(String action) {
        startActivity(new Intent(action, Uri.parse("package:" + getPackageName())));
    }

    private void scanControllers() {
        if (!ApiCompat.bluetoothScanReady(this)) {
            requestPermissions(ApiCompat.bluetoothPermissions(), BLUETOOTH);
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
            String[] addresses = found.keySet().toArray(String[]::new);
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
        if ((request == BLUETOOTH || request == BLUETOOTH_GRANT) && MirrorService.running != null)
            MirrorService.running.reloadOptions();
        if (request == BLUETOOTH && grants.length > 0 && ApiCompat.bluetoothScanReady(this)) scanControllers();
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
        setting(key, title).addView(value);
    }

    private SeekBar slider(String key, String title, int current, int min, int max, String unit, IntConsumer changed) {
        return slider(key, title, current, min, max, progress -> getString(R.string.slider_value, progress, unit), changed);
    }

    private SeekBar slider(String key, String title, int current, int min, int max, IntFunction<String> format, IntConsumer changed) {
        return seekBar(setting(key, title), title, current, min, max, format, false, changed);
    }

    private SeekBar seekBar(LinearLayout target, String title, int current, int min, int max, IntFunction<String> format,
                            boolean confirmOnRelease, IntConsumer changed) {
        LinearLayout field = new LinearLayout(this);
        field.setGravity(Gravity.CENTER_VERTICAL);
        field.setPadding(0, dp(8), 0, 0);
        field.addView(text(title, 15, R.color.projector_text), new LinearLayout.LayoutParams(0, -2, 1));
        TextView value = text("", 14, R.color.projector_accent);
        value.setTypeface(Typeface.MONOSPACE);
        value.setPadding(dp(8), dp(3), dp(8), dp(3));
        value.setBackground(shape(R.color.projector_background, 0, 6));
        value.setImportantForAccessibility(View.IMPORTANT_FOR_ACCESSIBILITY_NO);
        field.addView(value);
        target.addView(field);
        SeekBar bar = new SeekBar(this);
        bar.setMin(min);
        bar.setMax(max);
        bar.setProgress(current);
        value.setText(format.apply(bar.getProgress()));
        bar.setStateDescription(value.getText());
        bar.setContentDescription(title);
        bar.setOnSeekBarChangeListener(new SeekBar.OnSeekBarChangeListener() {
            private boolean tracking;
            @Override public void onProgressChanged(SeekBar seek, int progress, boolean user) {
                value.setText(format.apply(progress));
                seek.setStateDescription(value.getText());
                if (user && !tracking) changed.accept(progress);
            }
            @Override public void onStartTrackingTouch(SeekBar seek) { tracking = confirmOnRelease; }
            @Override public void onStopTrackingTouch(SeekBar seek) {
                if (tracking) {
                    tracking = false;
                    changed.accept(seek.getProgress());
                }
            }
        });
        target.addView(bar, new LinearLayout.LayoutParams(-1, dp(48)));
        return bar;
    }

    private LinearLayout setting(String key, String title) {
        LinearLayout home = stack();
        body.addView(home, new LinearLayout.LayoutParams(-1, -2));
        LinearLayout row = new LinearLayout(this);
        home.addView(row, new LinearLayout.LayoutParams(-1, -2));
        LinearLayout controls = stack();
        row.addView(controls, new LinearLayout.LayoutParams(0, -2, 1));
        Button star = actionButton("", () -> {
            if (!favorites.add(key)) favorites.remove(key);
            options.edit().putStringSet(MirrorApp.FAVORITE_SETTINGS, new HashSet<>(favorites)).apply();
            placeSetting(key, settingRows.get(key));
            emptyFavorites.setVisibility(favoriteSettings.getChildCount() == 1 ? View.VISIBLE : View.GONE);
        });
        star.setGravity(Gravity.CENTER);
        star.setPadding(0, 0, 0, 0);
        star.setTextSize(21);
        row.addView(star, new LinearLayout.LayoutParams(dp(48), dp(48)));
        settingRows.put(key, new SettingRow(home, row, star, title));
        return controls;
    }

    private void placeSetting(String key, SettingRow setting) {
        boolean favorite = favorites.contains(key);
        LinearLayout destination = showingFavorites && favorite ? favoriteSettings : setting.home();
        if (setting.view().getParent() != destination) {
            ((LinearLayout) setting.view().getParent()).removeView(setting.view());
            destination.addView(setting.view());
        }
        setting.star().setText(favorite ? "★" : "☆");
        setting.star().setTextColor(getColor(favorite ? R.color.projector_accent : R.color.projector_muted));
        setting.star().setContentDescription((favorite ? "取消收藏：" : "收藏：") + setting.title());
    }

    private void showSettings(boolean favoritePage) {
        showingFavorites = favoritePage;
        settingRows.forEach(this::placeSetting);
        emptyFavorites.setVisibility(favoriteSettings.getChildCount() == 1 ? View.VISIBLE : View.GONE);
        favoriteSettings.setVisibility(favoritePage ? View.VISIBLE : View.GONE);
        allSettings.setVisibility(favoritePage ? View.GONE : View.VISIBLE);
    }

    private void section(String name) {
        body = card(allSettings);
        TextView label = line(name);
        label.setTextSize(20);
        label.setTypeface(Typeface.create("sans-serif-medium", Typeface.NORMAL));
        label.setAccessibilityHeading(true);
    }

    private void expandableSection(String name, boolean expanded) {
        LinearLayout card = card(allSettings);
        LinearLayout contents = stack();
        contents.setVisibility(expanded ? View.VISIBLE : View.GONE);
        Button header = actionButton("", () -> {});
        header.setTextSize(16);
        header.setMinHeight(dp(54));
        header.setAccessibilityHeading(true);
        header.setText(expanded ? name + "  −" : name + "  +");
        header.setContentDescription(name);
        header.setStateDescription(expanded ? "已展开" : "已折叠");
        header.setOnClickListener(view -> {
            boolean open = contents.getVisibility() != View.VISIBLE;
            contents.setVisibility(open ? View.VISIBLE : View.GONE);
            header.setText(open ? name + "  −" : name + "  +");
            header.setStateDescription(open ? "已展开" : "已折叠");
        });
        card.addView(header, new LinearLayout.LayoutParams(-1, -2));
        card.addView(contents, new LinearLayout.LayoutParams(-1, -2));
        body = contents;
    }

    private LinearLayout stack() {
        LinearLayout layout = new LinearLayout(this);
        layout.setOrientation(LinearLayout.VERTICAL);
        return layout;
    }

    private LinearLayout card(LinearLayout container) {
        LinearLayout panel = stack();
        panel.setPadding(dp(16), dp(8), dp(16), dp(8));
        panel.setBackground(shape(R.color.projector_panel, R.color.projector_outline, 12));
        LinearLayout.LayoutParams position = new LinearLayout.LayoutParams(-1, -2);
        position.topMargin = dp(12);
        container.addView(panel, position);
        return panel;
    }

    private Button button(String key, String title, Runnable action) {
        Button button = actionButton(title, action);
        setting(key, title).addView(button, new LinearLayout.LayoutParams(-1, -2));
        return button;
    }

    private Button actionButton(String title, Runnable action) {
        Button button = new Button(this);
        button.setAllCaps(false);
        button.setText(title);
        button.setTextSize(15);
        button.setTextColor(enabledText(R.color.projector_text));
        button.setGravity(Gravity.CENTER_VERTICAL | Gravity.START);
        button.setMinHeight(dp(48));
        button.setPadding(dp(10), dp(4), dp(10), dp(4));
        button.setStateListAnimator(null);
        button.setBackground(ripple(R.color.projector_panel, 0, 10, R.color.projector_ripple));
        button.setOnClickListener(view -> action.run());
        return button;
    }

    private TextView line(String value) {
        TextView text = text(value, 15, R.color.projector_text);
        text.setPadding(0, dp(4), 0, dp(6));
        body.addView(text);
        return text;
    }

    private TextView hint(String value) {
        TextView hint = text(value, 13, R.color.projector_muted);
        hint.setPadding(0, dp(2), 0, dp(8));
        body.addView(hint);
        return hint;
    }

    private TextView text(String value, int size, int color) {
        TextView text = new TextView(this);
        text.setText(value);
        text.setTextSize(size);
        text.setTextColor(getColor(color));
        return text;
    }

    private ColorStateList enabledText(int color) {
        return new ColorStateList(new int[][]{{-android.R.attr.state_enabled}, {}},
                new int[]{getColor(R.color.projector_disabled), getColor(color)});
    }

    private GradientDrawable shape(int fill, int stroke, int radius) {
        GradientDrawable drawable = new GradientDrawable();
        drawable.setColor(getColor(fill));
        drawable.setCornerRadius(dp(radius));
        if (stroke != 0) drawable.setStroke(dp(1), getColor(stroke));
        return drawable;
    }

    private RippleDrawable ripple(int fill, int stroke, int radius, int overlay) {
        return new RippleDrawable(ColorStateList.valueOf(getColor(overlay)), shape(fill, stroke, radius), null);
    }

    private void message(String value) {
        new AlertDialog.Builder(this).setMessage(value).setPositiveButton("确定", null).show();
    }

    private int dp(int size) { return Math.round(getResources().getDisplayMetrics().density * size); }
}
