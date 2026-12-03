package com.rtsbuilding.rtsbuilding.client.rendering.util;

/**
 * Pure zero-Minecraft / zero-LWJGL 3D camera projection and cursor-ray mathematics
 * matching Minecraft 1.7.10 {@code EntityRenderer.setupCameraTransform} and
 * {@code EntityRenderer.orientCamera}.
 *
 * <p>Supports two mathematically identical paths:
 * <ol>
 *   <li>Direct double-precision unprojection of the live captured OpenGL
 *       {@code GL_MODELVIEW_MATRIX} and {@code GL_PROJECTION_MATRIX} (handles all dynamic
 *       FOV modifiers, flight/speed FOV, underwater distortion, zoom, and custom viewports).</li>
 *   <li>Exact analytical MC 1.7.10 camera ray construction accounting for
 *       {@code f1 = entity.yOffset - 1.62F} (camera world eye Y = {@code viewerY + 1.62 - yOffset})
 *       and the first-person eye-space {@code glTranslatef(0, 0, -0.1F)} shift.</li>
 * </ol>
 * </p>
 */
public final class RtsCursorRayMath {
    /** MC 1.7.10 EntityRenderer.orientCamera baseline: {@code f1 = entity.yOffset - 1.62F}. */
    public static final double MC_1710_EYE_BASELINE = 1.62D;
    /** MC 1.7.10 EntityRenderer.orientCamera first-person Z translation: {@code glTranslatef(0, 0, -0.1F)}. */
    public static final double MC_1710_FIRST_PERSON_Z_SHIFT = 0.1D;

    private static final double MATRIX_EPS = 1.0E-12D;

    private RtsCursorRayMath() {
    }

    /** Immutable 3D world-space ray (world origin + unit direction). */
    public static final class Ray {
        public final double ox;
        public final double oy;
        public final double oz;
        public final double dx;
        public final double dy;
        public final double dz;

        public Ray(double ox, double oy, double oz, double dx, double dy, double dz) {
            this.ox = ox;
            this.oy = oy;
            this.oz = oz;
            this.dx = dx;
            this.dy = dy;
            this.dz = dz;
        }
    }

    /**
     * Converts a 0-indexed OpenGL framebuffer pixel coordinate (bottom-left origin) to NDC [-1, 1]
     * using the pixel center {@code pixelCoord + 0.5}.
     */
    public static double pixelCenterToNdc(double pixelCoord, double viewportOrigin, double viewportSize) {
        double safeSize = Math.max(1.0D, viewportSize);
        return ((pixelCoord + 0.5D - viewportOrigin) / safeSize) * 2.0D - 1.0D;
    }

    /**
     * Converts an exact continuous framebuffer coordinate (no +0.5 shift) to NDC [-1, 1].
     */
    public static double continuousPixelToNdc(double pixelCoord, double viewportOrigin, double viewportSize) {
        double safeSize = Math.max(1.0D, viewportSize);
        return ((pixelCoord - viewportOrigin) / safeSize) * 2.0D - 1.0D;
    }

    /** Returns true if {@code p} is a valid finite OpenGL perspective projection matrix (column-major). */
    public static boolean isValidPerspectiveProjection(double[] p) {
        if (p == null || p.length < 16) {
            return false;
        }
        for (int i = 0; i < 16; i++) {
            if (!Double.isFinite(p[i])) {
                return false;
            }
        }
        return Math.abs(p[0]) > 1.0E-5D
                && Math.abs(p[5]) > 1.0E-5D
                && Math.abs(p[11] + 1.0D) < 1.0E-2D
                && Math.abs(p[15]) < 1.0E-2D;
    }

    /**
     * Extracts the effective vertical FOV (in degrees, including zoom / flight / speed / underwater
     * modifiers) directly from a column-major OpenGL perspective projection matrix.
     */
    public static double extractVerticalFovDegrees(double[] projection, double fallbackFovDeg) {
        if (!isValidPerspectiveProjection(projection)) {
            return fallbackFovDeg;
        }
        double fovy = Math.toDegrees(2.0D * Math.atan(1.0D / Math.abs(projection[5])));
        return (Double.isFinite(fovy) && fovy >= 5.0D && fovy <= 175.0D) ? fovy : fallbackFovDeg;
    }

