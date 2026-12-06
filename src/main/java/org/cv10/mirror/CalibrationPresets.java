// SPDX-License-Identifier: GPL-3.0-or-later
package org.cv10.mirror;

import android.content.SharedPreferences;

import java.util.ArrayList;
import java.util.HashSet;
import java.util.List;
import java.util.Set;

final class CalibrationPresets {
    static final String FACTORY = "华为预设";
    static final String ACTIVE = "activeEyePreset";
    static final String NAMES = "eyePresetNames";
    static final String PROFILE_PREFIX = "eyePreset:";
    static final int NAME_LIMIT = 32;

    private CalibrationPresets() {}

    static List<String> names(SharedPreferences options) {
        List<String> names = new ArrayList<>(options.getStringSet(NAMES, java.util.Collections.emptySet()));
        names.sort(String.CASE_INSENSITIVE_ORDER);
        return names;
    }

    static String selected(SharedPreferences options) {
        String name = options.getString(ACTIVE, FACTORY);
        return options.contains(PROFILE_PREFIX + name) ? name : FACTORY;
    }

    static ControlPointCalibration active(SharedPreferences options) {
        String data = options.getString(PROFILE_PREFIX + selected(options), null);
        if (data != null) {
            try {
                return ControlPointCalibration.decode(data);
            } catch (IllegalArgumentException invalid) {
                // A malformed stored profile falls back to the optical factory correction.
            }
        }
        return ControlPointCalibration.FACTORY;
    }

    static void select(SharedPreferences options, String name) {
        if (FACTORY.equals(name) || options.contains(PROFILE_PREFIX + name)) {
            options.edit().putString(ACTIVE, name).apply();
        }
    }

    static String nextName(SharedPreferences options) {
        Set<String> names = options.getStringSet(NAMES, java.util.Collections.emptySet());
        int number = 1;
        while (names.contains("校准 " + number)) number++;
        return "校准 " + number;
    }

    static boolean nameAvailable(SharedPreferences options, String name, String replacing) {
        if (name.isBlank() || name.length() > NAME_LIMIT || FACTORY.equals(name)) return false;
        if (name.codePoints().anyMatch(Character::isISOControl)) return false;
        return name.equals(replacing) || !options.contains(PROFILE_PREFIX + name);
    }

    static void save(SharedPreferences options, String name, ControlPointCalibration field) {
        Set<String> names = new HashSet<>(options.getStringSet(NAMES, java.util.Collections.emptySet()));
        names.add(name);
        options.edit().putStringSet(NAMES, names).putString(PROFILE_PREFIX + name, field.encode())
                .putString(ACTIVE, name).apply();
    }

    static void rename(SharedPreferences options, String oldName, String newName) {
        if (oldName.equals(newName)) return;
        String data = options.getString(PROFILE_PREFIX + oldName, null);
        if (data == null) return;
        Set<String> names = new HashSet<>(options.getStringSet(NAMES, java.util.Collections.emptySet()));
        names.remove(oldName);
        names.add(newName);
        var edit = options.edit().putStringSet(NAMES, names)
                .remove(PROFILE_PREFIX + oldName).putString(PROFILE_PREFIX + newName, data);
        if (oldName.equals(selected(options))) edit.putString(ACTIVE, newName);
        edit.apply();
    }

    static void migrate(SharedPreferences options, ControlPointCalibration legacy, boolean useLegacy) {
        var edit = options.edit();
        if (legacy == null) {
            edit.putStringSet(NAMES, java.util.Collections.emptySet());
        } else {
            String name = "已保存配置";
            edit.putStringSet(NAMES, java.util.Collections.singleton(name)).putString(PROFILE_PREFIX + name, legacy.encode());
            if (useLegacy) edit.putString(ACTIVE, name);
        }
        edit.apply();
    }
}
