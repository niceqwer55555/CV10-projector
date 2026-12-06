// SPDX-License-Identifier: GPL-3.0-or-later
package org.cv10.mirror;

/** Fits a plane or a horizontal cylinder to the same view bounds. */
record ScreenProjection(float width, float height, float halfAngle, float inverseRadius,
                        float curvedHeight, float edgeX) {
    record Margin(double x, double top, double bottom) {
        static final Margin NONE = new Margin(0, 0, 0);
    }

    record Point(double x, double y) {
        boolean inside() { return inside(Margin.NONE); }
        Point bounded() { return bounded(Margin.NONE); }

        boolean inside(Margin margin) {
            return x >= -margin.x && x <= 1 + margin.x && y >= -margin.top && y <= 1 + margin.bottom;
        }

        Point bounded(Margin margin) {
            return new Point(Orientation.clamp(x, -margin.x, 1 + margin.x),
                    Orientation.clamp(y, -margin.top, 1 + margin.bottom));
        }
    }

    Margin angularMargin(int degrees, float yOffset) {
        double radians = Math.toRadians(degrees);
        // Measure the outward angle on each edge's centerline in the screen's reference pose.
        return new Margin(tangentExtension(edgeX, radians) / width,
                tangentExtension(curvedHeight * 0.5 - yOffset, radians) / curvedHeight,
                tangentExtension(curvedHeight * 0.5 + yOffset, radians) / curvedHeight);
    }

    private static double tangentExtension(double slope, double radians) {
        double rimAngle = Math.atan(slope * Optics.TANGENT_SPAN);
        return Math.tan(rimAngle + radians) / Optics.TANGENT_SPAN - slope;
    }

    // Same y-down tangent space and horizontal cylinder as the two eye shaders.
    Point projectAim(double slopeX, double slopeY, float yOffset) {
        if (halfAngle == 0) return new Point(0.5 + slopeX / width, 0.5 + (slopeY - yOffset) / height);
        double boundedX = Orientation.clamp(slopeX, -edgeX, edgeX);
        double radiusInverse = inverseRadius;
        double x = boundedX * Optics.TANGENT_SPAN;
        double c = radiusInverse * x * x;
        double depthFromApex = -c / (1 + c + Math.sqrt(Math.max(0, 1 + (2 - radiusInverse) * c)));
        double depth = 1 + depthFromApex;
        double angle = Math.atan2(radiusInverse * x * depth, 1 + radiusInverse * depthFromApex);
        double u = 0.5 + angle / (2 * halfAngle);
        // Extend beyond the rim for exit detection without intersecting the back of the cylinder.
        if (Math.abs(slopeX) >= edgeX) u = (slopeX > 0 ? 1 : 0) + (slopeX - boundedX) / width;
        return new Point(u, 0.5 + (slopeY * depth - yOffset) / curvedHeight);
    }

    Orientation aimAt(Point uv, float yOffset) {
        double tangentX = (uv.x() - 0.5) * width * Optics.TANGENT_SPAN;
        double tangentY = ((uv.y() - 0.5) * height + yOffset) * Optics.TANGENT_SPAN;
        if (halfAngle == 0) return Orientation.towards(tangentX, tangentY);
        double angle = (uv.x() - 0.5) * 2 * halfAngle;
        double depth = 1 - (1 - Math.cos(angle)) / inverseRadius;
        return Orientation.towards(Math.sin(angle) / (inverseRadius * depth),
                ((uv.y() - 0.5) * curvedHeight + yOffset) * Optics.TANGENT_SPAN / depth);
    }

    static final int DEFAULT_SURROUND_ANGLE = 28;
    static final int MAX_SURROUND_ANGLE = 90;
    static final int MAX_HEIGHT_OFFSET = 30;

    static int clampAngle(int degrees) {
        return Math.max(0, Math.min(MAX_SURROUND_ANGLE, degrees));
    }

    static float extent(int portraitSize, int landscapeSize, int width, int height) {
        return Optics.screenExtent(width > height ? landscapeSize : portraitSize);
    }

    static int clampHeightOffset(int percent) {
        return Math.max(-MAX_HEIGHT_OFFSET, Math.min(MAX_HEIGHT_OFFSET, percent));
    }

    static float verticalOffset(int portrait, int landscape, int width, int height) {
        // The shader uses y-down tangent coordinates. A positive control value raises the screen.
        return -clampHeightOffset(width > height ? landscape : portrait) / 100f;
    }

    static float inverseDistance(int distanceMeters) {
        return switch (distanceMeters) {
            case 2, 4, 8 -> 1f / distanceMeters;
            default -> 0;
        };
    }

    static ScreenProjection fit(float extent, float aspect, int surroundAngle) {
        float width = extent * Math.min(1, aspect);
        float height = extent * Math.min(1, 1 / aspect);
        double angle = Math.toRadians(clampAngle(surroundAngle)) / 2;
        if (angle == 0) return new ScreenProjection(width, height, 0, 0, height, width / 2);

        double radius = Optics.HALF_FOV * width / angle;
        // Scale the arc length and height together so the closer sides fit the original view bounds.
        double edgeDepth = 1 / (1 + radius * (1 - Math.cos(angle)));
        return new ScreenProjection(width, height, (float) angle, (float) (1 / (radius * edgeDepth)),
                (float) (height * edgeDepth), (float) (width * Math.sin(angle) / (2 * angle)));
    }
}