    /**
     * Unprojects an NDC cursor position {@code (ndcX, ndcY)} through the captured OpenGL
     * {@code modelview} and {@code projection} matrices (column-major) into a world-space ray.
     *
     * @return the exact world-space ray, or {@code null} if matrices are singular or invalid.
     */
    public static Ray unprojectNdcRay(double ndcX, double ndcY,
                                      double[] modelview, double[] projection,
                                      double viewerX, double viewerY, double viewerZ) {
        if (modelview == null || modelview.length < 16 || !isValidPerspectiveProjection(projection)) {
            return null;
        }
        if (!Double.isFinite(ndcX) || !Double.isFinite(ndcY)
                || !Double.isFinite(viewerX) || !Double.isFinite(viewerY) || !Double.isFinite(viewerZ)) {
            return null;
        }
        double[] invM = invert4x4(modelview);
        double[] invP = invert4x4(projection);
        if (invM == null || invP == null) {
            return null;
        }

        // Unproject two interior depth slices (works uniformly for standard OpenGL [-1,1],
        // Vulkan [0,1], and reverse-Z [1,0] depth conventions without hitting far-plane singularity).
        double[] eyeA = unprojectClipToEye(invP, ndcX, ndcY, 0.25D);
        double[] eyeB = unprojectClipToEye(invP, ndcX, ndcY, 0.75D);
        if (eyeA == null || eyeB == null) {
            return null;
        }

        double eyeDirX = eyeB[0] - eyeA[0];
        double eyeDirY = eyeB[1] - eyeA[1];
        double eyeDirZ = eyeB[2] - eyeA[2];
        // Right-handed OpenGL camera always looks down -Z in eye space.
        if (eyeDirZ > 0.0D) {
            eyeDirX = -eyeDirX;
            eyeDirY = -eyeDirY;
            eyeDirZ = -eyeDirZ;
        }

        double[] worldDir4 = transformPoint4(invM, eyeDirX, eyeDirY, eyeDirZ, 0.0D);
        double dirLen = Math.sqrt(
                worldDir4[0] * worldDir4[0] + worldDir4[1] * worldDir4[1] + worldDir4[2] * worldDir4[2]);
        if (!Double.isFinite(dirLen) || dirLen < 1.0E-12D) {
            return null;
        }
        double dx = worldDir4[0] / dirLen;
        double dy = worldDir4[1] / dirLen;
        double dz = worldDir4[2] / dirLen;

        // Exact pinhole optical center in viewer-relative world space: invM * (0, 0, 0, 1).
        double[] origRel;
        if (Math.abs(projection[12]) < 1.0E-6D && Math.abs(projection[13]) < 1.0E-6D) {
            origRel = transformPoint4(invM, 0.0D, 0.0D, 0.0D, 1.0D);
        } else {
            origRel = transformPoint4(invM, eyeA[0], eyeA[1], eyeA[2], 1.0D);
        }
        if (!Double.isFinite(origRel[3]) || Math.abs(origRel[3]) < MATRIX_EPS) {
            return null;
        }
        double rx = origRel[0] / origRel[3];
        double ry = origRel[1] / origRel[3];
        double rz = origRel[2] / origRel[3];
        if (!Double.isFinite(rx) || !Double.isFinite(ry) || !Double.isFinite(rz)) {
            return null;
        }
        // Reject wildly displaced non-world matrices (e.g. stray GUI ortho stack state).
        if (rx * rx + ry * ry + rz * rz > 64.0D * 64.0D) {
            return null;
        }

        return new Ray(viewerX + rx, viewerY + ry, viewerZ + rz, dx, dy, dz);
    }

