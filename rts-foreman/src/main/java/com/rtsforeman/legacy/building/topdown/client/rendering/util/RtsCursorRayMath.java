package com.rtsforeman.legacy.building.topdown.client.rendering.util;

/**
 * 零 Minecraft / 零 LWJGL 依赖的纯 3D 镜头投影与光标射线数学工具，
 * 与 Minecraft 1.7.10 的 {@code EntityRenderer.setupCameraTransform} 及
 * {@code EntityRenderer.orientCamera} 严格一致。
 *
 * <p>支持两条在数学上完全等价的计算路径：
 * <ol>
 *   <li>对实时捕获的 OpenGL {@code GL_MODELVIEW_MATRIX} 与 {@code GL_PROJECTION_MATRIX}
 *       执行直接双精度反投影（自动兼容所有动态 FOV 修正、飞行/速度 FOV、水下畸变、缩放及自定义视口）。</li>
 *   <li>精确解析构造 MC 1.7.10 镜头射线，完整计入 {@code f1 = entity.yOffset - 1.62F}
 *       （镜头世界空间眼部 Y = {@code viewerY + 1.62 - yOffset}）以及第一人称眼空间
 *       {@code glTranslatef(0, 0, -0.1F)} 平移。</li>
 * </ol>
 * </p>
 */
public final class RtsCursorRayMath {
    /** MC 1.7.10 EntityRenderer.orientCamera 基准高度偏移：{@code f1 = entity.yOffset - 1.62F}。 */
    public static final double MC_1710_EYE_BASELINE = 1.62D;
    /** MC 1.7.10 EntityRenderer.orientCamera 第一人称 Z 轴平移：{@code glTranslatef(0, 0, -0.1F)}。 */
    public static final double MC_1710_FIRST_PERSON_Z_SHIFT = 0.1D;

    private static final double MATRIX_EPS = 1.0E-12D;

    private RtsCursorRayMath() {
    }

    /** 不可变的 3D 世界空间射线（世界空间起点 + 单位方向向量）。 */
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
     * 使用像素中心 {@code pixelCoord + 0.5}，将以左下角为原点的 0 基 OpenGL 帧缓冲像素坐标
     * 转换为 NDC [-1, 1] 归一化设备坐标。
     */
    public static double pixelCenterToNdc(double pixelCoord, double viewportOrigin, double viewportSize) {
        double safeSize = Math.max(1.0D, viewportSize);
        return ((pixelCoord + 0.5D - viewportOrigin) / safeSize) * 2.0D - 1.0D;
    }

    /**
     * 将精确的连续帧缓冲坐标（不加 +0.5 像素中心偏移）转换为 NDC [-1, 1] 归一化设备坐标。
     */
    public static double continuousPixelToNdc(double pixelCoord, double viewportOrigin, double viewportSize) {
        double safeSize = Math.max(1.0D, viewportSize);
        return ((pixelCoord - viewportOrigin) / safeSize) * 2.0D - 1.0D;
    }

    /** 若 {@code p} 是合法且数值有限的列主序 OpenGL 透视投影矩阵，则返回 true。 */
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
     * 直接从列主序 OpenGL 透视投影矩阵中提取等效垂直视场角 FOV（单位：度，包含缩放 / 飞行 / 速度 / 水下等修正）。
     */
    public static double extractVerticalFovDegrees(double[] projection, double fallbackFovDeg) {
        if (!isValidPerspectiveProjection(projection)) {
            return fallbackFovDeg;
        }
        double fovy = Math.toDegrees(2.0D * Math.atan(1.0D / Math.abs(projection[5])));
        return (Double.isFinite(fovy) && fovy >= 5.0D && fovy <= 175.0D) ? fovy : fallbackFovDeg;
    }

