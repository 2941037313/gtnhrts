// Generate SVG geometry from data. No screenshot, DOM snapshot or external resources.
const colors = {
  searching: '#1d4ed8', gather: '#7037ad', err: '#b42318', warn: '#ad5206', accent: '#215bc1', ok: '#067647', muted: '#52657e',
};
const family = '"Microsoft YaHei", "Noto Sans CJK SC", sans-serif';
const clean = s => String(s ?? '').replace(/§[0-9a-fk-or]/gi, '').replace(/[\x00-\x1f\ufffe\uffff]/g, ' ');
const escapeXml = s => clean(s).replaceAll('&', '&amp;').replaceAll('<', '&lt;').replaceAll('>', '&gt;').replaceAll('"', '&quot;');

function pieceInfo(t) {
  return [
    (t.planned ? '制造' : '库存') + ' #' + t.ordinal + ' ' + t.name,
    t.material === 'Flint' ? '燧石' : t.material, t.grade >= 0 ? '等级 ' + t.grade : '',
    t.maximum > 0 ? '预计使用前耐久 ' + t.durability + '/' + t.maximum : '',
    t.perCraft > 0 ? '单次预算 ' + t.perCraft : '',
    t.charge >= 0 ? '电量 ' + t.charge : '',
    t.reusable ? '本步复用' : '安全次数 ' + t.before + ' → ' + t.after + '（使用 ' + t.spent + '）',
  ].filter(Boolean).join(' · ');
}

function detailLines(row) {
  const n = row.node, t = n.tool;
  if (t) return [
    '本步 ' + t.requested + ' 次 · 缺 ' + t.shortage + ' 次 · 制造 ' + t.made + ' 件',
    t.reason, ...t.pieces.map(pieceInfo),
  ].filter(Boolean);
  const counts = [
    n.stock ? '库存 ' + n.stock : '', n.earlier ? '前序 ' + n.earlier : '',
    n.crafted ? '产出 ' + n.crafted : '', n.batches ? n.batches + ' 批' : '',
  ].filter(Boolean).join(' · ');
  return [...new Set([counts, row.status, n.truncated ? '部分依赖未展开' : ''].filter(Boolean))];
}

// Text stays selectable in the exported file. Measure only to decide where to wrap.
function wrap(ctx, value, size, bold, width) {
  ctx.font = (bold ? 'bold ' : '') + size + 'px ' + family;
  const lines = [];
  let line = '';
  for (const ch of clean(value)) {
    if (line && ctx.measureText(line + ch).width > width - 8) {
      lines.push(line);
      line = '';
    }
    line += ch;
  }
  if (line) lines.push(line);
  return lines;
}

const cardWidth = 316, gap = 22, margin = 32;
function layout(rows, title) {
  const ctx = document.createElement('canvas').getContext('2d');
  const levels = [], stack = [];
  let cursor = margin;
  for (const row of rows) {
    const d = row.depth, n = row.node;
    row.name = wrap(ctx, row.title + (n._place ? '' : ' ×' + n.required + (n.item?.fluid ? ' mB' : '')), 16, true, 208);
    row.lines = detailLines(row).flatMap(line => wrap(ctx, line, 13, false, cardWidth - 36));
    row.statusY = Math.max(70, 34 + 22 * row.name.length);
    row.height = row.statusY + 22 + 19 * row.lines.length;
    levels[d] = Math.max(levels[d] || 0, row.height);
    row.children = [];
    if (d) stack[d - 1].children.push(row);
    stack[d] = row;
  }
  // A parent sits between its first and last child. Each leaf gets its own column.
  function position(r) {
    r.children.forEach(position);
    if (r.children.length) r.x = (r.children[0].x + r.children[r.children.length - 1].x) / 2;
    else { r.x = cursor; cursor += cardWidth + gap; }
  }
  position(rows[0]);
  const width = Math.max(720, cursor - gap + margin);
  const header = wrap(ctx, title, 23, true, width - margin * 2);
  const shift = (width - (cursor - gap + margin)) / 2;
  let top = 80 + header.length * 31;
  const ys = levels.map(h => { const y = top; top += h + 52; return y; });
  for (const r of rows) { r.x += shift; r.y = ys[r.depth]; }
  return { width, height:top - 52 + margin, header };
}

function label(x,y,value,size,fill,bold=false,anchor='start') {
  return '<text x="'+x+'" y="'+y+'" font-size="'+size+'" fill="'+fill+'" font-weight="'+(bold ? 700 : 400)+'" text-anchor="'+anchor+'">'+escapeXml(value)+'</text>';
}

