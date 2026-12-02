// SPDX-License-Identifier: BSL-1.0
package org.cv10.mirror;

import android.content.Context;
import android.os.Binder;
import android.os.Process;

import java.io.ByteArrayOutputStream;
import java.io.IOException;
import java.io.InputStream;
import java.nio.charset.StandardCharsets;
import java.util.ArrayList;
import java.util.List;
import java.util.Objects;
import java.util.concurrent.TimeUnit;

/** Only the owning APK may use this Shizuku service to change the primary refresh floor. */
public final class MirrorRefreshService extends IMirrorRefresh.Stub {
    private final int owner;

    public MirrorRefreshService(Context context) { owner = context.getApplicationInfo().uid; }

    private void authorize() {
        if (Process.myUid() != Process.SHELL_UID || Binder.getCallingUid() != owner)
            throw new SecurityException("需要此应用的无线调试 Shizuku 授权");
    }

    @Override public synchronized String readRate() {
        authorize();
        return current();
    }

    @Override public synchronized boolean replaceRate(String expected, String replacement) {
        authorize();
        if (!valid(expected) || !valid(replacement) || !Objects.equals(expected, current())) return false;
        settings(replacement == null ? "delete" : "put", replacement);
        return Objects.equals(replacement, current());
    }

    private static boolean valid(String value) {
        return value == null || (value.matches("[0-9]{1,3}(\\.[0-9]{1,8})?") && Double.parseDouble(value) <= 240);
    }

    private static String current() {
        String result = settings("get", null);
        return "null".equals(result) ? null : result;
    }

    private static String settings(String operation, String value) {
        List<String> args = new ArrayList<>(java.util.Arrays.asList("/system/bin/cmd", "settings", "--user", "0",
                operation, "system", "min_refresh_rate"));
        if (value != null) args.add(value);
        try {
            java.lang.Process child = new ProcessBuilder(args).redirectErrorStream(true).start();
            try {
                if (!child.waitFor(2, TimeUnit.SECONDS) || child.exitValue() != 0)
                    throw new IllegalStateException("读取或设置系统刷新率失败");
                return new String(readAll(child.getInputStream()), StandardCharsets.UTF_8).trim();
            } finally {
                child.destroyForcibly();
            }
        } catch (Exception failure) {
            throw new IllegalStateException("系统设置服务不可用", failure);
        }
    }

    /** InputStream#readAllBytes() is Java 9 / Android API 33; keep this compatible with API 30. */
    private static byte[] readAll(InputStream in) throws IOException {
        ByteArrayOutputStream out = new ByteArrayOutputStream();
        byte[] buffer = new byte[4096];
        int count;
        while ((count = in.read(buffer)) != -1) out.write(buffer, 0, count);
        return out.toByteArray();
    }

    @Override public void destroy() {
        if (Process.myUid() == Process.SHELL_UID
                && (Binder.getCallingUid() == owner || Binder.getCallingUid() == Process.SHELL_UID)) System.exit(0);
    }
}
