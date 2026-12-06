// SPDX-License-Identifier: BSL-1.0
package org.cv10.mirror;

import android.Manifest;
import android.content.ComponentName;
import android.content.Context;
import android.os.Binder;
import android.os.Process;

import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.TimeUnit;

/** Shell access for the owning APK's settings and permissions. */
public final class MirrorRefreshService extends IMirrorRefresh.Stub {
    private final int owner;
    private final String packageName;

    public MirrorRefreshService(Context context) {
        owner = context.getApplicationInfo().uid;
        packageName = context.getPackageName();
    }

    private void authorize() {
        if (Process.myUid() != Process.SHELL_UID || Binder.getCallingUid() != owner)
            throw new SecurityException("需要此应用的无线调试 Shizuku 授权");
    }

    @Override public synchronized String readRate() {
        authorize();
        return current("0", "min_refresh_rate");
    }

    @Override public synchronized boolean replaceRate(String expected, String replacement) {
        authorize();
        return validRate(expected) && validRate(replacement) && replace("0", "min_refresh_rate", expected, replacement);
    }

    @Override public synchronized String readTouches() {
        authorize();
        return current("current", "show_touches");
    }

    @Override public synchronized boolean replaceTouches(String expected, String replacement) {
        authorize();
        return validTouches(expected) && validTouches(replacement) && replace("current", "show_touches", expected, replacement);
    }

    @Override public synchronized String grantPermissions() {
        authorize();
        // Android's UserHandle reserves 100,000 UID values for each Android user.
        String user = Integer.toString(owner / 100_000);
        List<String> failed = new ArrayList<>();
        for (String permission : java.util.Arrays.asList(Manifest.permission.BLUETOOTH_CONNECT, Manifest.permission.BLUETOOTH_SCAN)) {
            grant(failed, "附近设备", () -> command(java.util.Arrays.asList("/system/bin/cmd", "package", "grant",
                    "--user", user, packageName, permission)));
        }
        grant(failed, "通知", () -> command(java.util.Arrays.asList("/system/bin/cmd", "package", "grant",
                "--user", user, packageName, Manifest.permission.POST_NOTIFICATIONS)));
        grant(failed, "修改系统设置", () -> allowOp(user, "WRITE_SETTINGS"));
        grant(failed, "悬浮窗", () -> allowOp(user, "SYSTEM_ALERT_WINDOW"));
        grant(failed, "CV10 空鼠无障碍", () -> enableAccessibility(user));
        return String.join("、", failed);
    }

    private static void grant(List<String> failed, String label, Runnable operation) {
        try {
            operation.run();
        } catch (IllegalStateException failure) {
            if (!failed.contains(label)) failed.add(label);
        }
    }

    private void allowOp(String user, String op) {
        command(java.util.Arrays.asList("/system/bin/cmd", "appops", "set", "--user", user, packageName, op, "allow"));
    }

    private void enableAccessibility(String user) {
        ComponentName ownService = new ComponentName(packageName, MouseAccessibility.class.getName());
        String key = "enabled_accessibility_services";
        String active = settings(user, "get", "secure", key, null);
        if (!hasService(active, ownService)) {
            String updated = "null".equals(active) || active.isEmpty()
                    ? ownService.flattenToString() : active + ":" + ownService.flattenToString();
            settings(user, "put", "secure", key, updated);
        }
        if (!"1".equals(settings(user, "get", "secure", "accessibility_enabled", null))) {
            settings(user, "put", "secure", "accessibility_enabled", "1");
        }
        if (!hasService(settings(user, "get", "secure", key, null), ownService)
                || !"1".equals(settings(user, "get", "secure", "accessibility_enabled", null))) {
            throw new IllegalStateException("系统未启用 CV10 空鼠");
        }
    }

    private static boolean hasService(String services, ComponentName service) {
        for (String entry : services.split(":")) {
            if (service.equals(ComponentName.unflattenFromString(entry))) return true;
        }
        return false;
    }

    private static boolean replace(String user, String key, String expected, String replacement) {
        if (!Objects.equals(expected, current(user, key))) return false;
        settings(user, replacement == null ? "delete" : "put", "system", key, replacement);
        return Objects.equals(replacement, current(user, key));
    }

    private static boolean validTouches(String value) {
        return value == null || "0".equals(value) || "1".equals(value);
    }

    private static boolean validRate(String value) {
        return value == null || (value.matches("[0-9]{1,3}(\\.[0-9]{1,8})?") && Double.parseDouble(value) <= 240);
    }

    private static String current(String user, String key) {
        String result = settings(user, "get", "system", key, null);
        return "null".equals(result) ? null : result;
    }

    private static String settings(String user, String operation, String namespace, String key, String value) {
        List<String> args = new ArrayList<>(java.util.Arrays.asList("/system/bin/cmd", "settings", "--user", user,
                operation, namespace, key));
        if (value != null) args.add(value);
        return command(args);
    }

    private static String command(List<String> args) {
        try {
            java.lang.Process child = new ProcessBuilder(args).redirectErrorStream(true).start();
            try {
                if (!child.waitFor(2, TimeUnit.SECONDS) || child.exitValue() != 0)
                    throw new IllegalStateException("Android 拒绝系统操作");
                return new String(readAll(child.getInputStream()), StandardCharsets.UTF_8).trim();
            } finally {
                child.destroyForcibly();
            }
        } catch (Exception failure) {
            throw new IllegalStateException("系统设置服务不可用", failure);
        }
    }

    /** InputStream#readAllBytes() is Java 9 / Android API 33; keep this compatible with API 29. */
    private static byte[] readAll(java.io.InputStream in) throws java.io.IOException {
        java.io.ByteArrayOutputStream out = new java.io.ByteArrayOutputStream();
        byte[] buffer = new byte[4096];
        int read;
        while ((read = in.read(buffer)) != -1) out.write(buffer, 0, read);
        return out.toByteArray();
    }

    @Override public void destroy() {
        if (Process.myUid() == Process.SHELL_UID
                && (Binder.getCallingUid() == owner || Binder.getCallingUid() == Process.SHELL_UID)) System.exit(0);
    }
}
