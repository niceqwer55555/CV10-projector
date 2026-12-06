// SPDX-License-Identifier: GPL-3.0-or-later
package org.cv10.mirror;

import android.content.SharedPreferences;

record StereoOptions(int mode, Model model, int strength, int ipdMm, int popout) {
    static final String MODE = "stereoMode", VIDEO_MODEL = "stereoVideoModel", GAME_MODEL = "stereoGameModel",
            VIDEO_STRENGTH = "stereoVideoStrength", GAME_STRENGTH = "stereoGameStrength",
            IPD_MM = "stereoProjectionIpdMm", VIDEO_POPOUT = "stereoVideoPopout", GAME_POPOUT = "stereoGamePopout";
    enum Model {
        ZIP("ZipDepth", "zipdepth_512x288_fp16.tflite", 512, 288),
        MIDAS("MiDaS", "midas.tflite", 256, 256);
        final String title, asset;
        final int width, height;
        Model(String title, String asset, int width, int height) {
            this.title = title; this.asset = asset; this.width = width; this.height = height;
        }
    }
    static StereoOptions read(SharedPreferences prefs) {
        int mode = prefs.getInt(MODE, 0);
        return profile(prefs, mode >= 0 && mode <= 2 ? mode : 0);
    }
    static StereoOptions profile(SharedPreferences prefs, int mode) {
        boolean game = mode == 2;
        int selected = prefs.getInt(game ? GAME_MODEL : VIDEO_MODEL, game ? 1 : 0);
        int strength = prefs.getInt(game ? GAME_STRENGTH : VIDEO_STRENGTH, game ? 30 : 55);
        int ipd = prefs.getInt(IPD_MM, StereoGeometry.DEFAULT_IPD);
        int popout = prefs.getInt(game ? GAME_POPOUT : VIDEO_POPOUT, 50);
        return new StereoOptions(mode, selected == 1 ? Model.MIDAS : Model.ZIP, Math.max(0, Math.min(100, strength)),
                Math.max(StereoGeometry.MIN_IPD, Math.min(StereoGeometry.MAX_IPD, ipd)), Math.max(0, Math.min(100,popout)));
    }
    boolean active() { return mode != 0 && strength > 0; }
    int targetRate() { return mode == 2 ? 30 : 24; }
    float amount() { return strength / 100f; }
}
