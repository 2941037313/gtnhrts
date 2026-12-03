window.GTNH_UI = window.GTNH_UI || {};

/**
 * Verbatim Dual-Engine WebGL2 Liquid Glass Compositor
 * Strictly mirrors ONLY the two requested Minecraft mods — ZERO unrelated code:
 *
 *   1. 2941037313/MuoniumPlayer-multiversion
 *      - GlassLiquidSurface.java : OverShifted curve (0.7, 2.3, 5.2, 6.9), directional angle gain, 0.006 film grain, squircle lens option
 *      - GlassBackdrop.java      : separable Gaussian blur(sigma) + BLOOM_SKSL bright-pass (0.55/0.45 squared) & Gaussian spread (PLUS)
 *      - GlassRefraction.java    : Snell asin(xR^2) -> -tan(thetaT-thetaI)*thickness + RGB dispersion 0.055 + breathing Fresnel 0.34
 *      - GlassEdgeBatch.java     : MAX_EDGES=24 kSoftMin mercury-drop smooth-union fusion field + fieldNormal gradient
 *      - GlassLook.java          : rootFactor(tint) = 0.035 + 0.965*tint^2 & interiorFactor(tint) = root*tint^2
 *      - SkijaEffects.java       : dimmedLiquidBackdrop SHEET_VEIL = 0.46 for popovers/sheets
 *      - ThemeTransitionRenderer : 1180ms easeOutQuint 3-ring liquid wave ripple from theme button
 *      - PlayerIslandMotion.java : 6-channel finite-duration critically damped spring morph + quintic Hermite tail
 *      - BounceIslandMath.java   : Bounce Dynamic Island spring (stiffness=170, damping=20) & SmoothDamp progress
 *
 *   2. wasd28696-pixel/iosmusic
 *      - GlassSnapshot.java      : linear downsample Sampler0 (factor = round(1 + blur*0.45), 1..5) + full-res sharp Sampler1
 *      - glass.fsh               : unrolled 25-tap 5x5 Gaussian kernel (/ 256.0) + outer 14px 90% sharp RGB 1.32/1.0/0.68 refracting rim
 *                                  + 1.15 saturation lift + exact rgb(9,11,17) tint + 6% innerShade (smoothstep(-10,0,d))
 *      - Glass.java              : 6-layer floating ambient drop shadow (grow = i*2.5, y+8, alpha = 19*(1-i/8))
 *                                  + crisp 1px rgba(255,255,255, 72/255) outline (55/255 on HudLayer island)
 */
