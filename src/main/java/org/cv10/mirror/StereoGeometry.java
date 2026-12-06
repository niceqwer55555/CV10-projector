// SPDX-License-Identifier: GPL-3.0-or-later
package org.cv10.mirror;

/** The base screen has unit apex depth. Inverse metres scale the physical eye position into that space. */
record StereoGeometry(ScreenProjection screen, int meters, int ipdMm, int popout, float yOffset) {
    static final int DEFAULT_IPD = 64, MIN_IPD = 50, MAX_IPD = 80;
    static final float MAX_RELIEF = .5f; // maximum reciprocal-distance change in m^-1

    float inverseDistance() { return ScreenProjection.inverseDistance(meters); }
    float halfIpd() { return ipdMm * .0005f; }
    float pivot() { return (100-popout) / 100f; }
    float reliefSpan(float strength) {
        float inverse = inverseDistance();
        // Original has zero added screen convergence. A four-metre scale supplies its foreground range.
        return 2 * (inverse == 0 ? .25f : inverse) * strength;
    }
    float arcWidth() {
        return screen.halfAngle() == 0 ? screen.width() * (float)Optics.TANGENT_SPAN
                : 2 * screen.halfAngle() / screen.inverseRadius();
    }

    // Intersect the same eye ray with the homothetic surface of the source pixel.
    // normal = (sin(theta), cos(theta)) at the original cylinder hit. eye is in metres,
    // with x and y divided by the lens tangent span, like the panel's base-screen projection.
    static final String REPROJECT = """
        vec2 reliefUv(vec2 uv, vec2 slope, vec2 normal, vec3 eye, float inverseChange,
                      vec2 planeSize, vec3 arc, float tangentSpan) {
            if (abs(inverseChange) < .000001) return uv;
            vec2 intercept = (eye.xy - slope*eye.z)*inverseChange;
            if (arc.x == 0.) return uv + intercept/planeSize;
            float dx = slope.x*tangentSpan;
            float h = intercept.x * tangentSpan * arc.y;
            float a = normal.y + dx*normal.x;
            float j = normal.x - dx*normal.y;
            // The half-angle root avoids subtracting two nearly equal angles at small curvature.
            float discriminant = a*a - h*(2.*j+h);
            float t = h / max(.00001, a + sqrt(max(0., discriminant)));
            float dz = -2.*t*(normal.x+normal.y*t) / ((1.+t*t)*arc.y);
            return uv + vec2(atan(t)/arc.x, (intercept.y+slope.y*dz)/arc.z);
        }
        """;
}