    /**
     * 通过捕获的列主序 OpenGL {@code modelview} 与 {@code projection} 矩阵，
     * 将 NDC 光标坐标 {@code (ndcX, ndcY)} 反投影为世界空间射线。
     *
     * @return 精确的世界空间射线；若矩阵奇异或无效则返回 {@code null}。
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

        // 对两个内部深度切片执行反投影（统一兼容标准 OpenGL [-1,1]、
        // Vulkan [0,1] 以及反向 Z [1,0] 深度约定，且不会触碰远裁剪面奇异点）。
        double[] eyeA = unprojectClipToEye(invP, ndcX, ndcY, 0.25D);
        double[] eyeB = unprojectClipToEye(invP, ndcX, ndcY, 0.75D);
        if (eyeA == null || eyeB == null) {
            return null;
        }

        double eyeDirX = eyeB[0] - eyeA[0];
        double eyeDirY = eyeB[1] - eyeA[1];
        double eyeDirZ = eyeB[2] - eyeA[2];
        // 右手系 OpenGL 镜头在眼空间中始终朝向 -Z 轴。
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

        // 观察者相对世界空间中的精确针孔光学中心：invM * (0, 0, 0, 1)。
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
        // 拒绝偏移异常的非世界空间矩阵（例如残留的 GUI 正交矩阵栈状态）。
        if (rx * rx + ry * ry + rz * rz > 64.0D * 64.0D) {
            return null;
        }

        return new Ray(viewerX + rx, viewerY + ry, viewerZ + rz, dx, dy, dz);
    }

    /**
     * 与 {@code EntityRenderer.orientCamera} 及 {@code Project.gluPerspective} 完全一致的
     * Minecraft 1.7.10 精确解析镜头射线。
     *
     * <p>在 MC 1.7.10 中，{@code orientCamera} 计算 {@code f1 = entity.yOffset - 1.62F}，
     * 在第一人称眼空间平移 {@code (0, 0, -0.1F)}，旋转俯仰角 pitch 与偏航角 yaw+180，
     * 再在观察者相对世界空间平移 {@code (0, f1, 0)}。对于 {@code RtsCameraEntity}
     * （{@code yOffset == 0.0F}），实际渲染针孔眼位处于 {@code viewerY + 1.62 - 0.1 * fwdY}。</p>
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

        // screenUp = screenRight × forward（叉积计算屏幕上方向）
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
     * 构造与 MC 1.7.10 第一人称模式下 {@code EntityRenderer.orientCamera} 完全一致的
     * 列主序 OpenGL {@code GL_MODELVIEW_MATRIX}：
     * {@code T(0, 0, -zShift) * Rx(pitchDeg) * Ry(yawDeg + 180) * T(0, yOffset - 1.62, 0)}。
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
     * 构造与 {@code Project.gluPerspective(fovyDeg, aspect, zNear, zFar)} 完全一致的
     * 列主序 OpenGL {@code GL_PROJECTION_MATRIX}。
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
     * 通过列主序 {@code modelview} 与 {@code projection} 矩阵，将世界空间点 {@code (wx, wy, wz)}
     * 投影为 NDC 坐标 {@code [ndcX, ndcY, ndcZ]}。
     * 若点位于镜头平面后方或平面上（{@code w <= 0}），则返回 {@code null}。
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

    /** 列主序 4x4 矩阵乘法 {@code C = A * B}。 */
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

    /** 将列主序 4x4 矩阵乘以列向量 {@code (x, y, z, w)}。 */
    public static double[] transformPoint4(double[] m, double x, double y, double z, double w) {
        return new double[]{
                m[0] * x + m[4] * y + m[8] * z + m[12] * w,
                m[1] * x + m[5] * y + m[9] * z + m[13] * w,
                m[2] * x + m[6] * y + m[10] * z + m[14] * w,
                m[3] * x + m[7] * y + m[11] * z + m[15] * w
        };
    }

    /**
     * 使用带列主元消去法的 Gauss-Jordan 消元法，以双精度求逆列主序 4x4 矩阵。
     * 若矩阵奇异或包含非有限值，则返回 {@code null}。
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