    /**
     * Exact analytical Minecraft 1.7.10 camera ray matching {@code EntityRenderer.orientCamera}
     * and {@code Project.gluPerspective}.
     *
     * <p>In MC 1.7.10, {@code orientCamera} computes {@code f1 = entity.yOffset - 1.62F},
     * translates {@code (0, 0, -0.1F)} in eye space (first-person), rotates pitch &amp; yaw+180,
     * and translates {@code (0, f1, 0)} in viewer-relative world space. For {@code RtsCameraEntity}
     * ({@code yOffset == 0.0F}), the rendered pinhole eye sits at {@code viewerY + 1.62 - 0.1 * fwdY}.</p>
     */
    public static Ray computeMc1710AnalyticalRay(double viewerX, double viewerY, double viewerZ,
                                                 double entityYOffset,
                                                 double yawDeg, double pitchDeg,
                                                 double verticalFovDeg, double aspectRatio,
                                                 double ndcX, double ndcY,
                                                 double firstPersonZShift) {
        double yaw = Math.toRadians(yawDeg);
        double pitch = Math.toRadians(pitchDeg);
        double sinYaw = Math.sin(yaw);
        double cosYaw = Math.cos(yaw);
        double sinPitch = Math.sin(pitch);
        double cosPitch = Math.cos(pitch);

        double fwdX = -sinYaw * cosPitch;
        double fwdY = -sinPitch;
        double fwdZ = cosYaw * cosPitch;

        double rightX = -cosYaw;
        double rightY = 0.0D;
        double rightZ = -sinYaw;

        // screenUp = screenRight x forward
        double upX = -sinYaw * sinPitch;
        double upY = cosPitch;
        double upZ = cosYaw * sinPitch;

        double eyeYShift = MC_1710_EYE_BASELINE - entityYOffset;
        double ox = viewerX - firstPersonZShift * fwdX;
        double oy = viewerY + eyeYShift - firstPersonZShift * fwdY;
        double oz = viewerZ - firstPersonZShift * fwdZ;

        double clampedFov = Math.max(5.0D, Math.min(175.0D, verticalFovDeg));
        double safeAspect = Math.max(1.0E-6D, aspectRatio);
        double tanY = Math.tan(Math.toRadians(clampedFov) * 0.5D);
        double tanX = tanY * safeAspect;

        double dx = fwdX + rightX * (ndcX * tanX) + upX * (ndcY * tanY);
        double dy = fwdY + rightY * (ndcX * tanX) + upY * (ndcY * tanY);
        double dz = fwdZ + rightZ * (ndcX * tanX) + upZ * (ndcY * tanY);
        double len = Math.sqrt(dx * dx + dy * dy + dz * dz);
        if (len < 1.0E-12D) {
            return new Ray(ox, oy, oz, 0.0D, 0.0D, 1.0D);
        }
        return new Ray(ox, oy, oz, dx / len, dy / len, dz / len);
    }

    /**
     * Builds the exact column-major OpenGL {@code GL_MODELVIEW_MATRIX} produced by
     * MC 1.7.10 {@code EntityRenderer.orientCamera} in first-person mode:
     * {@code T(0, 0, -zShift) * Rx(pitchDeg) * Ry(yawDeg + 180) * T(0, yOffset - 1.62, 0)}.
     */
    public static double[] buildMc1710ModelView(double entityYOffset,
                                                double yawDeg, double pitchDeg,
                                                double firstPersonZShift) {
        double f1 = entityYOffset - MC_1710_EYE_BASELINE;
        double[] m = translation(0.0D, 0.0D, -firstPersonZShift);
        m = multiply4x4(m, rotationX(pitchDeg));
        m = multiply4x4(m, rotationY(yawDeg + 180.0D));
        m = multiply4x4(m, translation(0.0D, f1, 0.0D));
        return m;
    }

    /**
     * Builds the exact column-major OpenGL {@code GL_PROJECTION_MATRIX} produced by
     * {@code Project.gluPerspective(fovyDeg, aspect, zNear, zFar)}.
     */
    public static double[] buildPerspective(double fovyDeg, double aspect, double zNear, double zFar) {
        double f = 1.0D / Math.tan(Math.toRadians(fovyDeg) * 0.5D);
        double[] p = new double[16];
        p[0] = f / aspect;
        p[5] = f;
        p[10] = (zFar + zNear) / (zNear - zFar);
        p[11] = -1.0D;
        p[14] = (2.0D * zFar * zNear) / (zNear - zFar);
        return p;
    }

    /**
     * Projects a world-space point {@code (wx, wy, wz)} through column-major {@code modelview}
     * and {@code projection} matrices into NDC {@code [ndcX, ndcY, ndcZ]}.
     * Returns {@code null} if behind or on the camera plane ({@code w <= 0}).
     */
    public static double[] projectWorldToNdc(double wx, double wy, double wz,
                                             double[] modelview, double[] projection,
                                             double viewerX, double viewerY, double viewerZ) {
        double[] eye = transformPoint4(modelview, wx - viewerX, wy - viewerY, wz - viewerZ, 1.0D);
        double[] clip = transformPoint4(projection, eye[0], eye[1], eye[2], eye[3]);
        if (!Double.isFinite(clip[3]) || clip[3] <= 1.0E-9D) {
            return null;
        }
        return new double[]{ clip[0] / clip[3], clip[1] / clip[3], clip[2] / clip[3] };
    }

