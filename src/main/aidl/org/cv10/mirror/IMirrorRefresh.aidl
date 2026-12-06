// SPDX-License-Identifier: BSL-1.0
package org.cv10.mirror;

interface IMirrorRefresh {
    String readRate() = 1;
    boolean replaceRate(String expected, String replacement) = 2;
    String readTouches() = 3;
    boolean replaceTouches(String expected, String replacement) = 4;
    String grantPermissions() = 5;
    void destroy() = 16777114;
}