const placement = '<g transform="translate(273 17)" fill="none" stroke="#38506b" stroke-width="1.7" stroke-linejoin="round" stroke-linecap="round"><path d="M12 1v5m-3-3 3 3 3-3"/><path fill="#d4e5f5" d="m12 8 6 3v6l-6 3-6-3v-6z"/><path d="m6 11 6 3 6-3m-6 3v6M3 19v3h18v-3"/></g>';

function card(row, icons) {
  const [state,tone] = row.chip, n = row.node;
  const color = colors[tone] || colors.muted;
  const fill = n.ghost ? '#fffaed' : n._place ? '#eef4fb' : '#fff';
  function icon(key,x,y,size,fallback) {
    const id = icons.get(key);
    return id ? '<use xlink:href="#'+id+'" transform="translate('+x+' '+y+') scale('+(size/64)+')"/>'
      : label(x+size/2,y+size/2+5,Array.from(fallback)[0] || '?',15,color,true,'middle');
  }
  const statusY = row.statusY;
  return [
    '<g transform="translate('+row.x+' '+row.y+')">',
    '<rect width="'+cardWidth+'" height="'+row.height+'" rx="11" fill="'+fill+'" stroke="#ccd7e6"/>',
    '<path d="M3 12V'+(row.height-12)+'" stroke="'+color+'" stroke-width="5" stroke-linecap="round"/>',
    icon(n.item?.key,15,14,36,row.title),
    n._place && !n._reuse ? placement : row.machineKey ? icon(row.machineKey,272,15,26,'机') : '',
    ...row.name.map((line,i) => label(60,30+i*22,line,16,'#162641',true)),
    label(18,statusY,state || '工序',13,color,true),
    ...row.lines.map((line,i) => label(18,statusY+22+i*19,line,13,'#40536c')),
    '</g>',
  ].join('');
}

function links(row) {
  const x = row.x + cardWidth/2, y = row.y + row.height;
  return row.children.map(child => {
    const end = child.x + cardWidth/2, fork = child.y - 26;
    return '<path d="M'+x+' '+y+'V'+fork+'H'+end+'V'+child.y+'"/>';
  }).join('');
}

export async function downloadTreeSvg(rows,title) {
  const {width,height,header} = layout(rows,title);
  const keys = new Set(rows.flatMap(r => [r.node.item?.key, r.machineKey]).filter(Boolean));
  const icons = new Map(), defs = [];
  await Promise.all([...keys].map(async (key,i) => {
    const url = await window.GtnhIcons?.load(key);
    if (!/^data:image\/png;base64,[0-9a-z+/=]+$/i.test(url || '')) return;
    icons.set(key,'i'+i);
    defs.push('<image id="i'+i+'" width="64" height="64" xlink:href="'+url+'"/>');
  }));
  const partial = rows.some(r => r.node.progress || r.node.truncated || r.node.unverified);
  const summary = ['MES 合成树', rows.length+' 个节点', partial ? '含未展开或待核实的分支' : '', new Date().toLocaleString()].filter(Boolean).join('   ·   ');
  const parts = [
    '<?xml version="1.0" encoding="UTF-8"?>',
    '<svg xmlns="http://www.w3.org/2000/svg" xmlns:xlink="http://www.w3.org/1999/xlink" width="'+width+'" height="'+height+'" viewBox="0 0 '+width+' '+height+'" font-family="'+escapeXml(family)+'">',
    '<title>'+escapeXml(title)+'</title><defs>', ...defs, '</defs>',
    '<rect width="100%" height="100%" fill="#f5f8fc"/>',
    ...header.map((line,i) => label(margin,42+i*31,line,23,'#132541',true)),
    label(margin,42+header.length*31,summary,14,'#52657e'),
    '<g fill="none" stroke="#93a8c4" stroke-width="2" stroke-linejoin="round">',
    ...rows.map(links), '</g>', ...rows.map(row => card(row,icons)), '</svg>',
  ];
  const url = URL.createObjectURL(new Blob(parts,{type:'image/svg+xml;charset=utf-8'}));
  const a = document.createElement('a');
  a.href = url;
  a.download = Array.from(clean(title).replace(/[<>:"/\\|?*]/g, '_')).slice(0,110).join('') + '.svg';
  document.body.append(a);
  try { a.click(); } finally {
    a.remove();
    setTimeout(() => URL.revokeObjectURL(url),60000);
  }
  return keys.size - icons.size;
}