    /** Column-major 4x4 matrix multiplication {@code C = A * B}. */
    public static double[] multiply4x4(double[] a, double[] b) {
        double[] c = new double[16];
        for (int col = 0; col < 4; col++) {
            for (int row = 0; row < 4; row++) {
                double sum = 0.0D;
                for (int k = 0; k < 4; k++) {
                    sum += a[k * 4 + row] * b[col * 4 + k];
                }
                c[col * 4 + row] = sum;
            }
        }
        return c;
    }

    /** Multiplies a column-major 4x4 matrix by column vector {@code (x, y, z, w)}. */
    public static double[] transformPoint4(double[] m, double x, double y, double z, double w) {
        return new double[]{
                m[0] * x + m[4] * y + m[8] * z + m[12] * w,
                m[1] * x + m[5] * y + m[9] * z + m[13] * w,
                m[2] * x + m[6] * y + m[10] * z + m[14] * w,
                m[3] * x + m[7] * y + m[11] * z + m[15] * w
        };
    }

    /**
     * Inverts a column-major 4x4 matrix in double precision using Gauss-Jordan elimination
     * with partial pivoting. Returns {@code null} if singular or non-finite.
     */
    public static double[] invert4x4(double[] m) {
        if (m == null || m.length < 16) {
            return null;
        }
        double[][] aug = new double[4][8];
        for (int row = 0; row < 4; row++) {
            for (int col = 0; col < 4; col++) {
                double v = m[col * 4 + row];
                if (!Double.isFinite(v)) {
                    return null;
                }
                aug[row][col] = v;
            }
            aug[row][4 + row] = 1.0D;
        }

        for (int col = 0; col < 4; col++) {
            int pivotRow = col;
            double maxAbs = Math.abs(aug[col][col]);
            for (int row = col + 1; row < 4; row++) {
                double abs = Math.abs(aug[row][col]);
                if (abs > maxAbs) {
                    maxAbs = abs;
                    pivotRow = row;
                }
            }
            if (maxAbs < MATRIX_EPS) {
                return null;
            }
            if (pivotRow != col) {
                double[] tmp = aug[col];
                aug[col] = aug[pivotRow];
                aug[pivotRow] = tmp;
            }
            double pivot = aug[col][col];
            for (int j = col; j < 8; j++) {
                aug[col][j] /= pivot;
            }
            for (int row = 0; row < 4; row++) {
                if (row == col) {
                    continue;
                }
                double factor = aug[row][col];
                if (factor == 0.0D) {
                    continue;
                }
                for (int j = col; j < 8; j++) {
                    aug[row][j] -= factor * aug[col][j];
                }
            }
        }

        double[] inv = new double[16];
        for (int row = 0; row < 4; row++) {
            for (int col = 0; col < 4; col++) {
                double v = aug[row][4 + col];
                if (!Double.isFinite(v)) {
                    return null;
                }
                inv[col * 4 + row] = v;
            }
        }
        return inv;
    }

    private static double[] unprojectClipToEye(double[] invP, double ndcX, double ndcY, double ndcZ) {
        double[] v = transformPoint4(invP, ndcX, ndcY, ndcZ, 1.0D);
        if (!Double.isFinite(v[3]) || Math.abs(v[3]) < MATRIX_EPS) {
            return null;
        }
        double x = v[0] / v[3];
        double y = v[1] / v[3];
        double z = v[2] / v[3];
        if (!Double.isFinite(x) || !Double.isFinite(y) || !Double.isFinite(z)) {
            return null;
        }
        return new double[]{ x, y, z };
    }

    private static double[] translation(double tx, double ty, double tz) {
        return new double[]{
                1.0D, 0.0D, 0.0D, 0.0D,
                0.0D, 1.0D, 0.0D, 0.0D,
                0.0D, 0.0D, 1.0D, 0.0D,
                tx,   ty,   tz,   1.0D
        };
    }

    private static double[] rotationX(double deg) {
        double rad = Math.toRadians(deg);
        double c = Math.cos(rad);
        double s = Math.sin(rad);
        return new double[]{
                1.0D, 0.0D, 0.0D, 0.0D,
                0.0D, c,    s,    0.0D,
                0.0D, -s,   c,    0.0D,
                0.0D, 0.0D, 0.0D, 1.0D
        };
    }

    private static double[] rotationY(double deg) {
        double rad = Math.toRadians(deg);
        double c = Math.cos(rad);
        double s = Math.sin(rad);
        return new double[]{
                c,    0.0D, -s,   0.0D,
                0.0D, 1.0D, 0.0D, 0.0D,
                s,    0.0D, c,    0.0D,
                0.0D, 0.0D, 0.0D, 1.0D
        };
    }
}
