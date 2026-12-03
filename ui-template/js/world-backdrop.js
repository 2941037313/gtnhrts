window.GTNH_UI = window.GTNH_UI || {};

/**
 * High-Contrast Animated 3D GTNH World Backdrop
 * Renders crisp industrial GTNH factory blocks, EBF coils, fluid conduits, holographic build grid,
 * and glowing highlights so real Liquid Glass refraction, RGB dispersion, and BLOOM_SKSL are immediately legible.
 */
window.GTNH_UI.WorldBackdrop = (function () {
  let canvas = null;
  let ctx = null;
  let rafId = 0;
  let t = 0;
  let currentScene = "mc_daylight";

  const SCENES = {
    mc_daylight: { name: "Minecraft 1.7.10 · 晴日 GTNH 基地", skyTop: "#6FA3F2", skyMid: "#99C4F8", skyBot: "#C6E1FC", grid: "rgba(40,70,40,0.18)", glowA: "#FF9F38", glowB: "#38D6FF", glowC: "#34D399" },
    factory:     { name: "GTNH 工业基地 · 夜晚",            skyTop: "#07101F", skyMid: "#13294B", skyBot: "#1F2336", grid: "rgba(92,196,255,0.22)", glowA: "#FF9F38", glowB: "#38D6FF", glowC: "#A855F7" },
    cleanroom:   { name: "超净间实验室 · 白昼",              skyTop: "#DCEBFA", skyMid: "#EAF3FC", skyBot: "#C5DDF5", grid: "rgba(30,64,120,0.16)",  glowA: "#0EA5E9", glowB: "#22C55E", glowC: "#F59E0B" },
    plains:      { name: "GTNH 主世界 · 晴日",              skyTop: "#2A7AE2", skyMid: "#72C0FA", skyBot: "#B4E6BA", grid: "rgba(255,255,255,0.24)", glowA: "#FDE047", glowB: "#34D399", glowC: "#38BDF8" },
    nether:      { name: "下界岩浆基地 · 炽热",              skyTop: "#1C070B", skyMid: "#4C1214", skyBot: "#852810", grid: "rgba(255,140,60,0.24)", glowA: "#FF6B1A", glowB: "#FACC15", glowC: "#F43F5E" }
  };

  const blocks = [];
  for (let i = 0; i < 24; i++) {
    blocks.push({
      gx: (i % 6) - 2.5,
      gz: Math.floor(i / 6) * 1.45 + 1.2,
      h: 0.7 + ((i * 37) % 10) * 0.22,
      hue: ["#38BDF8", "#F59E0B", "#A855F7", "#22C55E", "#F43F5E", "#EAB308"][i % 6],
      coil: i % 4 === 1
    });
  }

  function resize() {
    if (!canvas) return;
    const dpr = Math.min(window.devicePixelRatio || 1, 1.5);
    canvas.width = Math.max(1, Math.floor(window.innerWidth * dpr));
    canvas.height = Math.max(1, Math.floor(window.innerHeight * dpr));
  }

  function drawMcDaylightScene(w, h) {
    const horizonY = h * 0.34;
    // 1. Authentic Minecraft 1.7.10 daylight sky
    const sky = ctx.createLinearGradient(0, 0, 0, horizonY);
    sky.addColorStop(0, "#689DF2");
    sky.addColorStop(0.65, "#8EBCF9");
    sky.addColorStop(1, "#BDD9FC");
    ctx.fillStyle = sky;
    ctx.fillRect(0, 0, w, horizonY + 2);

    // Blocky drifting Minecraft clouds
    ctx.fillStyle = "rgba(255,255,255,0.82)";
    const cloudDrift = (t * 8) % (w + 320);
    for (let i = 0; i < 6; i++) {
      const cx = ((i * w * 0.23 + cloudDrift) % (w + 320)) - 160;
      const cy = h * (0.06 + (i % 3) * 0.065);
      const cw = w * (0.09 + (i % 3) * 0.035);
      const ch = h * 0.028;
      ctx.fillRect(cx, cy, cw, ch);
      ctx.fillStyle = "rgba(210,226,248,0.65)";
      ctx.fillRect(cx, cy + ch * 0.72, cw, ch * 0.28);
      ctx.fillStyle = "rgba(255,255,255,0.82)";
    }

    // 2. Textured Minecraft grass plain (horizon -> bottom)
    const grass = ctx.createLinearGradient(0, horizonY, 0, h);
    grass.addColorStop(0, "#4F7A2E");
    grass.addColorStop(0.45, "#4A722A");
    grass.addColorStop(1, "#3B5C22");
    ctx.fillStyle = grass;
    ctx.fillRect(0, horizonY, w, h - horizonY);

    // Subtle voxel grass tiles
    const cx = w * 0.5 + Math.sin(t * 0.16) * w * 0.012;
    ctx.strokeStyle = "rgba(24,42,16,0.22)";
    ctx.lineWidth = Math.max(1, w / 1280);
    for (let i = -18; i <= 18; i++) {
      ctx.beginPath();
      ctx.moveTo(cx + i * (w * 0.022), horizonY);
      ctx.lineTo(cx + i * (w * 0.145), h);
      ctx.stroke();
    }
    for (let r = 1; r <= 14; r++) {
      const y = horizonY + Math.pow(r / 14, 1.9) * (h - horizonY);
      ctx.beginPath();
      ctx.moveTo(0, y);
      ctx.lineTo(w, y);
      ctx.stroke();
    }

    // 3. Stone / Cobblestone GTNH industrial pad in center foreground
    ctx.save();
    ctx.beginPath();
    ctx.moveTo(cx - w * 0.24, horizonY + (h - horizonY) * 0.14);
    ctx.lineTo(cx + w * 0.24, horizonY + (h - horizonY) * 0.14);
    ctx.lineTo(cx + w * 0.44, h);
    ctx.lineTo(cx - w * 0.44, h);
    ctx.closePath();
    const padGrad = ctx.createLinearGradient(0, horizonY + (h - horizonY) * 0.14, 0, h);
    padGrad.addColorStop(0, "#8E9399");
    padGrad.addColorStop(0.55, "#787D84");
    padGrad.addColorStop(1, "#62676E");
    ctx.fillStyle = padGrad;
    ctx.fill();
    ctx.strokeStyle = "rgba(42,46,52,0.42)";
    ctx.lineWidth = 2;
    ctx.stroke();
    // Cobblestone tile lines inside pad
    ctx.clip();
    ctx.strokeStyle = "rgba(38,42,48,0.24)";
    ctx.lineWidth = 1;
    for (let i = -10; i <= 10; i++) {
      ctx.beginPath();
      ctx.moveTo(cx + i * (w * 0.032), horizonY);
      ctx.lineTo(cx + i * (w * 0.092), h);
      ctx.stroke();
    }
    for (let r = 1; r <= 12; r++) {
      const y = horizonY + (h - horizonY) * (0.14 + Math.pow(r / 12, 1.55) * 0.86);
      ctx.beginPath();
      ctx.moveTo(0, y);
      ctx.lineTo(w, y);
      ctx.stroke();
    }
    ctx.restore();

    // Helper: isometric voxel block with sharp crisp edges (showcases real water-drop lens bending!)
    const drawVoxelBlock = (bx, by, bw, bh, topCol, frontCol, sideCol, detailFn) => {
      const skew = bh * 0.26;
      // Ground shadow
      ctx.fillStyle = "rgba(0,0,0,0.26)";
      ctx.fillRect(bx - bw * 0.52, by - bh * 0.06, bw * 1.12, bh * 0.14);
      // Top face
      ctx.fillStyle = topCol;
      ctx.beginPath();
      ctx.moveTo(bx - bw * 0.5, by - bh);
      ctx.lineTo(bx - bw * 0.36, by - bh - skew);
      ctx.lineTo(bx + bw * 0.64, by - bh - skew);
      ctx.lineTo(bx + bw * 0.5, by - bh);
      ctx.closePath();
      ctx.fill();
      ctx.strokeStyle = "rgba(20,18,14,0.65)";
      ctx.lineWidth = 1.5;
      ctx.stroke();
      // Right side face
      ctx.fillStyle = sideCol;
      ctx.beginPath();
      ctx.moveTo(bx + bw * 0.5, by - bh);
      ctx.lineTo(bx + bw * 0.64, by - bh - skew);
      ctx.lineTo(bx + bw * 0.64, by - skew);
      ctx.lineTo(bx + bw * 0.5, by);
      ctx.closePath();
      ctx.fill();
      ctx.stroke();
      // Front face
      ctx.fillStyle = frontCol;
      ctx.fillRect(bx - bw * 0.5, by - bh, bw, bh);
      ctx.strokeRect(bx - bw * 0.5, by - bh, bw, bh);
      if (detailFn) detailFn(bx - bw * 0.5, by - bh, bw, bh);
    };

    // 4. GregTech EBF Multiblock (left-back) with glowing Kanthal coils
    const ebfX = cx - w * 0.24, ebfY = h * 0.56, ebfW = w * 0.105, ebfH = h * 0.27;
    drawVoxelBlock(ebfX, ebfY, ebfW, ebfH, "#4A586B", "#313B49", "#232B36", (x, y, bw, bh) => {
      const glow = 0.72 + 0.28 * Math.sin(t * 2.2);
      ctx.fillStyle = `rgba(255, 148, 38, ${glow})`;
      ctx.fillRect(x + bw * 0.08, y + bh * 0.24, bw * 0.84, bh * 0.18);
      ctx.fillRect(x + bw * 0.08, y + bh * 0.50, bw * 0.84, bh * 0.18);
      ctx.fillStyle = "#111827";
      ctx.fillRect(x + bw * 0.28, y + bh * 0.74, bw * 0.44, bh * 0.20);
      ctx.fillStyle = "#38BDF8";
      ctx.fillRect(x + bw * 0.34, y + bh * 0.79, bw * 0.32, bh * 0.08);
    });

    // 5. AE2 ME Controller + Molecular Assemblers (right-back)
    const aeX = cx + w * 0.25, aeY = h * 0.55, aeW = w * 0.095, aeH = h * 0.24;
    drawVoxelBlock(aeX, aeY, aeW, aeH, "#3B315E", "#241E3D", "#18132B", (x, y, bw, bh) => {
      const pulse = 0.65 + 0.35 * Math.sin(t * 2.8 + 1.2);
      ctx.fillStyle = `rgba(125, 211, 252, ${pulse})`;
      ctx.fillRect(x + bw * 0.16, y + bh * 0.14, bw * 0.68, bh * 0.12);
      ctx.fillStyle = `rgba(192, 132, 252, ${pulse})`;
      ctx.fillRect(x + bw * 0.16, y + bh * 0.38, bw * 0.68, bh * 0.12);
      ctx.fillStyle = `rgba(52, 211, 153, ${pulse})`;
      ctx.fillRect(x + bw * 0.16, y + bh * 0.62, bw * 0.68, bh * 0.12);
    });

    // 6. Center foreground: Crafting Table + Wooden Chest + GT Machine / Furnace (exact MC silhouette!)
    drawVoxelBlock(cx - w * 0.13, h * 0.57, w * 0.09, h * 0.14, "#B8844A", "#9B6A37", "#7A5228", (x, y, bw, bh) => {
      ctx.fillStyle = "#3D2A14";
      ctx.fillRect(x + bw * 0.14, y + bh * 0.20, bw * 0.16, bh * 0.42);
      ctx.fillRect(x + bw * 0.44, y + bh * 0.24, bw * 0.38, bh * 0.14);
      ctx.fillStyle = "#CBD5E1";
      ctx.fillRect(x + bw * 0.58, y + bh * 0.46, bw * 0.22, bh * 0.34);
    });
    drawVoxelBlock(cx, h * 0.67, w * 0.105, h * 0.165, "#B67D2C", "#9C6821", "#784D15", (x, y, bw, bh) => {
      ctx.fillStyle = "#291A09";
      ctx.fillRect(x, y + bh * 0.26, bw, bh * 0.07);
      ctx.fillStyle = "#E2E8F0";
      ctx.fillRect(x + bw * 0.43, y + bh * 0.20, bw * 0.14, bh * 0.22);
    });
    drawVoxelBlock(cx + w * 0.135, h * 0.57, w * 0.09, h * 0.14, "#94A3B8", "#6B7280", "#4B5563", (x, y, bw, bh) => {
      ctx.fillStyle = "#1E293B";
      ctx.fillRect(x + bw * 0.15, y + bh * 0.18, bw * 0.70, bh * 0.28);
      ctx.fillRect(x + bw * 0.20, y + bh * 0.58, bw * 0.60, bh * 0.28);
      ctx.fillStyle = "#F59E0B";
      ctx.fillRect(x + bw * 0.26, y + bh * 0.64, bw * 0.48, bh * 0.14);
    });
  }

  function drawScene() {
    if (!ctx || !canvas) return;
    const w = canvas.width;
    const h = canvas.height;
    if (currentScene === "mc_daylight") {
      drawMcDaylightScene(w, h);
      return;
    }
    const sc = SCENES[currentScene] || SCENES.factory;

    // Sky gradient
    const sky = ctx.createLinearGradient(0, 0, 0, h);
    sky.addColorStop(0, sc.skyTop);
    sky.addColorStop(0.55, sc.skyMid);
    sky.addColorStop(1, sc.skyBot);
    ctx.fillStyle = sky;
    ctx.fillRect(0, 0, w, h);

    // High-luminance light orbs (triggers MuoniumPlayer BLOOM_SKSL threshold 0.55 & iOSMusic chromatic rim!)
    const drawOrb = (cx, cy, rad, col, alpha) => {
      const g = ctx.createRadialGradient(cx, cy, 0, cx, cy, rad);
      g.addColorStop(0, col);
      g.addColorStop(0.42, col + "88");
      g.addColorStop(1, "rgba(0,0,0,0)");
      ctx.save();
      ctx.globalAlpha = alpha;
      ctx.fillStyle = g;
      ctx.fillRect(cx - rad, cy - rad, rad * 2, rad * 2);
      ctx.restore();
    };
    const drift = Math.sin(t * 0.35);
    drawOrb(w * (0.20 + drift * 0.04), h * 0.26, w * 0.30, sc.glowA, 0.72);
    drawOrb(w * (0.78 - drift * 0.05), h * 0.32, w * 0.32, sc.glowB, 0.68);
    drawOrb(w * 0.50, h * (0.76 + Math.cos(t * 0.28) * 0.03), w * 0.28, sc.glowC, 0.55);

    // Perspective GTNH factory floor grid
    const horizonY = h * 0.43;
    const cx = w * 0.5 + Math.sin(t * 0.22) * w * 0.025;
    ctx.strokeStyle = sc.grid;
    ctx.lineWidth = Math.max(1, w / 1100);
    for (let i = -14; i <= 14; i++) {
      ctx.beginPath();
      ctx.moveTo(cx + i * (w * 0.024), horizonY);
      ctx.lineTo(cx + i * (w * 0.165), h);
      ctx.stroke();
    }
    for (let r = 1; r <= 12; r++) {
      const p = Math.pow(r / 12, 1.85);
      const y = horizonY + p * (h - horizonY);
      ctx.beginPath();
      ctx.moveTo(0, y);
      ctx.lineTo(w, y);
      ctx.stroke();
    }

    // Crisp 3D machine silhouettes & glowing EBF coils (sharp edges reveal real Snell & RGB dispersion!)
    for (let i = 0; i < blocks.length; i++) {
      const b = blocks[i];
      const depth = b.gz + Math.sin(t * 0.18 + i * 0.3) * 0.08;
      const persp = 1.0 / (depth * 0.42);
      const bx = cx + b.gx * w * 0.125 * persp;
      const by = horizonY + (h - horizonY) * Math.min(0.95, 0.14 * persp * 1.45);
      const bw = w * 0.048 * persp;
      const bh = h * 0.082 * b.h * persp;

      // Shadow
      ctx.fillStyle = "rgba(0,0,0,0.22)";
      ctx.fillRect(bx - bw * 0.45, by - bh * 0.06, bw * 1.05, bh * 0.16);

      // Machine casing body
      const bodyGrad = ctx.createLinearGradient(bx - bw * 0.5, by - bh, bx + bw * 0.5, by);
      bodyGrad.addColorStop(0, currentScene === "cleanroom" ? "#F8FAFC" : "#22344D");
      bodyGrad.addColorStop(1, currentScene === "cleanroom" ? "#B8CBE0" : "#0E1726");
      ctx.fillStyle = bodyGrad;
      ctx.fillRect(bx - bw * 0.5, by - bh, bw, bh);

      // Crisp metallic outline
      ctx.strokeStyle = b.hue + "CC";
      ctx.lineWidth = Math.max(1.2, persp * 1.4);
      ctx.strokeRect(bx - bw * 0.5, by - bh, bw, bh);

      // Glowing coil / machine LED strips
      if (b.coil) {
        const pulse = 0.65 + 0.35 * Math.sin(t * 2.4 + i);
        ctx.fillStyle = sc.glowA;
        ctx.globalAlpha = pulse;
        ctx.fillRect(bx - bw * 0.42, by - bh * 0.72, bw * 0.84, bh * 0.14);
        ctx.fillRect(bx - bw * 0.42, by - bh * 0.40, bw * 0.84, bh * 0.14);
        ctx.globalAlpha = 1;
      } else {
        ctx.fillStyle = b.hue;
        ctx.fillRect(bx - bw * 0.30, by - bh * 0.76, bw * 0.60, bh * 0.16);
      }
    }

    // Floating holographic cable lines (strong horizontal/diagonal contrast behind glass!)
    ctx.save();
    ctx.strokeStyle = sc.glowB + "99";
    ctx.lineWidth = Math.max(2, w / 640);
    ctx.beginPath();
    ctx.moveTo(0, h * 0.24 + Math.sin(t * 0.6) * 14);
    ctx.bezierCurveTo(w * 0.32, h * 0.14, w * 0.68, h * 0.36, w, h * 0.22 - Math.cos(t * 0.5) * 16);
    ctx.stroke();

    ctx.strokeStyle = sc.glowA + "88";
    ctx.beginPath();
    ctx.moveTo(0, h * 0.66 - Math.cos(t * 0.45) * 12);
    ctx.bezierCurveTo(w * 0.35, h * 0.54, w * 0.65, h * 0.76, w, h * 0.60 + Math.sin(t * 0.55) * 14);
    ctx.stroke();
    ctx.restore();
  }

  function loop() {
    t += 0.016;
    drawScene();
    if (window.GTNH_UI.GlassEngine && window.GTNH_UI.GlassEngine.isActive()) {
      window.GTNH_UI.GlassEngine.renderFrame(canvas);
    }
    rafId = requestAnimationFrame(loop);
  }

  function init(canvasEl) {
    canvas = canvasEl;
    if (!canvas) return;
    ctx = canvas.getContext("2d");
    resize();
    window.addEventListener("resize", resize);
    if (!rafId) loop();
  }

  function setScene(key) {
    if (SCENES[key]) currentScene = key;
    return SCENES[currentScene];
  }

  function getScene() {
    return currentScene;
  }

  return { init, setScene, getScene, SCENES };
})();
