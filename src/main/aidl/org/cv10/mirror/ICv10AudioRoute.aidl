// SPDX-License-Identifier: BSL-1.0
package org.cv10.mirror;

interface ICv10AudioRoute {
    String plan(int headsetDeviceId, boolean headset) = 1;
    boolean apply(String plan) = 2;
    boolean restore(String plan) = 3;
    String planPhoneSpeaker() = 4;
    void destroy() = 16777114;
}
