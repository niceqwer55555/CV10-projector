// SPDX-License-Identifier: GPL-3.0-or-later
package org.cv10.mirror;

record Orientation(double x, double y, double z, double w) {
    static final Orientation IDENTITY = new Orientation(0, 0, 0, 1);

    Orientation normalized() {
        double norm = Math.sqrt(x*x + y*y + z*z + w*w);
        return norm > 0 ? new Orientation(x/norm, y/norm, z/norm, w/norm) : IDENTITY;
    }

    static Orientation fromYawPitch(double yaw, double pitch) {
        double sy = Math.sin(yaw / 2), cy = Math.cos(yaw / 2);
        double sp = Math.sin(pitch / 2), cp = Math.cos(pitch / 2);
        return new Orientation(cy * sp, sy * cp, -sy * sp, cy * cp);
    }

    static Orientation towards(double x, double y) {
        return fromYawPitch(-Math.atan(x), -Math.atan2(y, Math.hypot(1, x)));
    }

    Orientation inverse() { return new Orientation(-x, -y, -z, w); }

    Orientation times(Orientation b) {
        return new Orientation(
                w*b.x + x*b.w + y*b.z - z*b.y,
                w*b.y - x*b.z + y*b.w + z*b.x,
                w*b.z + x*b.y - y*b.x + z*b.w,
                w*b.w - x*b.x - y*b.y - z*b.z);
    }

    double angle() { return 2 * Math.atan2(Math.sqrt(x*x + y*y + z*z), Math.abs(w)); }

    Orientation interpolate(Orientation target, double fraction) {
        double dot = x*target.x + y*target.y + z*target.z + w*target.w;
        double sign = dot < 0 ? -1 : 1;
        double from = 1 - fraction, to = fraction;
        if (Math.abs(dot) < 0.9995) {
            double halfAngle = Math.acos(Math.abs(dot));
            double sine = Math.sin(halfAngle);
            from = Math.sin(from * halfAngle) / sine;
            to = Math.sin(to * halfAngle) / sine;
        }
        to *= sign;
        return new Orientation(from*x + to*target.x, from*y + to*target.y,
                from*z + to*target.z, from*w + to*target.w).normalized();
    }

    /** Column-major rotation of a ray between two orthonormal views. */
    void writeMatrix(float[] matrix) {
        matrix[0] = (float) (1 - 2*(y*y + z*z));
        matrix[1] = (float) (2*(x*y + w*z));
        matrix[2] = (float) (2*(x*z - w*y));
        matrix[3] = (float) (2*(x*y - w*z));
        matrix[4] = (float) (1 - 2*(x*x + z*z));
        matrix[5] = (float) (2*(y*z + w*x));
        matrix[6] = (float) (2*(x*z + w*y));
        matrix[7] = (float) (2*(y*z - w*x));
        matrix[8] = (float) (1 - 2*(x*x + y*y));
    }

    double yaw() { return Math.atan2(2 * (w*y + x*z), 1 - 2 * (x*x + y*y)); }
    double pitch() { return Math.asin(clamp(2 * (w*x - z*y), -1, 1)); }
    double roll() { return Math.atan2(2 * (w*z + x*y), 1 - 2 * (x*x + z*z)); }

    static double clamp(double value, double min, double max) {
        return Math.max(min, Math.min(max, value));
    }
}