window.GTNH_UI.GlassEngine = (function () {
  const clamp = (v, lo, hi) => Math.max(lo, Math.min(hi, v));

  // ===========================================================================
  // Verbatim GlassLook.java Two-Tier Tint Curves (lines 447-461)
  // ===========================================================================
  function mpRootFactor(tint) {
    const t = clamp(tint, 0, 1);
    return 0.035 + 0.965 * t * t;
  }

  function mpInteriorFactor(tint) {
    const t = clamp(tint, 0, 1);
    return mpRootFactor(t) * t * t;
  }

  // ===========================================================================
  // Verbatim BounceIslandMath.java Spring (lines 39-43, 174-206)
  // ===========================================================================
  class BounceSpring {
    constructor(initial = 0) {
      this.value = initial;
      this.velocity = 0;
    }
    snapTo(target) {
      this.value = target;
      this.velocity = 0;
    }
    stepTo(target, dt) {
      const safeDt = clamp(dt, 1 / 240, 1 / 20);
      const damping = Math.exp(-20.0 * safeDt);
      this.velocity = this.velocity * damping + (target - this.value) * 170.0 * safeDt;
      this.value += this.velocity * safeDt;
      if (Math.abs(this.value - target) < 0.02 && Math.abs(this.velocity) < 0.1) {
        this.value = target;
        this.velocity = 0;
      }
      return this.value;
    }
  }

  // ===========================================================================
  // Verbatim PlayerIslandMotion.java Channel (lines 293-370)
  // ===========================================================================
  class MorphChannel {
    constructor(initial = 0) {
      this.snap(initial);
    }
    snap(value) {
      this.position = this.start = this.target = value;
      this.velocity = this.startVelocity = 0;
      this.seconds = 0.001;
      this.omega = this.residue = this.endVelocity = this.endAcceleration = 0;
      this.softStart = false;
    }
    retarget(value, millis, damping, softenOnset) {
      this.softStart = !!softenOnset;
      this.start = this.position;
      this.startVelocity = this.velocity;
      this.target = value;
      this.seconds = Math.max(0.001, millis / 1000.0);
      this.omega = damping / this.seconds;
      const a = this.start - this.target;
      const b = this.startVelocity + this.omega * a;
      const decay = Math.exp(-this.omega * this.seconds);
      this.residue = (a + b * this.seconds) * decay;
      this.endVelocity = (this.startVelocity - this.omega * b * this.seconds) * decay;
      this.endAcceleration = (-this.omega * b - this.omega * this.startVelocity + this.omega * this.omega * b * this.seconds) * decay;
    }
    advance(millis) {
      let time = millis / 1000.0;
      if (time <= 0) {
        this.position = this.start;
        this.velocity = this.startVelocity;
        return;
      }
      if (time >= this.seconds) {
        this.position = this.target;
        this.velocity = 0;
        return;
      }
      let rate = 1.0;
      if (this.softStart) {
        const phase = time / this.seconds;
        const rest = 1.0 - phase;
        time = this.seconds * (phase - 0.75 * phase * rest * rest * rest);
        rate = 1.0 - 0.75 * rest * rest * (1.0 - 4.0 * phase);
      }
      const a = this.start - this.target;
      const b = this.startVelocity + this.omega * a;
      const decay = Math.exp(-this.omega * time);
      let pos = this.target + (a + b * time) * decay;
      let vel = (this.startVelocity - this.omega * b * time) * decay;
      const tail = this.seconds * 0.35;
      const u = (time - this.seconds * 0.65) / tail;
      if (u > 0) {
        const u2 = u * u, u3 = u2 * u, u4 = u3 * u, u5 = u4 * u;
        const p = 10 * u3 - 15 * u4 + 6 * u5;
        const v = -4 * u3 + 7 * u4 - 3 * u5;
        const aBasis = 0.5 * u3 - u4 + 0.5 * u5;
        const dp = 30 * u2 - 60 * u3 + 30 * u4;
        const dv = -12 * u2 + 28 * u3 - 15 * u4;
        const da = 1.5 * u2 - 4 * u3 + 2.5 * u4;
        pos -= this.residue * p + tail * this.endVelocity * v + tail * tail * this.endAcceleration * aBasis;
        vel -= this.residue * dp / tail + this.endVelocity * dv + tail * this.endAcceleration * da;
      }
      this.position = pos;
      this.velocity = vel * rate;
    }
  }

  // ===========================================================================
  // Verbatim ThemeTransitionRenderer.java State (lines 17-69: 1180ms 3-ring wave)
  // ===========================================================================
  const themeWave = {
    active: false,
    startedAt: 0,
    originCssX: 640,
    originCssY: 60,
    accentRgb: [0.39, 0.66, 1.0],
    durationMs: 1180
  };

  function triggerThemeWave(originCssX, originCssY, hexColor) {
    const c = (hexColor || "#64A8FF").replace("#", "");
    themeWave.originCssX = Number.isFinite(originCssX) ? originCssX : window.innerWidth * 0.72;
    themeWave.originCssY = Number.isFinite(originCssY) ? originCssY : 48;
    themeWave.accentRgb = [
      (parseInt(c.slice(0, 2), 16) || 100) / 255,
      (parseInt(c.slice(2, 4), 16) || 168) / 255,
      (parseInt(c.slice(4, 6), 16) || 255) / 255
    ];
    themeWave.startedAt = performance.now();
    themeWave.active = true;
  }

  // ===========================================================================
  // WebGL2 Context & Resource Management
  // ===========================================================================
  let gl = null;
  let isGL2 = false;
  let canvas = null;
  let active = false;
  let startTime = performance.now();

  let widthPx = 0, heightPx = 0, dpr = 1;
  let blurW = 320, blurH = 180;
  let bloomW = 240, bloomH = 135;

  let quadBuf = null;
  let rawWorldTex = null;
  let targets = [];
  let blurTargets = [];
  let bloomTargets = [];
  let iosDownTex = null, iosDownFbo = null, iosDownW = 0, iosDownH = 0;
  let programs = {};

  // Live optical configuration (defaults = Verbatim MuoniumPlayer v2.7.1-gtnh.3 GlassLiquidSurface + GlassLook)
  const config = {
    engine: "muonium",         // "muonium" | "iosmusic" | "solid"
    enabled: true,
    // Verbatim MuoniumPlayer v2.7.1-gtnh.3 GlassLiquidSurface.java & GlassLook.java:
    // "No blue wash, additive Fresnel, animated grain or second refraction pass."
    mpBlurSigma: 0.75,         // GlassBackdrop default = 0.75 (sub-pixel softness; 0 = pure sharp lens)
    mpTintStrength: 0.12,      // GlassLook.rootFactor(0.12) = 4.89%, interiorFactor(0.12) = 0.07%
    mpEdgeGlow: 0.90,          // GlassLiquidSurface directionalGain = 0.30 * clamp(edgeGlow,0,1.5) / 0.90
    mpFusionRadius: 0.0,       // Optional GlassEdgeBatch fusion (0 = verbatim single-pass lens)
    mpBloomStrength: 0.0,      // Optional bright-pass bloom (0 = verbatim pure GlassLiquidSurface)
    mpEdgeRefraction: 0.0,     // 0 = verbatim GlassLiquidSurface (no additive blue Fresnel pass!)
    ior: 1.45,
    dispersion: 0.055,
    tintRgb: [0.094, 0.137, 0.192],
    // iOSMusic exact ModConfig
    iosBlurLevel: 4,           // 0..10 (factor = round(1 + level*0.45))
    iosTransparency: 76,       // 0..100 (baseAlpha = 1 - trans/100)
    iosFrostOnly: false        // FrostOnly uniform
  };

  // ===========================================================================
  // Verbatim GLSL 300 es Shaders (with automatic GLSL 100 fallback)
  // ===========================================================================
  const VERT_300 = `#version 300 es
  in vec2 aPosition;
  uniform vec2 uResolution;
  uniform vec4 uQuad;
  out vec2 vPixel;
  void main() {
    vPixel = uQuad.xy + (aPosition * 0.5 + 0.5) * uQuad.zw;
    gl_Position = vec4(vPixel / uResolution * 2.0 - 1.0, 0.0, 1.0);
  }`;

  const INIT_SCENE_300 = `#version 300 es
  precision highp float;
  in vec2 vPixel;
  out vec4 outColor;
  uniform sampler2D uWorld;
  uniform vec2 uResolution;
  void main() {
    vec3 c = texture(uWorld, vPixel / uResolution).rgb;
    outColor = vec4(c, 0.0);
  }`;

  const COPY_300 = `#version 300 es
  precision highp float;
  in vec2 vPixel;
  out vec4 outColor;
  uniform sampler2D uScene;
  uniform vec2 uResolution;
  void main() {
    outColor = texture(uScene, vPixel / uResolution);
  }`;

  // Verbatim 9-tap separable Gaussian (matches ios_glass_blur.fsh & Skia blur)
  const BLUR_300 = `#version 300 es
  precision highp float;
  in vec2 vPixel;
  out vec4 outColor;
  uniform sampler2D uTex;
  uniform vec2 uResolution;
  uniform vec2 uStep;
  void main() {
    vec2 uv = vPixel / uResolution;
    vec4 color = texture(uTex, clamp(uv, 0.001, 0.999)) * 0.2270270270;
    color += texture(uTex, clamp(uv + uStep * 1.0, 0.001, 0.999)) * 0.1945945946;
    color += texture(uTex, clamp(uv - uStep * 1.0, 0.001, 0.999)) * 0.1945945946;
    color += texture(uTex, clamp(uv + uStep * 2.0, 0.001, 0.999)) * 0.1216216216;
    color += texture(uTex, clamp(uv - uStep * 2.0, 0.001, 0.999)) * 0.1216216216;
    color += texture(uTex, clamp(uv + uStep * 3.0, 0.001, 0.999)) * 0.0540540541;
    color += texture(uTex, clamp(uv - uStep * 3.0, 0.001, 0.999)) * 0.0540540541;
    color += texture(uTex, clamp(uv + uStep * 4.0, 0.001, 0.999)) * 0.0162162162;
    color += texture(uTex, clamp(uv - uStep * 4.0, 0.001, 0.999)) * 0.0162162162;
    outColor = vec4(color.rgb, 1.0);
  }`;

  // Verbatim MuoniumPlayer GlassBackdrop.java BLOOM_SKSL (lines 826-837)
  const MP_BLOOM_EXTRACT_300 = `#version 300 es
  precision highp float;
  in vec2 vPixel;
  out vec4 outColor;
  uniform sampler2D uRaw;
  uniform vec2 uResolution;
  uniform vec4 uParams; // x = 0.55 threshold, y = 0.45 window
  void main() {
    vec4 c = texture(uRaw, clamp(vPixel / uResolution, 0.001, 0.999));
    float l = dot(c.rgb, vec3(0.2126, 0.7152, 0.0722));
    float k = clamp((l - uParams.x) / max(uParams.y, 1e-4), 0.0, 1.0);
    k *= k;
    outColor = vec4(clamp(c.rgb, vec3(0.0), vec3(1.0)) * k, 1.0);
  }`;

  // ---------------------------------------------------------------------------
  // ENGINE A: Verbatim MuoniumPlayer GlassLiquidSurface + BLOOM + GlassRefraction
  //           + dimmedLiquidBackdrop + ThemeTransitionRenderer 3-ring ripple wave
  // ---------------------------------------------------------------------------
  const MUONIUM_SURFACE_300 = `#version 300 es
  precision highp float;
  in vec2 vPixel;
  out vec4 outColor;
  uniform sampler2D uScene;
  uniform sampler2D uBlurred;
  uniform sampler2D uBloom;
  uniform vec2 uResolution;
  uniform vec4 uBox;        // bottom-left physical px (x, y, w, h)
  uniform vec4 uClip;       // (left, bottom, right, top)
  uniform float uScale;     // dpr
  uniform vec4 uShape;      // x=radiusPx, y=superellipse(0=widget), z=strength, w=opacity
  uniform vec4 uCurve;      // OverShifted (0.7, 2.3, 5.2, 6.9)
  uniform vec4 uMisc;       // x=falloffPower(1.0), y=noise(0.006), z=directionalGain, w=edgeWidth(0.06)
  uniform vec4 uRefract;    // x=thicknessPx, y=IOR(1.45), z=dispersion(0.055), w=refractWeight
  uniform vec4 uFx;         // x=phase, y=fresnel(0.34), z=bloomStrength, w=blurMix
  uniform vec4 uTint;       // rgb=theme bg tint, a=GlassLook.rootFactor/interiorFactor
  uniform float uSheetVeil; // 0.0 normal, 0.46 dimmedLiquidBackdrop sheet veil
  // Verbatim ThemeTransitionRenderer.java 3-ring liquid wave uniforms
  uniform vec4 uWaveOrigin; // xy=originPx, z=waveRadiusPx, w=softnessPx
  uniform vec4 uWaveColor;  // rgb=targetAccent, a=envelopeAlpha

  float sdSuperellipse(vec2 p, float n) {
    vec2 a = abs(p);
    float numerator = pow(a.x, n) + pow(a.y, n) - 1.0;
    float denominator = n * sqrt(pow(a.x, 2.0 * n - 2.0) + pow(a.y, 2.0 * n - 2.0)) + 0.00001;
    return numerator / denominator;
  }

  float sdRoundBox(vec2 p, vec2 halfSize, float radius) {
    vec2 q = abs(p) - (halfSize - vec2(radius));
    return length(max(q, vec2(0.0))) + min(max(q.x, q.y), 0.0) - radius;
  }

  vec2 sdNormal(vec2 p, vec2 halfSize, float r) {
    float e = 0.75 * uScale;
    float dx = sdRoundBox(p + vec2(e, 0.0), halfSize, r) - sdRoundBox(p - vec2(e, 0.0), halfSize, r);
    float dy = sdRoundBox(p + vec2(0.0, e), halfSize, r) - sdRoundBox(p - vec2(0.0, e), halfSize, r);
    float len = max(sqrt(dx * dx + dy * dy), 0.0001);
    return vec2(dx, dy) / len;
  }

  float glassFalloff(float depth) {
    return 1.0 - uCurve.y * pow(uCurve.z * 2.718281828459045, -uCurve.w * depth - uCurve.x);
  }

  float edgeOffset(float depthPx, float thicknessPx, float n) {
    float xR = clamp(1.0 - depthPx / max(thicknessPx, 0.001), 0.0, 1.0);
    float thetaI = asin(clamp(xR * xR, 0.0, 0.9999));
    float thetaT = asin(clamp(sin(thetaI) / max(n, 0.01), -0.9999, 0.9999));
    return -tan(thetaT - thetaI) * thicknessPx;
  }

  float rand(vec2 p) {
    return fract(sin(dot(p, vec2(12.9898, 78.233))) * 43758.5453);
  }

  vec3 sampleBackdrop(vec2 px) {
    vec2 uv = clamp(px / uResolution, vec2(0.001), vec2(0.999));
    vec3 sharp = texture(uScene, uv).rgb;
    if (uFx.w <= 0.005) return sharp;
    return mix(sharp, texture(uBlurred, uv).rgb, uFx.w);
  }

  float softRing(float dist, float radius, float width) {
    if (radius <= 0.01 || width <= 0.01) return 0.0;
    return clamp(1.0 - abs(dist - radius) / width, 0.0, 1.0);
  }

  void main() {
    vec4 prev = texture(uScene, clamp(vPixel / uResolution, vec2(0.001), vec2(0.999)));
    if (vPixel.x < uClip.x || vPixel.x > uClip.z || vPixel.y < uClip.y || vPixel.y > uClip.w) {
      outColor = prev;
      return;
    }

    vec2 halfSize = max(uBox.zw * 0.5, vec2(0.5));
    vec2 center = uBox.xy + halfSize;
    vec2 local = vPixel - center;
    vec2 pNorm = local / halfSize;
    float radius = clamp(uShape.x, 0.0, min(halfSize.x, halfSize.y));

    float d;
    float depthNorm;
    if (uShape.y > 0.0) {
      d = sdSuperellipse(pNorm, max(2.001, uShape.y));
      depthNorm = max(0.0, -d);
    } else {
      d = sdRoundBox(local, halfSize, radius);
      depthNorm = clamp(max(0.0, -d) / (24.0 * uScale), 0.0, 1.0);
    }

    // Subtle elevation shadow outside rounded panel
    vec3 base = prev.rgb;
    float shCov = 0.0;
    if (d > 0.0 && uShape.y <= 0.0) {
      float sd = sdRoundBox(local + vec2(0.0, 6.0 * uScale), halfSize, radius);
      float sh = exp(-max(sd, 0.0) / (10.5 * uScale)) * 0.24 * uShape.w;
      base *= 1.0 - sh;
      shCov = sh;
    }

    float aa = uShape.y > 0.0 ? max(fwidth(d), 0.002) : max(fwidth(d), 0.5 * uScale);
    float mask = (1.0 - smoothstep(-aa, aa, d)) * clamp(uShape.w, 0.0, 1.0);
    if (mask <= 0.002) {
      outColor = vec4(base, max(prev.a, shCov));
      return;
    }

    // 1. Verbatim GlassLiquidSurface.SKSL (OverShifted/LiquidGlass exponential falloff)
    float lens = pow(max(0.0001, glassFalloff(depthNorm)), uMisc.x);
    lens = mix(1.0, lens, clamp(uShape.z, 0.0, 1.0));
    vec2 samplePoint;
    if (uShape.y > 0.0) {
      samplePoint = center + local * lens;
    } else {
      float localLen = length(local);
      vec2 towardCenter = localLen > 0.0001 ? -local / localLen : vec2(0.0);
      float bend = clamp((1.0 - lens) * 28.0, 0.0, 8.0) * uScale;
      samplePoint = vPixel + towardCenter * bend;
    }
    vec3 rgb = sampleBackdrop(samplePoint);

    // 2. Verbatim SkijaEffects.paintBloom (GlassBackdrop.BLOOM_SKSL additive PLUS)
    if (uFx.z > 0.004) {
      vec2 bUv = clamp(samplePoint / uResolution, vec2(0.001), vec2(0.999));
      rgb += texture(uBloom, bUv).rgb * uFx.z;
    }

    // 3. Verbatim GlassLiquidSurface directional angle gain + 0.006 grain
    float angle = length(pNorm) > 0.00001 ? atan(pNorm.y, pNorm.x) : 0.0;
    float glow = sin(angle - 0.5);
    float edgeBand = 1.0 - smoothstep(0.0, max(0.0001, uMisc.w), depthNorm);
    rgb *= 1.0 + glow * uMisc.z * edgeBand;
    rgb += (rand(vPixel * 0.001) - 0.5) * uMisc.y;

    // 4. Verbatim GlassRefraction.SKSL (Snell asin(xR^2) + tri-channel RGB dispersion + breathing Fresnel)
    if (uRefract.w > 0.002 && uShape.y <= 0.0) {
      float depthPx = max(0.0, -d);
      float thicknessPx = max(uRefract.x, 1.0);
      float band = 1.0 - smoothstep(0.0, thicknessPx, depthPx);
      if (band > 0.002) {
        vec2 normal = sdNormal(local, halfSize, radius);
        float off = edgeOffset(depthPx, thicknessPx, uRefract.y);
        float disp = uRefract.z;
        float red = sampleBackdrop(vPixel + normal * (off * (1.0 - disp))).r;
        float green = sampleBackdrop(vPixel + normal * off).g;
        float blue = sampleBackdrop(vPixel + normal * (off * (1.0 + disp))).b;
        float breathe = 0.92 + 0.08 * sin(uFx.x + (vPixel.x / uScale) * 0.008);
        float fresnel = pow(band, 2.5) * uFx.y * breathe;
        vec3 refrRgb = vec3(red, green, blue) + vec3(0.86, 0.93, 1.0) * fresnel;
        rgb = mix(rgb, refrRgb, clamp(band * uRefract.w, 0.0, 1.0));
      }
    }

    // 5. Verbatim SkijaEffects.dimmedLiquidBackdrop (SHEET_VEIL = 0.46) + GlassLook.tintedAlpha
    //    + ultra-gentle adaptive daylight sky readability glaze (engages ONLY over bright sky/clouds > 0.58!)
    if (uSheetVeil > 0.001) {
      rgb *= 1.0 - clamp(uSheetVeil, 0.0, 0.85);
    }
    float bgLuma = dot(rgb, vec3(0.299, 0.587, 0.114));
    float skyGlaze = smoothstep(0.58, 0.92, bgLuma) * 0.18 * (1.0 - clamp(uTint.a, 0.0, 0.90));
    rgb = mix(rgb, uTint.rgb, clamp(uTint.a + skyGlaze, 0.0, 0.95));

    // 6. Verbatim ThemeTransitionRenderer.java 3-ring liquid ripple wave (lines 57-67!)
    if (uWaveColor.a > 0.002) {
      float dist = length(vPixel - uWaveOrigin.xy);
      float wr = uWaveOrigin.z;
      float soft = uWaveOrigin.w;
      vec3 highlight = mix(uWaveColor.rgb, vec3(1.0), 0.48);
      float disc = clamp(1.0 - dist / max(wr * 0.98, 1.0), 0.0, 1.0);
      float r1 = softRing(dist, wr, soft);
      float r2 = softRing(dist, max(0.0, wr - soft * 1.35), soft * 0.78);
      float r3 = softRing(dist, max(0.0, wr - soft * 2.45), soft * 0.62);
      rgb += uWaveColor.rgb * (disc * 0.020 + r2 * 0.115) * uWaveColor.a;
      rgb += highlight * (r1 * 0.19 + r3 * 0.055) * uWaveColor.a;
    }

    outColor = vec4(clamp(mix(base, rgb, mask), 0.0, 1.0), max(prev.a, max(mask, shCov)));
  }`;

  // ---------------------------------------------------------------------------
  // ENGINE A-2: Verbatim MuoniumPlayer GlassEdgeBatch.SKSL (kSoftMin Mercury Fusion!)
  // ---------------------------------------------------------------------------
  const MUONIUM_FUSION_300 = `#version 300 es
  precision highp float;
  in vec2 vPixel;
  out vec4 outColor;
  uniform sampler2D uScene;
  uniform sampler2D uBlurred;
  uniform vec2 uResolution;
  uniform float uScale;
  uniform vec4 uCount;      // x = count (<=24), y = smoothing k (physical px), z = blurMix, w = alpha
  uniform vec4 uRects[24];  // xy = bottom-left physical px, zw = width/height physical px
  uniform vec4 uShapes[24]; // x = radiusPx, y = thicknessPx, z = IOR(1.45), w = strength
  uniform vec4 uMisc[24];   // x = dispersion(0.055), y = phase, z = fresnel(0.34), w = alpha

  float sdRoundBox(vec2 p, vec2 center, vec2 halfSize, float r) {
    vec2 q = abs(p - center) - (halfSize - vec2(r));
    return length(max(q, vec2(0.0))) + min(max(q.x, q.y), 0.0) - r;
  }

  float kSoftMin(float a, float b, float k) {
    if (k <= 0.0001) return min(a, b);
    float h = clamp(0.5 + 0.5 * (b - a) / k, 0.0, 1.0);
    return mix(b, a, h) - k * h * (1.0 - h);
  }

  float field(vec2 p, int n, float k) {
    float d = 1e6;
    for (int i = 0; i < 24; i++) {
      if (i >= n) break;
      vec4 rc = uRects[i];
      float m = k + 96.0 * uScale;
      if (p.x < rc.x - m || p.y < rc.y - m || p.x > rc.x + rc.z + m || p.y > rc.y + rc.w + m) continue;
      vec2 center = rc.xy + rc.zw * 0.5;
      vec2 halfSize = max(rc.zw * 0.5, vec2(0.5));
      float r = min(uShapes[i].x, min(halfSize.x, halfSize.y));
      d = kSoftMin(d, sdRoundBox(p, center, halfSize, r), k);
    }
    return d;
  }

  vec2 fieldNormal(vec2 p, int n, float k) {
    float e = 0.75 * uScale;
    float dx = field(p + vec2(e, 0.0), n, k) - field(p - vec2(e, 0.0), n, k);
    float dy = field(p + vec2(0.0, e), n, k) - field(p - vec2(0.0, e), n, k);
    float len = max(sqrt(dx * dx + dy * dy), 0.0001);
    return vec2(dx, dy) / len;
  }

  float edgeOffset(float depthPx, float thicknessPx, float n) {
    float xR = clamp(1.0 - depthPx / max(thicknessPx, 0.001), 0.0, 1.0);
    float thetaI = asin(clamp(xR * xR, 0.0, 0.9999));
    float thetaT = asin(clamp(sin(thetaI) / max(n, 0.01), -0.9999, 0.9999));
    return -tan(thetaT - thetaI) * thicknessPx;
  }

  vec3 sampleBackdrop(vec2 px) {
    vec2 uv = clamp(px / uResolution, vec2(0.001), vec2(0.999));
    vec3 s = texture(uScene, uv).rgb;
    if (uCount.z <= 0.005) return s;
    return mix(s, texture(uBlurred, uv).rgb, uCount.z);
  }

  void main() {
    vec4 prev = texture(uScene, clamp(vPixel / uResolution, vec2(0.001), vec2(0.999)));
    int n = int(uCount.x + 0.5);
    float k = max(uCount.y, 0.0);
    if (n <= 0) {
      outColor = prev;
      return;
    }

    float dField = 1e6;
    float nearestDistance = 1e6;
    vec4 shape = vec4(0.0);
    vec4 misc = vec4(1.0);
    for (int i = 0; i < 24; i++) {
      if (i >= n) break;
      vec4 rc = uRects[i];
      float m = k + 96.0 * uScale;
      if (vPixel.x < rc.x - m || vPixel.y < rc.y - m || vPixel.x > rc.x + rc.z + m || vPixel.y > rc.y + rc.w + m) continue;
      vec2 center = rc.xy + rc.zw * 0.5;
      vec2 halfSize = max(rc.zw * 0.5, vec2(0.5));
      float r = min(uShapes[i].x, min(halfSize.x, halfSize.y));
      float d = sdRoundBox(vPixel, center, halfSize, r);
      if (d < nearestDistance) {
        nearestDistance = d;
        shape = uShapes[i];
        misc = uMisc[i];
      }
      dField = kSoftMin(dField, d, k);
    }

    if (nearestDistance > 1e5) {
      outColor = prev;
      return;
    }
    float depth = -dField;
    if (depth <= 0.0 || shape.w <= 0.002) {
      outColor = prev;
      return;
    }
    float thickness = max(shape.y, 1.0);
    float band = 1.0 - smoothstep(0.0, thickness, depth);
    if (band <= 0.002) {
      outColor = prev;
      return;
    }

    vec2 normal = fieldNormal(vPixel, n, k);
    float off = edgeOffset(depth, thickness, shape.z);
    float disp = misc.x;
    float red = sampleBackdrop(vPixel + normal * (off * (1.0 - disp))).r;
    float green = sampleBackdrop(vPixel + normal * off).g;
    float blue = sampleBackdrop(vPixel + normal * (off * (1.0 + disp))).b;
    float breathe = 0.92 + 0.08 * sin(misc.y + (vPixel.x / uScale) * 0.008);
    float fresnel = pow(band, 2.5) * misc.z * breathe;
    vec3 rgb = vec3(red, green, blue) + vec3(0.86, 0.93, 1.0) * fresnel;
    float a = clamp(misc.w * band * uCount.w, 0.0, 1.0);
    outColor = vec4(clamp(mix(prev.rgb, clamp(rgb, 0.0, 1.0), a), 0.0, 1.0), max(prev.a, a));
  }`;

  // ---------------------------------------------------------------------------
  // ENGINE B: Verbatim wasd28696-pixel/iosmusic (glass.fsh + Glass.java + HudLayer.java)
  // ---------------------------------------------------------------------------
  const IOSMUSIC_300 = `#version 300 es
  precision highp float;
  in vec2 vPixel;
  out vec4 outColor;
  uniform sampler2D Sampler0; // Downsampled source for unrolled 5x5 Gaussian kernel
  uniform sampler2D Sampler1; // Full-res sharp scene for 14px RGB refracting rim
  uniform vec2 uResolution;
  uniform vec4 uBox;          // bottom-left physical px (x, y, w, h)
  uniform vec4 uClip;
  uniform float uRadius;      // physical px
  uniform float uScale;       // GuiScale / dpr
  uniform vec2 uBlurTexel;    // 1 / downsampledSize
  uniform vec4 uTint;         // rgb(9,11,17)/255 + baseAlpha
  uniform float uOpacity;
  uniform float uFrostOnly;
  uniform float uBorderAlpha; // 72/255 panels, 55/255 HudLayer island

  float sdRoundBox(vec2 p, vec2 b, float r) {
    vec2 q = abs(p) - b + vec2(r);
    return length(max(q, 0.0)) + min(max(q.x, q.y), 0.0) - r;
  }

  void main() {
    vec4 prev = texture(Sampler1, clamp(vPixel / uResolution, vec2(0.001), vec2(0.999)));
    if (vPixel.x < uClip.x || vPixel.x > uClip.z || vPixel.y < uClip.y || vPixel.y > uClip.w) {
      outColor = prev;
      return;
    }

    vec2 center = uBox.xy + uBox.zw * 0.5;
    vec2 halfSize = max(uBox.zw * 0.5, vec2(0.0));
    float radius = clamp(uRadius, 0.0, min(halfSize.x, halfSize.y));
    vec2 p = vPixel - center;
    float d = sdRoundBox(p, halfSize, radius);

    // Exact Glass.java lines 238-243: 6-layer floating ambient drop shadow (grow = i*2.5, y+8)
    vec3 base = prev.rgb;
    float shCov = 0.0;
    if (d > 0.0) {
      float shAcc = 0.0;
      float vertT = clamp(1.0 - (vPixel.y - uBox.y) / max(uBox.w, 1.0), 0.0, 1.0);
      for (int i = 1; i <= 6; i++) {
        float fi = float(i);
        float grow = fi * 2.5 * uScale;
        float sd = sdRoundBox(p + vec2(0.0, 8.0 * uScale), halfSize + vec2(grow), radius + grow);
        float layerMask = 1.0 - smoothstep(-0.75 * uScale, 0.75 * uScale, sd);
        float a = (19.0 / 255.0) * uOpacity * (1.0 - fi / 8.0) * mix(1.0, 0.45, vertT);
        shAcc = shAcc + a * layerMask * (1.0 - shAcc);
      }
      base *= 1.0 - shAcc;
      shCov = shAcc;
    }

    float aa = max(fwidth(d), 0.5 * uScale);
    float coverage = (1.0 - smoothstep(-aa, aa, d)) * uOpacity;
    if (coverage <= 0.0005) {
      outColor = vec4(base, max(prev.a, shCov));
      return;
    }

    // Exact iosmusic/shaders/core/glass.fsh lines 35-97
    vec2 uv = vPixel / uResolution;
    vec2 pGui = vec2(p.x, -p.y) / max(uScale, 0.001);
    vec2 halfGui = halfSize / max(uScale, 0.001);
    float dGui = d / max(uScale, 0.001);
    vec2 dir = normalize(pGui + vec2(0.0001, 0.0001));
    float edge = smoothstep(-min(halfGui.x, halfGui.y) * 0.28, 0.0, dGui);
    vec2 lens = pGui * uScale * 0.044 / uResolution;
    vec2 offset = lens + dir * edge * 0.016;
    offset.y = -offset.y;

    // Exact unrolled 25-tap 5x5 Gaussian kernel (/ 256.0)
    vec2 centerUv = clamp(uv + offset, 0.0, 1.0);
    vec2 t = uBlurTexel;
    vec3 soft = vec3(0.0);
    soft += texture(Sampler0, clamp(centerUv + vec2(-2.0, -2.0) * t, 0.0, 1.0)).rgb * 1.0;
    soft += texture(Sampler0, clamp(centerUv + vec2(-1.0, -2.0) * t, 0.0, 1.0)).rgb * 4.0;
    soft += texture(Sampler0, clamp(centerUv + vec2( 0.0, -2.0) * t, 0.0, 1.0)).rgb * 6.0;
    soft += texture(Sampler0, clamp(centerUv + vec2( 1.0, -2.0) * t, 0.0, 1.0)).rgb * 4.0;
    soft += texture(Sampler0, clamp(centerUv + vec2( 2.0, -2.0) * t, 0.0, 1.0)).rgb * 1.0;
    soft += texture(Sampler0, clamp(centerUv + vec2(-2.0, -1.0) * t, 0.0, 1.0)).rgb * 4.0;
    soft += texture(Sampler0, clamp(centerUv + vec2(-1.0, -1.0) * t, 0.0, 1.0)).rgb * 16.0;
    soft += texture(Sampler0, clamp(centerUv + vec2( 0.0, -1.0) * t, 0.0, 1.0)).rgb * 24.0;
    soft += texture(Sampler0, clamp(centerUv + vec2( 1.0, -1.0) * t, 0.0, 1.0)).rgb * 16.0;
    soft += texture(Sampler0, clamp(centerUv + vec2( 2.0, -1.0) * t, 0.0, 1.0)).rgb * 4.0;
    soft += texture(Sampler0, clamp(centerUv + vec2(-2.0,  0.0) * t, 0.0, 1.0)).rgb * 6.0;
    soft += texture(Sampler0, clamp(centerUv + vec2(-1.0,  0.0) * t, 0.0, 1.0)).rgb * 24.0;
    soft += texture(Sampler0, clamp(centerUv + vec2( 0.0,  0.0) * t, 0.0, 1.0)).rgb * 36.0;
    soft += texture(Sampler0, clamp(centerUv + vec2( 1.0,  0.0) * t, 0.0, 1.0)).rgb * 24.0;
    soft += texture(Sampler0, clamp(centerUv + vec2( 2.0,  0.0) * t, 0.0, 1.0)).rgb * 6.0;
    soft += texture(Sampler0, clamp(centerUv + vec2(-2.0,  1.0) * t, 0.0, 1.0)).rgb * 4.0;
    soft += texture(Sampler0, clamp(centerUv + vec2(-1.0,  1.0) * t, 0.0, 1.0)).rgb * 16.0;
    soft += texture(Sampler0, clamp(centerUv + vec2( 0.0,  1.0) * t, 0.0, 1.0)).rgb * 24.0;
    soft += texture(Sampler0, clamp(centerUv + vec2( 1.0,  1.0) * t, 0.0, 1.0)).rgb * 16.0;
    soft += texture(Sampler0, clamp(centerUv + vec2( 2.0,  1.0) * t, 0.0, 1.0)).rgb * 4.0;
    soft += texture(Sampler0, clamp(centerUv + vec2(-2.0,  2.0) * t, 0.0, 1.0)).rgb * 1.0;
    soft += texture(Sampler0, clamp(centerUv + vec2(-1.0,  2.0) * t, 0.0, 1.0)).rgb * 4.0;
    soft += texture(Sampler0, clamp(centerUv + vec2( 0.0,  2.0) * t, 0.0, 1.0)).rgb * 6.0;
    soft += texture(Sampler0, clamp(centerUv + vec2( 1.0,  2.0) * t, 0.0, 1.0)).rgb * 4.0;
    soft += texture(Sampler0, clamp(centerUv + vec2( 2.0,  2.0) * t, 0.0, 1.0)).rgb * 1.0;
    soft /= 256.0;

    float rimBand = 1.0 - smoothstep(0.0, 14.0, -dGui);
    vec3 background;
    if (uFrostOnly > 0.5) {
      background = soft;
    } else {
      vec2 rimOffset = lens * 1.35 + dir * edge * 0.034;
      rimOffset.y = -rimOffset.y;
      vec3 rim = vec3(
        texture(Sampler1, clamp(uv + rimOffset * 1.32, 0.0, 1.0)).r,
        texture(Sampler1, clamp(uv + rimOffset, 0.0, 1.0)).g,
        texture(Sampler1, clamp(uv + rimOffset * 0.68, 0.0, 1.0)).b
      );
      background = mix(soft, rim, rimBand * 0.9);
    }

    float luma = dot(background, vec3(0.299, 0.587, 0.114));
    background = mix(vec3(luma), background, 1.15);

    vec3 color = mix(background, uTint.rgb, uTint.a);

    // Exact 6% inner thickness shade (no painted fake gloss!)
    float innerShade = smoothstep(-10.0, 0.0, dGui);
    color *= 1.0 - 0.06 * innerShade;

    // Exact Glass.java / HudLayer.java crisp 1px white outline inset 0.5px
    float borderLine = 1.0 - smoothstep(0.35, 1.05, abs(dGui + 0.5));
    color = mix(color, vec3(1.0), borderLine * uBorderAlpha * uOpacity);

    outColor = vec4(clamp(mix(base, color, coverage), 0.0, 1.0), max(prev.a, max(coverage, shCov)));
  }`;

  function adaptShader(src, isVert) {
    if (isGL2) return src;
    let s = src.replace(/^\s*#version\s+300\s+es\s*/m, "");
    if (isVert) {
      s = s.replace(/\bin\s+vec2\s+aPosition;/, "attribute vec2 aPosition;");
      s = s.replace(/\bout\s+vec2\s+vPixel;/, "varying vec2 vPixel;");
    } else {
      s = s.replace(/\bin\s+vec2\s+vPixel;/, "varying vec2 vPixel;");
      s = s.replace(/\bout\s+vec4\s+outColor;/, "");
      s = s.replace(/\boutColor\b/g, "gl_FragColor");
      s = s.replace(/\btexture\s*\(/g, "texture2D(");
      s = s.replace(/\bfwidth\s*\([^)]*\)/g, "(0.75 * uScale)");
    }
    return s;
  }

  function compileShader(type, src) {
    const sh = gl.createShader(type);
    gl.shaderSource(sh, adaptShader(src, type === gl.VERTEX_SHADER));
    gl.compileShader(sh);
    if (!gl.getShaderParameter(sh, gl.COMPILE_STATUS)) {
      console.error("GlassEngine shader error:", gl.getShaderInfoLog(sh));
      gl.deleteShader(sh);
      return null;
    }
    return sh;
  }

  function createProgram(fragSrc) {
    const vs = compileShader(gl.VERTEX_SHADER, VERT_300);
    const fs = compileShader(gl.FRAGMENT_SHADER, fragSrc);
    if (!vs || !fs) return null;
    const p = gl.createProgram();
    gl.attachShader(p, vs);
    gl.attachShader(p, fs);
    gl.linkProgram(p);
    gl.deleteShader(vs);
    gl.deleteShader(fs);
    if (!gl.getProgramParameter(p, gl.LINK_STATUS)) {
      console.error("GlassEngine link error:", gl.getProgramInfoLog(p));
      gl.deleteProgram(p);
      return null;
    }
    const uniforms = {};
    const count = gl.getProgramParameter(p, gl.ACTIVE_UNIFORMS);
    for (let i = 0; i < count; i++) {
      const info = gl.getActiveUniform(p, i);
      if (!info) continue;
      const cleanName = info.name.replace(/\[0\]$/, "");
      uniforms[cleanName] = gl.getUniformLocation(p, cleanName);
    }
    return { p, uniforms, aPos: gl.getAttribLocation(p, "aPosition") };
  }

  function makeTexture(w, h) {
    const tex = gl.createTexture();
    gl.bindTexture(gl.TEXTURE_2D, tex);
    gl.texParameteri(gl.TEXTURE_2D, gl.TEXTURE_MIN_FILTER, gl.LINEAR);
    gl.texParameteri(gl.TEXTURE_2D, gl.TEXTURE_MAG_FILTER, gl.LINEAR);
    gl.texParameteri(gl.TEXTURE_2D, gl.TEXTURE_WRAP_S, gl.CLAMP_TO_EDGE);
    gl.texParameteri(gl.TEXTURE_2D, gl.TEXTURE_WRAP_T, gl.CLAMP_TO_EDGE);
    if (w > 0 && h > 0) gl.texImage2D(gl.TEXTURE_2D, 0, gl.RGBA, w, h, 0, gl.RGBA, gl.UNSIGNED_BYTE, null);
    return tex;
  }

  function makeTarget(w, h) {
    const texture = makeTexture(w, h);
    const framebuffer = gl.createFramebuffer();
    gl.bindFramebuffer(gl.FRAMEBUFFER, framebuffer);
    gl.framebufferTexture2D(gl.FRAMEBUFFER, gl.COLOR_ATTACHMENT0, gl.TEXTURE_2D, texture, 0);
    gl.bindFramebuffer(gl.FRAMEBUFFER, null);
    return { framebuffer, texture, w, h };
  }

  function destroyTarget(t) {
    if (!t || !gl) return;
    if (t.framebuffer) gl.deleteFramebuffer(t.framebuffer);
    if (t.texture) gl.deleteTexture(t.texture);
  }

  function useProg(prog, resW, resH, quad) {
    gl.useProgram(prog.p);
    gl.bindBuffer(gl.ARRAY_BUFFER, quadBuf);
    gl.enableVertexAttribArray(prog.aPos);
    gl.vertexAttribPointer(prog.aPos, 2, gl.FLOAT, false, 0, 0);
    gl.uniform2f(prog.uniforms.uResolution, resW, resH);
    gl.uniform4f(prog.uniforms.uQuad, quad[0], quad[1], quad[2], quad[3]);
  }

  function copyFbo(src, dst) {
    if (isGL2) {
      gl.bindFramebuffer(gl.READ_FRAMEBUFFER, src.framebuffer);
      gl.bindFramebuffer(gl.DRAW_FRAMEBUFFER, dst.framebuffer);
      gl.blitFramebuffer(0, 0, widthPx, heightPx, 0, 0, widthPx, heightPx, gl.COLOR_BUFFER_BIT, gl.NEAREST);
    } else {
      gl.bindFramebuffer(gl.FRAMEBUFFER, dst.framebuffer);
      gl.viewport(0, 0, widthPx, heightPx);
      gl.activeTexture(gl.TEXTURE0);
      gl.bindTexture(gl.TEXTURE_2D, src.texture);
      useProg(programs.copy, widthPx, heightPx, [0, 0, widthPx, heightPx]);
      gl.uniform1i(programs.copy.uniforms.uScene, 0);
      gl.drawArrays(gl.TRIANGLE_STRIP, 0, 4);
    }
  }

  function ensureIosDownTarget(factor) {
    const w = Math.max(32, Math.floor(widthPx / factor));
    const h = Math.max(32, Math.floor(heightPx / factor));
    if (iosDownTex && iosDownW === w && iosDownH === h) return;
    if (iosDownFbo) gl.deleteFramebuffer(iosDownFbo);
    if (iosDownTex) gl.deleteTexture(iosDownTex);
    iosDownW = w;
    iosDownH = h;
    iosDownTex = makeTexture(w, h);
    iosDownFbo = gl.createFramebuffer();
    gl.bindFramebuffer(gl.FRAMEBUFFER, iosDownFbo);
    gl.framebufferTexture2D(gl.FRAMEBUFFER, gl.COLOR_ATTACHMENT0, gl.TEXTURE_2D, iosDownTex, 0);
    gl.bindFramebuffer(gl.FRAMEBUFFER, null);
  }

  function init(canvasEl) {
    canvas = canvasEl;
    if (!canvas) return false;
    gl = canvas.getContext("webgl2", { alpha: true, premultipliedAlpha: false, antialias: false, powerPreference: "high-performance" });
    isGL2 = !!gl;
    if (!gl) gl = canvas.getContext("webgl", { alpha: true, premultipliedAlpha: false, antialias: false });
    if (!gl) return false;

    programs = {
      initScene: createProgram(INIT_SCENE_300),
      copy: createProgram(COPY_300),
      blur: createProgram(BLUR_300),
      bloomExtract: createProgram(MP_BLOOM_EXTRACT_300),
      mpSurface: createProgram(MUONIUM_SURFACE_300),
      mpFusion: createProgram(MUONIUM_FUSION_300),
      iosmusic: createProgram(IOSMUSIC_300)
    };
    if (Object.values(programs).some(p => !p)) return false;

    quadBuf = gl.createBuffer();
    gl.bindBuffer(gl.ARRAY_BUFFER, quadBuf);
    gl.bufferData(gl.ARRAY_BUFFER, new Float32Array([-1, -1, 1, -1, -1, 1, 1, 1]), gl.STATIC_DRAW);

    rawWorldTex = makeTexture(0, 0);
    resize();
    window.addEventListener("resize", resize);

    active = true;
    document.body.classList.add("has-webgl-glass");
    return true;
  }

  function resize() {
    if (!gl || !canvas) return;
    dpr = Math.min(window.devicePixelRatio || 1, 1.75);
    const w = Math.max(1, Math.round(window.innerWidth * dpr));
    const h = Math.max(1, Math.round(window.innerHeight * dpr));
    if (w === widthPx && h === heightPx && targets.length === 2) return;

    widthPx = w;
    heightPx = h;
    canvas.width = w;
    canvas.height = h;

    targets.forEach(destroyTarget);
    blurTargets.forEach(destroyTarget);
    bloomTargets.forEach(destroyTarget);

    targets = [makeTarget(w, h), makeTarget(w, h)];
    blurW = Math.max(96, Math.round(w * 0.40));
    blurH = Math.max(54, Math.round(h * 0.40));
    blurTargets = [makeTarget(blurW, blurH), makeTarget(blurW, blurH)];

    bloomW = Math.max(64, Math.round(w * 0.25));
    bloomH = Math.max(36, Math.round(h * 0.25));
    bloomTargets = [makeTarget(bloomW, bloomH), makeTarget(bloomW, bloomH)];

    iosDownW = 0;
    iosDownH = 0;
  }

  function setConfig(patch) {
    Object.assign(config, patch || {});
  }

  function getConfig() {
    return Object.assign({}, config);
  }

  function runGaussianBlur(srcTex, sigmaCss) {
    const spread = clamp(sigmaCss * 0.65, 0.25, 14.0);
    gl.disable(gl.BLEND);
    gl.viewport(0, 0, blurW, blurH);
    gl.activeTexture(gl.TEXTURE0);

    gl.bindFramebuffer(gl.FRAMEBUFFER, blurTargets[0].framebuffer);
    gl.bindTexture(gl.TEXTURE_2D, srcTex);
    useProg(programs.blur, blurW, blurH, [0, 0, blurW, blurH]);
    gl.uniform1i(programs.blur.uniforms.uTex, 0);
    gl.uniform2f(programs.blur.uniforms.uStep, spread / blurW, 0.0);
    gl.drawArrays(gl.TRIANGLE_STRIP, 0, 4);

    gl.bindFramebuffer(gl.FRAMEBUFFER, blurTargets[1].framebuffer);
    gl.bindTexture(gl.TEXTURE_2D, blurTargets[0].texture);
    gl.uniform2f(programs.blur.uniforms.uStep, 0.0, spread / blurH);
    gl.drawArrays(gl.TRIANGLE_STRIP, 0, 4);
    return blurTargets[1].texture;
  }

  function runMuoniumBloom(srcTex, sigmaCss) {
    gl.disable(gl.BLEND);
    gl.viewport(0, 0, bloomW, bloomH);
    gl.activeTexture(gl.TEXTURE0);

    gl.bindFramebuffer(gl.FRAMEBUFFER, bloomTargets[0].framebuffer);
    gl.bindTexture(gl.TEXTURE_2D, srcTex);
    useProg(programs.bloomExtract, bloomW, bloomH, [0, 0, bloomW, bloomH]);
    gl.uniform1i(programs.bloomExtract.uniforms.uRaw, 0);
    gl.uniform4f(programs.bloomExtract.uniforms.uParams, 0.55, 0.45, 0.0, 0.0);
    gl.drawArrays(gl.TRIANGLE_STRIP, 0, 4);

    const bloomSigma = Math.max(6.0, sigmaCss * 1.6);
    const step = clamp(bloomSigma * 0.42, 1.8, 12.0);
    gl.bindFramebuffer(gl.FRAMEBUFFER, bloomTargets[1].framebuffer);
    gl.bindTexture(gl.TEXTURE_2D, bloomTargets[0].texture);
    useProg(programs.blur, bloomW, bloomH, [0, 0, bloomW, bloomH]);
    gl.uniform1i(programs.blur.uniforms.uTex, 0);
    gl.uniform2f(programs.blur.uniforms.uStep, step / bloomW, 0.0);
    gl.drawArrays(gl.TRIANGLE_STRIP, 0, 4);

    gl.bindFramebuffer(gl.FRAMEBUFFER, bloomTargets[0].framebuffer);
    gl.bindTexture(gl.TEXTURE_2D, bloomTargets[1].texture);
    gl.uniform2f(programs.blur.uniforms.uStep, 0.0, step / bloomH);
    gl.drawArrays(gl.TRIANGLE_STRIP, 0, 4);

    return bloomTargets[0].texture;
  }

  function runIosDownsample(srcFbo, srcTex, blurLevel) {
    const factor = Math.max(1, Math.min(5, Math.round(1 + clamp(blurLevel, 0, 10) * 0.45)));
    ensureIosDownTarget(factor);
    if (isGL2 && srcFbo) {
      gl.bindFramebuffer(gl.READ_FRAMEBUFFER, srcFbo);
      gl.bindFramebuffer(gl.DRAW_FRAMEBUFFER, iosDownFbo);
      gl.blitFramebuffer(0, 0, widthPx, heightPx, 0, 0, iosDownW, iosDownH, gl.COLOR_BUFFER_BIT, gl.LINEAR);
    } else {
      gl.bindFramebuffer(gl.FRAMEBUFFER, iosDownFbo);
      gl.viewport(0, 0, iosDownW, iosDownH);
      gl.activeTexture(gl.TEXTURE0);
      gl.bindTexture(gl.TEXTURE_2D, srcTex);
      useProg(programs.copy, iosDownW, iosDownH, [0, 0, iosDownW, iosDownH]);
      gl.uniform1i(programs.copy.uniforms.uScene, 0);
      gl.drawArrays(gl.TRIANGLE_STRIP, 0, 4);
    }
    return { tex: iosDownTex, texelX: 1.0 / iosDownW, texelY: 1.0 / iosDownH };
  }

  function ancestorOpacity(el) {
    let a = 1.0;
    for (let p = el; p && p !== document.body; p = p.parentElement) {
      const cs = window.getComputedStyle(p);
      if (cs.display === "none" || cs.visibility === "hidden") return 0;
      a *= parseFloat(cs.opacity);
      if (a < 0.03) return 0;
    }
    return a;
  }

  function collectSurfaces(vw, vh) {
    const surfaces = [];
    const fusionGroups = [];
    if (!config.enabled || config.engine === "solid") return { surfaces, fusionGroups };

    const nodes = document.querySelectorAll("[data-glass-surface]");
    nodes.forEach(el => {
      const alpha = ancestorOpacity(el);
      if (alpha < 0.04) return;
      const r = el.getBoundingClientRect();
      if (r.width < 12 || r.height < 12) return;
      if (r.right < 0 || r.left > vw || r.bottom < 0 || r.top > vh) return;

      const role = el.getAttribute("data-glass-surface") || "panel";
      // Exact DownloadDynamicIsland.java: opaque/tinted PILL, COMPACT, BOUNCE styles skip refractive glass pass when collapsed
      if (role === "island" && !el.classList.contains("expanded") &&
          (el.classList.contains("style-pill") || el.classList.contains("style-compact") || el.classList.contains("style-bounce"))) {
        return;
      }

      const cs = window.getComputedStyle(el);
      let radiusCss = parseFloat(cs.borderTopLeftRadius) || 18;
      if (role === "island" && !el.classList.contains("expanded")) radiusCss = Math.min(r.width, r.height) * 0.5;
      if (role === "pill") radiusCss = Math.min(r.width, r.height) * 0.5;
      radiusCss = Math.min(radiusCss, r.width * 0.5, r.height * 0.5);

      let layer = 10;
      if (role === "mp-nei") layer = 9;
      else if (role === "mp-shell") layer = 10;
      else if (role === "card") layer = 20;
      else if (role === "b3d") layer = 35;
      else if (role === "pill") layer = 40;
      else if (role === "island") layer = 50;
      else if (role === "popover") layer = 58;
      else if (role === "sheet") layer = 68;

      surfaces.push({
        el,
        role,
        r,
        xPx: r.left * dpr,
        yPx: (vh - r.bottom) * dpr,
        wPx: r.width * dpr,
        hPx: r.height * dpr,
        radiusPx: radiusCss * dpr,
        opacity: alpha,
        layer,
        isSheet: role === "sheet" || role === "popover",
        isCard: role === "card",
        isIsland: role === "island",
        isExpandedIsland: role === "island" && el.classList.contains("expanded"),
        isElement: role === "card" || role === "pill" || role === "island"
      });
    });

    surfaces.sort((a, b) => a.layer - b.layer);

    // Collect MuoniumPlayer GlassEdgeBatch smooth-union fusion groups!
    if (config.engine === "muonium" && config.mpFusionRadius > 0.2) {
      document.querySelectorAll("[data-glass-fusion]").forEach(groupEl => {
        const gAlpha = ancestorOpacity(groupEl);
        if (gAlpha < 0.05) return;
        const kCss = Math.min(32, config.mpFusionRadius);
        const sel = groupEl.getAttribute("data-fusion-items") || ":scope > button";
        const children = groupEl.querySelectorAll(sel);
        const boxes = [];
        let minX = Infinity, minY = Infinity, maxX = -Infinity, maxY = -Infinity;

        children.forEach(ch => {
          if (boxes.length >= 24) return;
          const cr = ch.getBoundingClientRect();
          if (cr.width < 12 || cr.height < 12) return;
          const ccs = window.getComputedStyle(ch);
          if (ccs.display === "none" || ccs.visibility === "hidden" || parseFloat(ccs.opacity) < 0.05) return;
          const x = cr.left * dpr;
          const y = (vh - cr.bottom) * dpr;
          const w = cr.width * dpr;
          const h = cr.height * dpr;
          const rad = Math.min((parseFloat(ccs.borderTopLeftRadius) || 12) * dpr, w * 0.5, h * 0.5);
          // Exact GlassRefraction.drawElementEdge: clamp(min(w,h)*0.34, 2.5, 9.0)
          const thick = clamp(Math.min(cr.width, cr.height) * 0.34, 2.5, 9.0) * dpr;
          boxes.push({ x, y, w, h, rad, thick });
          minX = Math.min(minX, x);
          minY = Math.min(minY, y);
          maxX = Math.max(maxX, x + w);
          maxY = Math.max(maxY, y + h);
        });

        if (boxes.length >= 2) {
          fusionGroups.push({
            boxes,
            kPx: kCss * dpr,
            bounds: [minX, minY, maxX, maxY],
            alpha: gAlpha
          });
        }
      });
    }

    return { surfaces, fusionGroups };
  }

  function renderFrame(worldCanvas) {
    if (!active || !gl || !worldCanvas) return;

    const now = performance.now();
    const vw = window.innerWidth;
    const vh = window.innerHeight;
    if (Math.round(vw * dpr) !== widthPx || Math.round(vh * dpr) !== heightPx) resize();

    const { surfaces, fusionGroups } = collectSurfaces(vw, vh);
    if (surfaces.length === 0 && fusionGroups.length === 0) {
      gl.bindFramebuffer(gl.FRAMEBUFFER, null);
      gl.viewport(0, 0, widthPx, heightPx);
      gl.clearColor(0, 0, 0, 0);
      gl.clear(gl.COLOR_BUFFER_BIT);
      return;
    }

    // 1. Upload live 3D world canvas
    gl.disable(gl.BLEND);
    gl.activeTexture(gl.TEXTURE0);
    gl.bindTexture(gl.TEXTURE_2D, rawWorldTex);
    gl.pixelStorei(gl.UNPACK_FLIP_Y_WEBGL, true);
    gl.texImage2D(gl.TEXTURE_2D, 0, gl.RGBA, gl.RGBA, gl.UNSIGNED_BYTE, worldCanvas);
    gl.pixelStorei(gl.UNPACK_FLIP_Y_WEBGL, false);

    // 2. Seed ping-pong source FBO with (worldRGB, alpha=0.0)
    let source = targets[0];
    let dest = targets[1];
    gl.bindFramebuffer(gl.FRAMEBUFFER, source.framebuffer);
    gl.viewport(0, 0, widthPx, heightPx);
    useProg(programs.initScene, widthPx, heightPx, [0, 0, widthPx, heightPx]);
    gl.uniform1i(programs.initScene.uniforms.uWorld, 0);
    gl.drawArrays(gl.TRIANGLE_STRIP, 0, 4);

    // 3. Engine-specific pre-passes
    let mpBlurTex = source.texture;
    let mpBloomTex = source.texture;
    let iosDown = null;

    if (config.engine === "muonium") {
      if (config.mpBlurSigma > 0.04) mpBlurTex = runGaussianBlur(source.texture, config.mpBlurSigma);
      if (config.mpBloomStrength > 0.004) mpBloomTex = runMuoniumBloom(source.texture, config.mpBlurSigma);
    } else if (config.engine === "iosmusic") {
      iosDown = runIosDownsample(source.framebuffer, source.texture, config.iosBlurLevel);
    }

    // Exact MuoniumPlayer GlassRefraction breathing phase: (seconds * 0.9) % 2PI
    const mpPhase = (((now - startTime) * 0.001) * 0.9) % (Math.PI * 2);

    // Compute ThemeTransitionRenderer.java 3-ring ripple wave state
    let waveLinear = 0, waveEnv = 0;
    if (themeWave.active) {
      waveLinear = (now - themeWave.startedAt) / themeWave.durationMs;
      if (waveLinear >= 1.0) {
        themeWave.active = false;
      } else {
        waveEnv = Math.sin(Math.PI * clamp(waveLinear, 0, 1));
      }
    }

    // 4. Composite every surface into ping-pong FBO
    gl.viewport(0, 0, widthPx, heightPx);
    gl.disable(gl.BLEND);

    for (let i = 0; i < surfaces.length; i++) {
      const it = surfaces[i];
      const pad = Math.round((config.engine === "iosmusic" ? 26 : 30) * dpr);
      const qx = Math.max(0, Math.floor(it.xPx - pad));
      const qy = Math.max(0, Math.floor(it.yPx - pad));
      const qr = Math.min(widthPx, Math.ceil(it.xPx + it.wPx + pad));
      const qt = Math.min(heightPx, Math.ceil(it.yPx + it.hPx + pad));
      const qw = qr - qx;
      const qh = qt - qy;
      if (qw <= 0 || qh <= 0) continue;

      copyFbo(source, dest);
      gl.bindFramebuffer(gl.FRAMEBUFFER, dest.framebuffer);
      gl.viewport(0, 0, widthPx, heightPx);

      if (config.engine === "muonium") {
        const p = programs.mpSurface;
        const u = p.uniforms;
        gl.activeTexture(gl.TEXTURE0);
        gl.bindTexture(gl.TEXTURE_2D, source.texture);
        gl.activeTexture(gl.TEXTURE1);
        gl.bindTexture(gl.TEXTURE_2D, mpBlurTex);
        gl.activeTexture(gl.TEXTURE2);
        gl.bindTexture(gl.TEXTURE_2D, mpBloomTex);

        useProg(p, widthPx, heightPx, [qx, qy, qw, qh]);
        gl.uniform1i(u.uScene, 0);
        gl.uniform1i(u.uBlurred, 1);
        gl.uniform1i(u.uBloom, 2);
        gl.uniform4f(u.uBox, it.xPx, it.yPx, it.wPx, it.hPx);
        gl.uniform4f(u.uClip, 0, 0, widthPx, heightPx);
        gl.uniform1f(u.uScale, dpr);

        // Exact GlassLook.java line 127: expanded MusicCard uses pure Gaussian frost (strength=0),
        // while collapsed Island / Shell / NEI use verbatim GlassLiquidSurface lens (strength=1.0)!
        gl.uniform4f(u.uShape, it.radiusPx, 0.0, it.isExpandedIsland ? 0.0 : 1.0, it.opacity);
        // Exact OverShifted curve from GlassLiquidSurface.java line 169
        gl.uniform4f(u.uCurve, 0.7, 2.3, 5.2, 6.9);
        // Exact GlassLiquidSurface.java directionalGain = 0.30 * clamp(edgeGlow,0,1.5) / 0.90, noise = 0.006, edge = 0.06
        const dirGain = 0.30 * clamp(config.mpEdgeGlow, 0, 1.5) / 0.90;
        gl.uniform4f(u.uMisc, 1.0, 0.006, dirGain, 0.06);

        // Exact GlassRefraction.java panel vs element edge thickness
        const minSide = Math.min(it.r.width, it.r.height);
        const thickCss = it.isElement
          ? clamp(minSide * 0.34, 2.5, 9.0)
          : clamp(minSide * 0.45, 6.0, 28.0);
        const refractWeight = config.mpEdgeRefraction * clamp(config.mpEdgeGlow, 0, 1);
        gl.uniform4f(u.uRefract, thickCss * dpr, config.ior, config.dispersion, refractWeight);

        // Verbatim GlassLook.java line 190 & 135:
        // - Collapsed ISLAND uses sigma=0 (100% crystal sharp water-drop lens!)
        // - Expanded MusicCard uses paintMusicCardFrost (smooth Gaussian blur!)
        // - Main panels & NEI docks use subtle sub-pixel blurSigma (0.75 -> 0.16 crystal clear!)
        const blurMix = it.isExpandedIsland
          ? (config.mpBlurSigma <= 0.001 ? 0.0 : clamp(config.mpBlurSigma * 1.1, 0.45, 1.0))
          : ((it.isIsland || config.mpBlurSigma <= 0.04) ? 0.0 : clamp(config.mpBlurSigma / 4.2, 0.0, 1.0));
        gl.uniform4f(u.uFx, mpPhase, 0.34 * clamp(config.mpEdgeGlow, 0, 1.5), config.mpBloomStrength, blurMix);

        // Verbatim DownloadDynamicIsland.java line 3692 (if (frosted) return; -> 0% tint on island!)
        // and GlassLook.java line 448/459 (rootFactor(0.12)=4.89%, interiorFactor(0.12)=0.07%)
        const tintA = it.isIsland
          ? 0.0
          : (it.isCard
            ? mpInteriorFactor(config.mpTintStrength)
            : mpRootFactor(config.mpTintStrength));
        gl.uniform4f(u.uTint, config.tintRgb[0], config.tintRgb[1], config.tintRgb[2], clamp(tintA, 0.0, 0.92));
        // Exact SkijaEffects.dimmedLiquidBackdrop SHEET_VEIL = 0.46
        gl.uniform1f(u.uSheetVeil, it.isSheet ? 0.46 : 0.0);

        // Exact ThemeTransitionRenderer.java 3-ring wave on main panel(s) & NEI glass docks
        if (themeWave.active && (it.role === "mp-shell" || it.role === "mp-nei" || it.role === "ios-pane" || it.role === "b3d")) {
          const ox = themeWave.originCssX * dpr;
          const oy = (vh - themeWave.originCssY) * dpr;
          const inv = 1.0 - clamp(waveLinear, 0, 1);
          const expansion = 1.0 - inv * inv * inv * inv * inv; // easeOutQuint
          const maxR = Math.max(
            Math.hypot(ox - it.xPx, oy - it.yPx),
            Math.hypot(ox - (it.xPx + it.wPx), oy - it.yPx),
            Math.hypot(ox - it.xPx, oy - (it.yPx + it.hPx)),
            Math.hypot(ox - (it.xPx + it.wPx), oy - (it.yPx + it.hPx))
          );
          const waveR = maxR * (0.025 + expansion * 1.06);
          const soft = clamp(maxR * (0.055 + inv * 0.018), 10 * dpr, 34 * dpr);
          gl.uniform4f(u.uWaveOrigin, ox, oy, waveR, soft);
          gl.uniform4f(u.uWaveColor, themeWave.accentRgb[0], themeWave.accentRgb[1], themeWave.accentRgb[2], waveEnv * it.opacity);
        } else {
          gl.uniform4f(u.uWaveOrigin, 0, 0, 0, 1);
          gl.uniform4f(u.uWaveColor, 0, 0, 0, 0);
        }

        gl.drawArrays(gl.TRIANGLE_STRIP, 0, 4);
      } else if (config.engine === "iosmusic") {
        const p = programs.iosmusic;
        const u = p.uniforms;
        const ds = iosDown || runIosDownsample(source.framebuffer, source.texture, config.iosBlurLevel);
        gl.activeTexture(gl.TEXTURE0);
        gl.bindTexture(gl.TEXTURE_2D, ds.tex);
        gl.activeTexture(gl.TEXTURE1);
        gl.bindTexture(gl.TEXTURE_2D, source.texture);

        useProg(p, widthPx, heightPx, [qx, qy, qw, qh]);
        gl.uniform1i(u.Sampler0, 0);
        gl.uniform1i(u.Sampler1, 1);
        gl.uniform4f(u.uBox, it.xPx, it.yPx, it.wPx, it.hPx);
        gl.uniform4f(u.uClip, 0, 0, widthPx, heightPx);
        gl.uniform1f(u.uRadius, it.radiusPx);
        gl.uniform1f(u.uScale, dpr);
        gl.uniform2f(u.uBlurTexel, ds.texelX, ds.texelY);

        // Exact Glass.java lines 232-235: baseAlpha = (1 - transparency/100), rgb(9,11,17)
        let baseAlpha = clamp(1.0 - config.iosTransparency / 100.0, 0.04, 0.92);
        if (it.isSheet) baseAlpha = Math.min(0.74, baseAlpha + 0.32);
        else if (it.isCard) baseAlpha *= 0.55;
        gl.uniform4f(u.uTint, 9.0 / 255.0, 11.0 / 255.0, 17.0 / 255.0, baseAlpha);
        gl.uniform1f(u.uOpacity, it.opacity);
        gl.uniform1f(u.uFrostOnly, config.iosFrostOnly ? 1.0 : 0.0);
        // Exact Glass.java line 257 (72/255) vs HudLayer.java line 113 (55/255)
        gl.uniform1f(u.uBorderAlpha, it.isIsland ? (55.0 / 255.0) : (72.0 / 255.0));

        gl.drawArrays(gl.TRIANGLE_STRIP, 0, 4);
      }

      const tmp = source;
      source = dest;
      dest = tmp;
    }

    // 5. Dedicated Verbatim MuoniumPlayer GlassEdgeBatch.SKSL Smooth-Union Fusion Pass!
    if (fusionGroups.length > 0) {
      const p = programs.mpFusion;
      const u = p.uniforms;
      const rectsBuf = new Float32Array(24 * 4);
      const shapesBuf = new Float32Array(24 * 4);
      const miscBuf = new Float32Array(24 * 4);

      for (let g = 0; g < fusionGroups.length; g++) {
        const fg = fusionGroups[g];
        const margin = fg.kPx + 32 * dpr;
        const qx = Math.max(0, Math.floor(fg.bounds[0] - margin));
        const qy = Math.max(0, Math.floor(fg.bounds[1] - margin));
        const qr = Math.min(widthPx, Math.ceil(fg.bounds[2] + margin));
        const qt = Math.min(heightPx, Math.ceil(fg.bounds[3] + margin));
        const qw = qr - qx;
        const qh = qt - qy;
        if (qw <= 0 || qh <= 0) continue;

        copyFbo(source, dest);
        gl.bindFramebuffer(gl.FRAMEBUFFER, dest.framebuffer);
        gl.viewport(0, 0, widthPx, heightPx);

        gl.activeTexture(gl.TEXTURE0);
        gl.bindTexture(gl.TEXTURE_2D, source.texture);
        gl.activeTexture(gl.TEXTURE1);
        gl.bindTexture(gl.TEXTURE_2D, mpBlurTex);

        rectsBuf.fill(0);
        shapesBuf.fill(0);
        miscBuf.fill(0);
        const n = fg.boxes.length;
        const blurMix = config.mpBlurSigma <= 0.04 ? 0.0 : clamp(config.mpBlurSigma / 3.2, 0.14, 1.0);
        const strength = clamp(config.mpEdgeGlow, 0, 1);

        for (let i = 0; i < n; i++) {
          const b = fg.boxes[i];
          const at = i * 4;
          rectsBuf[at] = b.x;
          rectsBuf[at + 1] = b.y;
          rectsBuf[at + 2] = b.w;
          rectsBuf[at + 3] = b.h;
          shapesBuf[at] = b.rad;
          shapesBuf[at + 1] = b.thick;
          shapesBuf[at + 2] = config.ior;
          shapesBuf[at + 3] = strength;
          miscBuf[at] = config.dispersion;
          miscBuf[at + 1] = mpPhase;
          miscBuf[at + 2] = 0.34 * clamp(config.mpEdgeGlow, 0, 1.5);
          miscBuf[at + 3] = 0.90;
        }

        useProg(p, widthPx, heightPx, [qx, qy, qw, qh]);
        gl.uniform1i(u.uScene, 0);
        gl.uniform1i(u.uBlurred, 1);
        gl.uniform1f(u.uScale, dpr);
        gl.uniform4f(u.uCount, n, fg.kPx, blurMix, fg.alpha);
        gl.uniform4fv(u.uRects, rectsBuf);
        gl.uniform4fv(u.uShapes, shapesBuf);
        gl.uniform4fv(u.uMisc, miscBuf);

        gl.drawArrays(gl.TRIANGLE_STRIP, 0, 4);

        const tmp = source;
        source = dest;
        dest = tmp;
      }
    }

    // 6. Blit final composite to transparent overlay canvas
    gl.bindFramebuffer(gl.FRAMEBUFFER, null);
    gl.viewport(0, 0, widthPx, heightPx);
    gl.clearColor(0, 0, 0, 0);
    gl.clear(gl.COLOR_BUFFER_BIT);
    gl.activeTexture(gl.TEXTURE0);
    gl.bindTexture(gl.TEXTURE_2D, source.texture);
    useProg(programs.copy, widthPx, heightPx, [0, 0, widthPx, heightPx]);
    gl.uniform1i(programs.copy.uniforms.uScene, 0);
    gl.drawArrays(gl.TRIANGLE_STRIP, 0, 4);
  }

  return {
    init,
    renderFrame,
    setConfig,
    getConfig,
    triggerThemeWave,
    mpRootFactor,
    mpInteriorFactor,
    BounceSpring,
    MorphChannel,
    isActive: () => active,
    isWebGL2: () => isGL2
  };
})();
