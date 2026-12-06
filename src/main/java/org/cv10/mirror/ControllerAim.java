// SPDX-License-Identifier: GPL-3.0-or-later
package org.cv10.mirror;

final class ControllerAim {
    record Frame(ScreenProjection screen, float yOffset, Orientation head, Orientation eyeToScreen,
                 ScreenProjection.Margin margin) {}
    private static final ScreenProjection.Point CENTER = new ScreenProjection.Point(0.5, 0.5);

    private Orientation worldFromController;
    private boolean pastEdge, pastAimBoundary;
    private Orientation lastHead;
    private ScreenProjection lastScreen;
    private float lastYOffset;
    private ScreenProjection.Margin margin = ScreenProjection.Margin.NONE;
    private ScreenProjection.Point cursor = CENTER;
    private ScreenProjection.Point previousRay;

    boolean pastEdge() { return pastEdge; }
    boolean hasExtension() { return margin.x() > 0; }

    void reset() {
        worldFromController = lastHead = null;
        lastScreen = null;
        previousRay = null;
        pastEdge = pastAimBoundary = false;
        margin = ScreenProjection.Margin.NONE;
        cursor = CENTER;
    }

    ScreenProjection.Point update(Frame frame, Orientation controller) {
        if (frame.head() != null) {
            if (lastHead == null && worldFromController != null) {
                // Promote the original head-relative reference when IMU tracking first becomes available.
                worldFromController = frame.head().times(worldFromController).normalized();
            }
            lastHead = frame.head();
        }
        Orientation head = lastHead == null ? Orientation.IDENTITY : lastHead;
        if (worldFromController == null) {
            worldFromController = head.times(frame.eyeToScreen().inverse())
                    .times(frame.screen().aimAt(CENTER, frame.yOffset())).times(controller.inverse()).normalized();
        }
        if (!frame.screen().equals(lastScreen) || frame.yOffset() != lastYOffset || !frame.margin().equals(margin)) {
            // A new layout changes the boundary, so recalculate any locked exit using the same ray.
            lastScreen = frame.screen();
            lastYOffset = frame.yOffset();
            margin = frame.margin();
            pastAimBoundary = false;
        }
        Orientation ray = frame.eyeToScreen().times(head.inverse())
                .times(worldFromController).times(controller);
        double x = -2 * (ray.x() * ray.z() + ray.w() * ray.y());
        double y = 2 * (ray.y() * ray.z() - ray.w() * ray.x());
        double depth = 1 - 2 * (ray.x() * ray.x() + ray.y() * ray.y());
        if (depth <= 0 && Math.hypot(x, y) < 1e-6) {
            if (!pastAimBoundary && previousRay != null) {
                ScreenProjection.Point previous = project(frame, previousRay);
                cursor = previous.inside(margin) ? previous : edge(frame, previousRay);
            }
            pastEdge = pastAimBoundary = true;
            return cursor;
        }
        double scale = Math.max(1e-5, depth) * Optics.TANGENT_SPAN;
        ScreenProjection.Point slope = new ScreenProjection.Point(x / scale, y / scale);
        ScreenProjection.Point projected = project(frame, slope);
        if (depth > 0 && projected.inside(margin)) {
            cursor = projected;
            previousRay = slope;
            pastEdge = !projected.inside();
            pastAimBoundary = false;
        } else if (!pastAimBoundary) {
            cursor = edge(frame, slope);
            pastEdge = pastAimBoundary = true;
        }
        return cursor;
    }

    private ScreenProjection.Point edge(Frame frame, ScreenProjection.Point outside) {
        ScreenProjection.Point start = previousRay != null && project(frame, previousRay).inside(margin)
                ? previousRay : new ScreenProjection.Point(0, frame.yOffset());
        // The fitted rectangle has curved top and bottom edges in tangent space.
        double inside = 0, end = 1;
        for (int step = 0; step < 24; step++) {
            double t = (inside + end) * 0.5;
            if (project(frame, pointAlong(start, outside, t)).inside(margin)) inside = t;
            else end = t;
        }
        return project(frame, pointAlong(start, outside, (inside + end) * 0.5)).bounded(margin);
    }

    private static ScreenProjection.Point project(Frame frame, ScreenProjection.Point slope) {
        return frame.screen().projectAim(slope.x(), slope.y(), frame.yOffset());
    }

    private static ScreenProjection.Point pointAlong(ScreenProjection.Point from, ScreenProjection.Point to, double t) {
        return new ScreenProjection.Point(from.x() + (to.x() - from.x()) * t,
                from.y() + (to.y() - from.y()) * t);
    }
}
