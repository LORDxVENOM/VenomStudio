#!/usr/bin/env node
/*
 * VenomStudio Wifey asset generator.
 * Draws three original chibi companion characters and writes AnimaEngine-style
 * animation packs (spritesheet + pack.json + preview) to assets/wifey/<id>/.
 *
 * Pure Node (zlib only) so it runs offline on device. No third-party art.
 *
 *   node tools/wifey/make_wifey_assets.js [outputDir]
 *
 * Set WIFEY_DUMP_FRAMES=/path to also dump 128px PNG frames for encoder tests.
 */
'use strict';
const fs = require('fs');
const path = require('path');
const zlib = require('zlib');

// ---------------------------------------------------------------- PNG writer
const CRC_TABLE = (() => {
  const t = new Uint32Array(256);
  for (let n = 0; n < 256; n++) {
    let c = n;
    for (let k = 0; k < 8; k++) c = (c & 1) ? (0xedb88320 ^ (c >>> 1)) : (c >>> 1);
    t[n] = c >>> 0;
  }
  return t;
})();
function crc32(buf) {
  let c = 0xffffffff;
  for (let i = 0; i < buf.length; i++) c = CRC_TABLE[(c ^ buf[i]) & 0xff] ^ (c >>> 8);
  return (c ^ 0xffffffff) >>> 0;
}
function chunk(type, data) {
  const len = Buffer.alloc(4); len.writeUInt32BE(data.length, 0);
  const td = Buffer.concat([Buffer.from(type, 'ascii'), data]);
  const crc = Buffer.alloc(4); crc.writeUInt32BE(crc32(td), 0);
  return Buffer.concat([len, td, crc]);
}
function writePng(file, width, height, rgba) {
  const stride = width * 4;
  const raw = Buffer.alloc((stride + 1) * height);
  for (let y = 0; y < height; y++) {
    raw[y * (stride + 1)] = 0;
    rgba.copy ? rgba.copy(raw, y * (stride + 1) + 1, y * stride, (y + 1) * stride)
              : raw.set(rgba.subarray(y * stride, (y + 1) * stride), y * (stride + 1) + 1);
  }
  const ihdr = Buffer.alloc(13);
  ihdr.writeUInt32BE(width, 0); ihdr.writeUInt32BE(height, 4);
  ihdr[8] = 8; ihdr[9] = 6; ihdr[10] = 0; ihdr[11] = 0; ihdr[12] = 0;
  const png = Buffer.concat([
    Buffer.from([137, 80, 78, 71, 13, 10, 26, 10]),
    chunk('IHDR', ihdr),
    chunk('IDAT', zlib.deflateSync(raw, { level: 9 })),
    chunk('IEND', Buffer.alloc(0))
  ]);
  fs.mkdirSync(path.dirname(file), { recursive: true });
  fs.writeFileSync(file, png);
}

// ---------------------------------------------------------------- color utils
function hex(c) {
  if (Array.isArray(c)) return c;
  c = c.replace('#', '');
  if (c.length === 3) c = c.split('').map(x => x + x).join('');
  return [parseInt(c.slice(0, 2), 16), parseInt(c.slice(2, 4), 16), parseInt(c.slice(4, 6), 16)];
}
function mix(a, b, t) {
  a = typeof a === 'string' ? hex(a) : a; b = typeof b === 'string' ? hex(b) : b;
  return [Math.round(a[0] + (b[0] - a[0]) * t), Math.round(a[1] + (b[1] - a[1]) * t), Math.round(a[2] + (b[2] - a[2]) * t)];
}
const light = (c, t) => mix(c, [255, 255, 255], t);
const dark = (c, t) => mix(c, [25, 14, 30], t);
const rgba = (c, a) => { c = typeof c === 'string' ? hex(c) : c; return [c[0], c[1], c[2], a == null ? 1 : a]; };
function grad(a, b, cx, cy, r) {
  a = hex(a); b = hex(b);
  return (x, y) => {
    let t = Math.hypot(x - cx, y - cy) / r;
    t = Math.max(0, Math.min(1, t));
    return mix(a, b, t);
  };
}

// ---------------------------------------------------------------- tiny vector rasterizer
class Canvas {
  constructor(outSize, logical, S) {
    this.out = outSize; this.logical = logical || 128; this.S = S || 3;
    this.W = outSize * this.S; this.H = this.W;
    this.k = this.W / this.logical;
    this.buf = new Float32Array(this.W * this.H * 4); // premultiplied RGBA
  }
  blendAt(ix, iy, col, alpha) {
    if (ix < 0 || iy < 0 || ix >= this.W || iy >= this.H) return;
    const a = alpha == null ? 1 : alpha;
    if (a <= 0) return;
    const i = (iy * this.W + ix) * 4;
    const ia = 1 - a;
    this.buf[i]     = (col[0] / 255) * a + this.buf[i] * ia;
    this.buf[i + 1] = (col[1] / 255) * a + this.buf[i + 1] * ia;
    this.buf[i + 2] = (col[2] / 255) * a + this.buf[i + 2] * ia;
    this.buf[i + 3] = a + this.buf[i + 3] * ia;
  }
  // iterate high-res pixels in logical bbox [x0..x1]x[y0..y1] with local modifier
  box(x0, y0, x1, y1, fn) {
    const k = this.k;
    let ix0 = Math.floor(x0 * k) - 1, ix1 = Math.ceil(x1 * k) + 1;
    let iy0 = Math.floor(y0 * k) - 1, iy1 = Math.ceil(y1 * k) + 1;
    if (ix0 < 0) ix0 = 0; if (iy0 < 0) iy0 = 0;
    if (ix1 > this.W) ix1 = this.W; if (iy1 > this.H) iy1 = this.H;
    for (let iy = iy0; iy < iy1; iy++) {
      const ly = (iy + 0.5) / k;
      for (let ix = ix0; ix < ix1; ix++) {
        const lx = (ix + 0.5) / k;
        fn(ix, iy, lx, ly);
      }
    }
  }
  ellipse(cx, cy, rx, ry, color, o) {
    o = o || {};
    const rot = o.rot || 0, cr = Math.cos(rot), sr = Math.sin(rot);
    const alpha = o.alpha == null ? 1 : o.alpha;
    const pad = (o.outline || 0) + 0.6;
    const maxR = Math.max(rx, ry) + pad;
    const flat = typeof color === 'string' || Array.isArray(color);
    const cArr = flat ? (typeof color === 'string' ? hex(color) : color) : null;
    this.box(cx - maxR, cy - maxR, cx + maxR, cy + maxR, (ix, iy, lx, ly) => {
      const dx = lx - cx, dy = ly - cy;
      const u = dx * cr + dy * sr, v = -dx * sr + dy * cr;
      const q = (u * u) / (rx * rx) + (v * v) / (ry * ry);
      if (o.outline && q <= Math.pow((Math.max(rx, ry) + o.outline) / Math.max(rx, ry), 2) * 1.02 + 0.04) {
        const ox = u / (rx + o.outline), oy = v / (ry + o.outline);
        if (ox * ox + oy * oy <= 1) this.blendAt(ix, iy, o.ocolor ? hex(o.ocolor) : hex('#3b2438'), 1);
      }
      if (q <= 1) {
        let col;
        if (flat) col = cArr; else col = color(lx, ly, Math.sqrt(q));
        if (col) this.blendAt(ix, iy, col, alpha);
      }
    });
  }
  rrect(cx, cy, w, h, r, color, o) {
    o = o || {};
    const rot = o.rot || 0, cr = Math.cos(rot), sr = Math.sin(rot);
    const alpha = o.alpha == null ? 1 : o.alpha;
    const pad = (o.outline || 0) + 0.6;
    const maxR = Math.hypot(w / 2, h / 2) + pad;
    const flat = typeof color === 'string' || Array.isArray(color);
    const cArr = flat ? (typeof color === 'string' ? hex(color) : color) : null;
    const halfW = w / 2, halfH = h / 2;
    const sdf = (u, v, grow) => {
      const r2 = Math.min(r + grow, Math.min(halfW + grow, halfH + grow));
      const qx = Math.abs(u) - (halfW + grow - r2), qy = Math.abs(v) - (halfH + grow - r2);
      return Math.hypot(Math.max(qx, 0), Math.max(qy, 0)) + Math.min(Math.max(qx, qy), 0) - r2;
    };
    this.box(cx - maxR, cy - maxR, cx + maxR, cy + maxR, (ix, iy, lx, ly) => {
      const dx = lx - cx, dy = ly - cy;
      const u = dx * cr + dy * sr, v = -dx * sr + dy * cr;
      if (o.outline && sdf(u, v, o.outline) <= 0) this.blendAt(ix, iy, o.ocolor ? hex(o.ocolor) : hex('#3b2438'), 1);
      if (sdf(u, v, 0) <= 0) {
        let col = flat ? cArr : color(lx, ly, 0);
        if (col) this.blendAt(ix, iy, col, alpha);
      }
    });
  }
  capsule(x1, y1, x2, y2, r1, r2, color, o) {
    o = o || {};
    if (r2 == null || typeof r2 !== 'number') { // capsule(x1,y1,x2,y2,r,color,o)
      o = color || {}; color = arguments[5]; r2 = r1; r1 = arguments[4];
      // handled by wrapper below instead
    }
    this._capsule(x1, y1, x2, y2, r1, r2, color, o);
  }
  _capsule(x1, y1, x2, y2, r1, r2, color, o) {
    o = o || {};
    const alpha = o.alpha == null ? 1 : o.alpha;
    const flat = typeof color === 'string' || Array.isArray(color);
    const cArr = flat ? (typeof color === 'string' ? hex(color) : color) : null;
    const outline = o.outline || 0;
    const minX = Math.min(x1, x2) - Math.max(r1, r2) - outline - 1;
    const maxX = Math.max(x1, x2) + Math.max(r1, r2) + outline + 1;
    const minY = Math.min(y1, y2) - Math.max(r1, r2) - outline - 1;
    const maxY = Math.max(y1, y2) + Math.max(r1, r2) + outline + 1;
    const dx = x2 - x1, dy = y2 - y1, len2 = dx * dx + dy * dy || 1e-6;
    this.box(minX, minY, maxX, maxY, (ix, iy, lx, ly) => {
      let t = ((lx - x1) * dx + (ly - y1) * dy) / len2;
      t = Math.max(0, Math.min(1, t));
      const px = x1 + dx * t, py = y1 + dy * t;
      const rr = r1 + (r2 - r1) * t;
      const d = Math.hypot(lx - px, ly - py);
      if (outline && d <= rr + outline) this.blendAt(ix, iy, o.ocolor ? hex(o.ocolor) : hex('#3b2438'), 1);
      if (d <= rr) {
        let col = flat ? cArr : color(lx, ly, d / Math.max(0.01, rr), t);
        if (col) this.blendAt(ix, iy, col, alpha);
      }
    });
  }
  poly(pts, color, o) {
    o = o || {};
    const alpha = o.alpha == null ? 1 : o.alpha;
    const flat = typeof color === 'string' || Array.isArray(color);
    const cArr = flat ? (typeof color === 'string' ? hex(color) : color) : null;
    const outline = o.outline || 0;
    let minX = 1e9, minY = 1e9, maxX = -1e9, maxY = -1e9;
    for (const p of pts) { minX = Math.min(minX, p[0]); maxX = Math.max(maxX, p[0]); minY = Math.min(minY, p[1]); maxY = Math.max(maxY, p[1]); }
    if (outline) {
      const oc = o.ocolor || '#3b2438';
      for (let i = 0; i < pts.length; i++) {
        const a = pts[i], b = pts[(i + 1) % pts.length];
        this._capsule(a[0], a[1], b[0], b[1], outline, outline, oc, {});
      }
      // fill inner outline gaps
      if (pts.length >= 3) {
        const c0 = pts[0];
        for (let i = 1; i < pts.length - 1; i++) this._capsule(c0[0], c0[1], pts[i][0], pts[i][1], outline * 1.15, outline * 1.15, oc, {});
        for (let i = 1; i < pts.length - 1; i++) this._capsule(c0[0], c0[1], pts[i][0], pts[i][1], outline * 1.15, outline * 1.15, oc, {});
      }
    }
    const inside = (lx, ly) => {
      let c = false;
      for (let i = 0, j = pts.length - 1; i < pts.length; j = i++) {
        const xi = pts[i][0], yi = pts[i][1], xj = pts[j][0], yj = pts[j][1];
        if (((yi > ly) !== (yj > ly)) && (lx < (xj - xi) * (ly - yi) / (yj - yi) + xi)) c = !c;
      }
      return c;
    };
    this.box(minX - 0.5, minY - 0.5, maxX + 0.5, maxY + 0.5, (ix, iy, lx, ly) => {
      if (!inside(lx, ly)) return;
      let col = flat ? cArr : color(lx, ly, 0);
      if (col) this.blendAt(ix, iy, col, alpha);
    });
  }
  // heart at cx,cy with half-size s
  heart(cx, cy, s, color, o) {
    o = o || {};
    const alpha = o.alpha == null ? 1 : o.alpha;
    const col = typeof color === 'string' ? hex(color) : color;
    const outline = o.outline || 0, oc = hex(o.ocolor || '#3b2438');
    this.box(cx - s * 1.5, cy - s * 1.5, cx + s * 1.5, cy + s * 1.5, (ix, iy, lx, ly) => {
      const x = (lx - cx) / s, y = -(ly - cy) / s + 0.15;
      const f = (a, b) => Math.pow(a * a + b * b - 1, 3) - a * a * b * b * b;
      if (outline && f(x / (1 + outline / s), y / (1 + outline / s)) <= 0) this.blendAt(ix, iy, oc, 1);
      if (f(x, y) <= 0) this.blendAt(ix, iy, col, alpha);
    });
  }
}

// transformation-aware drawing helper (rotates around a pivot)
class D {
  constructor(canvas) { this.cv = canvas; this.m = [1, 0, 0, 1, 0, 0]; this.rot = 0; this.stack = []; }
  push(dx, dy, rot, px, py) {
    dx = dx || 0; dy = dy || 0; rot = rot || 0; px = px == null ? 64 : px; py = py == null ? 64 : py;
    this.stack.push({ m: this.m, rot: this.rot });
    const c = Math.cos(rot), s = Math.sin(rot);
    // child: rotate about (px,py), then translate by (dx,dy)
    const e = dx + px - (c * px - s * py);
    const f = dy + py - (s * px + c * py);
    const p = this.m;
    const a = c, b = s, cc = -s, d = c;
    this.m = [
      p[0] * a + p[2] * b, p[1] * a + p[3] * b,
      p[0] * cc + p[2] * d, p[1] * cc + p[3] * d,
      p[0] * e + p[2] * f + p[4], p[1] * e + p[3] * f + p[5]
    ];
    this.rot += rot;
  }
  pop() { const st = this.stack.pop(); if (st) { this.m = st.m; this.rot = st.rot; } }
  pt(x, y) { const m = this.m; return [m[0] * x + m[2] * y + m[4], m[1] * x + m[3] * y + m[5]]; }
  ellipse(cx, cy, rx, ry, color, o) {
    o = Object.assign({}, o || {});
    const p = this.pt(cx, cy); o.rot = (o.rot || 0) + this.rot;
    this.cv.ellipse(p[0], p[1], rx, ry, color, o);
  }
  rrect(cx, cy, w, h, r, color, o) {
    o = Object.assign({}, o || {});
    const p = this.pt(cx, cy); o.rot = (o.rot || 0) + this.rot;
    this.cv.rrect(p[0], p[1], w, h, r, color, o);
  }
  capsule(x1, y1, x2, y2, r1, color, o) {
    const a = this.pt(x1, y1), b = this.pt(x2, y2);
    this.cv._capsule(a[0], a[1], b[0], b[1], r1, r1, color, o || {});
  }
  capsule2(x1, y1, x2, y2, r1, r2, color, o) {
    const a = this.pt(x1, y1), b = this.pt(x2, y2);
    this.cv._capsule(a[0], a[1], b[0], b[1], r1, r2, color, o || {});
  }
  poly(pts, color, o) {
    const tp = pts.map(p => this.pt(p[0], p[1]));
    this.cv.poly(tp, color, o);
  }
  heart(cx, cy, s, color, o) {
    const p = this.pt(cx, cy);
    this.cv.heart(p[0], p[1], s, color, o);
  }
  stroke(pts, r, color, o) {
    o = o || {};
    if (o.outline) {
      for (let i = 0; i < pts.length - 1; i++) this.capsule2(pts[i][0], pts[i][1], pts[i + 1][0], pts[i + 1][1], r + o.outline, r + o.outline, o.ocolor || '#3b2438', {});
    }
    for (let i = 0; i < pts.length - 1; i++) this.capsule2(pts[i][0], pts[i][1], pts[i + 1][0], pts[i + 1][1], r, r, color, { alpha: o.alpha == null ? 1 : o.alpha });
  }
}
function arcPts(cx, cy, rx, ry, a0, a1, n) {
  const out = []; n = n || 8;
  for (let i = 0; i <= n; i++) {
    const a = a0 + (a1 - a0) * i / n;
    out.push([cx + Math.cos(a) * rx, cy + Math.sin(a) * ry]);
  }
  return out;
}

// ---------------------------------------------------------------- character designs
const OUT = '#3b2438';
const SPECS = {
  mochi: {
    name: 'Mochi', accent: '#FF6FA5', species: 'bunny',
    hair: '#FFB3D4', hairDark: '#F58FBC', hairLight: '#FFE0EF',
    skin: '#FFE6D8', skinShade: '#F8C9B6',
    outfit: '#FFF4FA', outfitDark: '#FFC7DE', accent2: '#FF6FA5', accent3: '#FFD166',
    eye: '#E24E8E', eyeDark: '#7A214D', inner: '#FFC0D8',
    shoe: '#FF8FBE', outline: OUT
  },
  luna: {
    name: 'Luna', accent: '#8B5CF6', species: 'cat',
    hair: '#C7B4FF', hairDark: '#9F86E8', hairLight: '#E9E1FF',
    skin: '#FFE4D6', skinShade: '#F3C4B2',
    outfit: '#4E3D80', outfitDark: '#372A60', accent2: '#FFD166', accent3: '#B7A6FF',
    eye: '#F2B33D', eyeDark: '#6B4711', inner: '#FFC7DF',
    shoe: '#6D58B8', outline: '#2d2148'
  },
  ember: {
    name: 'Ember', accent: '#FF7A45', species: 'fox',
    hair: '#FFA26E', hairDark: '#E97745', hairLight: '#FFD6BB',
    skin: '#FFE7D9', skinShade: '#F6C9B5',
    outfit: '#EAF8EF', outfitDark: '#BDE5CE', accent2: '#FF7A45', accent3: '#3BA776',
    eye: '#2F9E6B', eyeDark: '#15543A', inner: '#FFE3C4',
    shoe: '#F08B54', outline: '#46282a'
  }
};

function drawCharacter(cv, spec, anim, idx) {
  const D0 = new D(cv);
  const N = { idle: 6, walk: 8, happy: 6, sleep: 4 }[anim] || 6;
  const ph = (idx / N) * Math.PI * 2;
  const sn = Math.sin(ph), cs = Math.cos(ph);
  let bob = 0, bodyTilt = 0, headTilt = 0, armSwing = 0, armUp = 0, legSwing = 0;
  let eyes = 'open', mouth = 'smile', zzz = -1, earSway = 0, headDrop = 0, bodySquash = 1, tailWag = sn * 0.25;
  if (anim === 'idle') {
    bob = sn * 1.1; headTilt = sn * 0.035; armSwing = sn * 0.08; earSway = Math.sin(ph + 0.7) * 0.06;
    if (idx === 3) eyes = 'closed';
  } else if (anim === 'walk') {
    bob = Math.abs(Math.sin(ph)) * 2.2; bodyTilt = sn * 0.045; headTilt = sn * 0.055;
    armSwing = sn * 0.55; legSwing = sn * 4.5; earSway = Math.sin(ph * 2 + 0.3) * 0.1; tailWag = sn * 0.45;
  } else if (anim === 'happy') {
    bob = -Math.sin(ph) * 5.5; bodyTilt = -sn * 0.04; headTilt = -sn * 0.06;
    armUp = 1; earSway = sn * 0.14; eyes = 'happy'; mouth = 'open'; tailWag = sn * 0.6;
  } else if (anim === 'sleep') {
    bob = sn * 0.8; headTilt = 0.12 + sn * 0.02; headDrop = 2.6; bodyTilt = 0.02; bodySquash = 0.97;
    eyes = 'sleep'; mouth = 'small'; zzz = idx; tailWag = sn * 0.12; earSway = -0.14 + sn * 0.03;
  }
  const o = spec.outline || OUT;
  const ol = 1.5;
  const opt = (extra) => Object.assign({ outline: ol, ocolor: o }, extra || {});

  // ---- tail (behind everything)
  D0.push(0, bob * 0.4, 0);
  if (spec.species === 'bunny') {
    D0.ellipse(87, 101, 7.5, 7, grad(light(spec.hairLight, 0.35), spec.hairLight, 87, 98, 9), opt());
    D0.ellipse(85.5, 99, 3, 2.4, 'rgba', { alpha: 0 });
  } else if (spec.species === 'cat') {
    const tw = tailWag * 8;
    const pts = [[82, 102], [96, 100], [104 + tw * 0.4, 88 - tailWag * 2], [101 + tw, 74 - tailWag * 3]];
    D0.stroke(pts, 3.7, spec.hairDark, { outline: ol, ocolor: o });
    D0.stroke(pts, 2.3, spec.hair, { alpha: 0.75 });
    D0.ellipse(101 + tw, 74 - tailWag * 3, 4.2, 4.2, spec.hairLight, opt());
  } else {
    const tw = tailWag * 10;
    D0.ellipse(88, 97, 10, 9, spec.hairDark, opt());
    D0.ellipse(98 + tw * 0.3, 89, 8.5, 8, spec.hairDark, opt());
    D0.ellipse(103 + tw * 0.6, 79, 6.2, 6.2, spec.hair, opt());
    D0.ellipse(105 + tw * 0.7, 77, 4.1, 4.1, spec.hairLight, { alpha: 0.95 });
  }
  D0.pop();

  // ---- back hair
  D0.push(0, bob, bodyTilt, 64, 110);
  D0.ellipse(64, 57, 34.5, 34, grad(spec.hair, spec.hairDark, 48, 34, 64), opt());
  D0.capsule(37, 62, 33.5, 96 + sn * 0.8, 7.2, spec.hairDark, opt());
  D0.capsule(91, 62, 94.5, 96 - sn * 0.8, 7.2, spec.hairDark, opt());
  D0.capsule(36, 66, 35, 90, 3.6, spec.hair, { alpha: 0.5 });
  D0.capsule(92, 66, 93, 90, 3.6, spec.hair, { alpha: 0.4 });
  D0.pop();

  // ---- legs & shoes (gentle walk cycle)
  D0.push(0, bob, bodyTilt, 64, 110);
  const lLift = Math.max(0, legSwing), rLift = Math.max(0, -legSwing);
  D0.capsule(55, 105, 54.5 - legSwing * 0.5, 113 - lLift * 1.2, 3.4, grad(spec.skin, spec.skinShade, 55, 105, 10), opt());
  D0.capsule(73, 105, 73.5 + legSwing * 0.5, 113 - rLift * 1.2, 3.4, grad(spec.skin, spec.skinShade, 73, 105, 10), opt());
  D0.ellipse(53.5 - legSwing * 0.6, 114.5 - lLift * 1.2, 6.2, 3.5, spec.shoe, opt());
  D0.ellipse(74.5 + legSwing * 0.6, 114.5 - rLift * 1.2, 6.2, 3.5, spec.shoe, opt());
  D0.ellipse(52 - legSwing * 0.6, 113.5 - lLift * 1.2, 2.2, 1.1, 'rgba', { alpha: 0 });
  D0.pop();

  // ---- dress / body
  const b = bob + (1 - bodySquash) * 10;
  D0.push(0, b, bodyTilt, 64, 108);
  const dressPts = [[48, 80], [54, 78.5], [64, 80], [74, 78.5], [80, 80], [84, 96], [88, 108], [78, 110], [64, 109], [50, 110], [40, 108], [44, 96]];
  D0.poly(dressPts, grad(light(spec.outfit, 0.25), spec.outfitDark, 58, 86, 36), opt());
  // hem band
  D0.stroke([[43.5, 106.8], [52, 108.6], [64, 107.8], [76, 108.6], [84.5, 106.8]], 1.9, spec.accent2, { alpha: 0.9 });
  // dress center ribbon / button
  D0.capsule(64, 84, 64, 101, 0.9, spec.accent3, { alpha: 0.8 });
  if (spec.species === 'bunny') {
    D0.heart(64, 91, 4.2, spec.accent2, { outline: 0.9, ocolor: o });
  } else if (spec.species === 'cat') {
    D0.ellipse(64, 91, 3.6, 3.6, spec.accent2, { outline: 0.9, ocolor: o });
    D0.ellipse(65.2, 90, 1.2, 1.2, spec.accent3, { alpha: 0.85 });
  } else {
    D0.ellipse(64, 91, 3.8, 3.8, spec.accent3, { outline: 0.9, ocolor: o });
    D0.ellipse(64, 91, 1.7, 1.7, '#FFFFFF', { alpha: 0.85 });
  }
  // collar
  D0.rrect(64, 80.6, 21, 5, 2.4, light(spec.outfit, 0.55), opt({ outline: 1.1 }));
  D0.ellipse(64, 82.2, 2, 2, spec.accent2, {});
  D0.pop();

  // ---- arms
  D0.push(0, b, bodyTilt, 64, 100);
  const shY = 85.5;
  let lhx, lhy, rhx, rhy;
  if (armUp) {
    lhx = 40 - sn * 1.5; lhy = 75 - Math.abs(sn) * 2;
    rhx = 88 + sn * 1.5; rhy = 75 - Math.abs(sn) * 2;
  } else {
    lhx = 44.5 + armSwing * 5; lhy = 97 + Math.abs(armSwing) * 1.5;
    rhx = 83.5 + armSwing * 5; rhy = 97 - Math.abs(armSwing) * 1.5;
  }
  // sleeves fill accent2 / outfit with outline
  const sleeveL = grad(spec.outfit, spec.outfitDark, 48, 83, 16);
  D0.capsule2(49, shY, lhx, lhy, 5.2, 4.2, sleeveL, opt());
  D0.capsule2(79, shY, rhx, rhy, 5.2, 4.2, sleeveL, opt());
  D0.ellipse(lhx + (armUp ? -0.6 : -0.5), lhy + (armUp ? -1 : 1), 3.2, 3.2, grad(spec.skin, spec.skinShade, lhx, lhy, 5), opt({ outline: 1.2 }));
  D0.ellipse(rhx + (armUp ? 0.6 : 0.5), rhy + (armUp ? -1 : 1), 3.2, 3.2, grad(spec.skin, spec.skinShade, rhx, rhy, 5), opt({ outline: 1.2 }));
  // cuffs
  D0.ellipse(lhx - (armUp ? 0 : 3.2), lhy + (armUp ? 3.2 : -2.8), 3.2, 1.8, spec.accent2, { rot: armUp ? 0.9 : 1.1 });
  D0.ellipse(rhx + (armUp ? 0 : 3.2), rhy + (armUp ? 3.2 : -2.8), 3.2, 1.8, spec.accent2, { rot: armUp ? -0.9 : -1.1 });
  D0.pop();

  // ---- head group (tilt + droop)
  const hx = 64, hy = 54 + b + headDrop;
  D0.push(0, 0, headTilt, 64, 76); // pivot near neck so tilt feels natural
  // head shape
  D0.ellipse(hx, hy, 29, 27, grad(light(spec.skin, 0.45), spec.skinShade, hx - 8, hy - 9, 40), opt({ outline: 1.7 }));

  // ears (on top of head, before bangs)
  const es = earSway;
  if (spec.species === 'bunny') {
    // long bunny ears
    D0.ellipse(52 + es * 4, 22 + bob * 0.2, 8.2, 22, grad(spec.hairLight, spec.hair, 50, 14, 30), opt({ rot: -0.16 + es }));
    D0.ellipse(52.5 + es * 5, 23 + bob * 0.2, 4.1, 15.5, spec.inner, { rot: -0.16 + es, alpha: 0.95 });
    D0.ellipse(77 + es * 4, 22 + bob * 0.2, 8.2, 22, grad(spec.hairLight, spec.hair, 78, 14, 30), opt({ rot: 0.16 - es }));
    D0.ellipse(76.5 + es * 5, 23 + bob * 0.2, 4.1, 15.5, spec.inner, { rot: 0.16 - es, alpha: 0.95 });
  } else if (spec.species === 'cat') {
    D0.poly([[39, 43], [37 + es * 6, 20], [58, 32]], grad(spec.hair, spec.hairDark, 44, 26, 22), opt());
    D0.poly([[89, 43], [91 - es * 6, 20], [70, 32]], grad(spec.hair, spec.hairDark, 84, 26, 22), opt());
    D0.poly([[43.5, 38], [42.5 + es * 4, 26], [54, 33]], spec.inner, { alpha: 0.9 });
    D0.poly([[84.5, 38], [85.5 - es * 4, 26], [74, 33]], spec.inner, { alpha: 0.9 });
  } else {
    // fox ears: bigger, cream inner
    D0.poly([[36, 44], [32 + es * 6, 16], [58, 31]], grad(spec.hair, spec.hairDark, 42, 24, 26), opt());
    D0.poly([[92, 44], [96 - es * 6, 16], [70, 31]], grad(spec.hair, spec.hairDark, 86, 24, 26), opt());
    D0.poly([[41.5, 39], [39.5 + es * 4, 24], [53.5, 32.5]], spec.inner, { alpha: 0.95 });
    D0.poly([[86.5, 39], [88.5 - es * 4, 24], [74.5, 32.5]], spec.inner, { alpha: 0.95 });
  }

  // bangs / hair cap
  D0.ellipse(hx, hy - 10, 30, 19.5, grad(spec.hairLight, spec.hair, 54, 26, 44), opt());
  // side locks
  D0.capsule2(37.5, 50, 39.5 + sn * 0.3, 78, 5.6, 4.4, grad(spec.hairLight, spec.hairDark, 38, 50, 30), opt());
  D0.capsule2(90.5, 50, 88.5 - sn * 0.3, 78, 5.6, 4.4, grad(spec.hairLight, spec.hairDark, 90, 50, 30), opt());
  // scalloped fringe
  D0.ellipse(45, 45, 10.5, 10, grad(spec.hairLight, spec.hair, 42, 38, 18), opt());
  D0.ellipse(55.5, 42.5, 11, 10.5, grad(spec.hairLight, spec.hair, 54, 35, 18), opt());
  D0.ellipse(66, 41.5, 11.5, 10.5, grad(spec.hairLight, spec.hair, 65, 34, 18), opt());
  D0.ellipse(77, 42.5, 11, 10.5, grad(spec.hairLight, spec.hair, 76, 35, 18), opt());
  D0.ellipse(85, 45.5, 9.5, 9.5, grad(spec.hairLight, spec.hairDark, 87, 40, 16), opt());
  // shiny hair highlight arcs
  D0.stroke(arcPts(56, 35, 13, 6.5, Math.PI * 1.12, Math.PI * 1.62, 8), 1.25, light(spec.hairLight, 0.65), { alpha: 0.8 });
  D0.stroke(arcPts(76, 35.5, 9, 5, Math.PI * 1.18, Math.PI * 1.55, 6), 1.05, light(spec.hairLight, 0.65), { alpha: 0.7 });
  // ahoge
  D0.stroke([[63, 27], [67, 20], [73, 19]], 1.8, spec.hair, { outline: 1.2, ocolor: o });
  D0.capsule(72, 19, 75, 20.5, 1.5, spec.hair, {});

  // --- face
  const eyeY = hy + 4.5;
  const eyeDX = 12;
  // blush
  D0.ellipse(hx - 19, eyeY + 9, 5.8, 3, '#FF7A9A', { alpha: 0.45 });
  D0.ellipse(hx + 19, eyeY + 9, 5.8, 3, '#FF7A9A', { alpha: 0.45 });
  // eyes
  for (const sign of [-1, 1]) {
    const ex = hx + sign * eyeDX;
    if (eyes === 'open') {
      D0.ellipse(ex, eyeY, 7.2, 8.7, '#2b1a2e', {});
      D0.ellipse(ex, eyeY + 0.6, 6.1, 7.5, grad(light(spec.eye, 0.25), spec.eyeDark, ex - 1, eyeY - 2, 12), {});
      D0.ellipse(ex, eyeY + 0.8, 2.9, 3.8, spec.eyeDark, { alpha: 0.92 });
      // highlights
      D0.ellipse(ex - 2.3, eyeY - 3.0, 2.2, 2.7, '#FFFFFF', { alpha: 0.95 });
      D0.ellipse(ex + 2.5, eyeY + 3.0, 1.25, 1.4, '#FFFFFF', { alpha: 0.8 });
      // upper lash
      D0.stroke(arcPts(ex, eyeY - 1, 7.4, 8.2, Math.PI * 1.08, Math.PI * 1.92, 8), 1.25, '#2b1a2e', {});
    } else if (eyes === 'happy') {
      D0.stroke(arcPts(ex, eyeY + 2.2, 6.4, 6.0, Math.PI * 1.08, Math.PI * 1.92, 8), 1.9, '#2b1a2e', {});
    } else {
      // closed / sleeping
      D0.stroke(arcPts(ex, eyeY - 1.0, 6.4, 4.8, Math.PI * 0.12, Math.PI * 0.88, 8), 1.8, '#2b1a2e', {});
    }
    // eyebrow
    if (eyes === 'open') D0.capsule(ex - 3.6, eyeY - 12.4, ex + 3.6, eyeY - 12.9 + sign * 0.2, 1.1, grad(spec.hairDark, spec.hairDark, ex, eyeY - 12, 5), { alpha: 0.9 });
  }
  // mouth
  const my = hy + 15;
  if (mouth === 'smile') {
    D0.stroke(arcPts(hx, my - 2.2, 4.2, 3.6, Math.PI * 0.18, Math.PI * 0.82, 6), 1.15, '#8a3a55', {});
  } else if (mouth === 'open') {
    D0.ellipse(hx, my, 3.7, 4.1, '#8a2f4a', { outline: 0.9, ocolor: o });
    D0.ellipse(hx, my + 2.1, 2.4, 1.7, '#FF8FA8', {});
  } else {
    D0.ellipse(hx, my - 0.4, 1.7, 1.2, '#8a3a55', {});
  }
  // tiny nose
  D0.ellipse(hx, my - 5.4, 0.9, 0.7, 'rgba', { alpha: 0 });

  // hair accessory
  if (spec.species === 'bunny') {
    // bow
    D0.ellipse(86, 28.5, 6.2, 4.2, spec.accent2, opt({ rot: 0.55, outline: 1.2 }));
    D0.ellipse(92.5, 33.5, 6.2, 4.2, spec.accent2, opt({ rot: -0.55, outline: 1.2 }));
    D0.ellipse(89.3, 31, 2.4, 2.4, light(spec.accent2, 0.35), opt({ outline: 1.1 }));
    D0.ellipse(87.4, 29.4, 0.9, 0.9, '#FFFFFF', { alpha: 0.8 });
  } else if (spec.species === 'cat') {
    // crescent moon clip
    D0.ellipse(88, 35, 5.4, 5.4, spec.accent2, opt({ outline: 1.2 }));
    D0.ellipse(90, 33.6, 4.5, 4.5, grad(spec.hairLight, spec.hair, 86, 30, 12), { alpha: 0.96 });
    D0.ellipse(90.6, 33.4, 3.9, 3.9, spec.hair, { alpha: 0 });
    D0.stroke([[89.5, 29.5], [89.5, 34.5], [86, 36.8]], 0.8, spec.accent3, {});
  } else {
    // little flower
    for (let k = 0; k < 5; k++) {
      const a = k * Math.PI * 2 / 5;
      D0.ellipse(88 + Math.cos(a) * 3.1, 34 + Math.sin(a) * 3.1, 2.5, 2.5, '#FFF4E0', opt({ outline: 0.9 }));
    }
    D0.ellipse(88, 34, 2.1, 2.1, spec.accent3, { outline: 0.8, ocolor: o });
  }
  D0.pop();

  // zzz for sleep
  if (zzz >= 0) {
    const zt = (zzz / 4);
    const zx = 92 + zt * 5, zy = 38 - zt * 14;
    const zsize = 3.0 + zt * 1.3;
    const za = 0.65 + zt * 0.35;
    const zpts = [[zx, zy], [zx + zsize * 1.2, zy], [zx, zy + zsize * 1.3], [zx + zsize * 1.25, zy + zsize * 1.3]];
    D0.stroke(zpts, 1.05, spec.accent, { outline: 0.8, ocolor: o, alpha: Math.min(1, za) });
    // small trailing z
    const zx2 = 85 + zt * 4, zy2 = 44 - zt * 10;
    D0.stroke([[zx2, zy2], [zx2 + 3.6, zy2], [zx2, zy2 + 4], [zx2 + 3.8, zy2 + 4]], 0.85, spec.accent, { outline: 0.7, ocolor: o, alpha: Math.min(1, za * 0.8) });
  }
}

function downsample(cv) {
  const out = Buffer.alloc(cv.out * cv.out * 4);
  const S = cv.S, W = cv.W;
  const inv = 1 / (S * S);
  for (let y = 0; y < cv.out; y++) {
    for (let x = 0; x < cv.out; x++) {
      let r = 0, g = 0, b = 0, a = 0;
      for (let sy = 0; sy < S; sy++) {
        const row = (y * S + sy) * W;
        for (let sx = 0; sx < S; sx++) {
          const i = (row + x * S + sx) * 4;
          r += cv.buf[i]; g += cv.buf[i + 1]; b += cv.buf[i + 2]; a += cv.buf[i + 3];
        }
      }
      r *= inv; g *= inv; b *= inv; a *= inv;
      const o = (y * cv.out + x) * 4;
      if (a > 0.0001) {
        out[o] = Math.max(0, Math.min(255, Math.round(r / a * 255)));
        out[o + 1] = Math.max(0, Math.min(255, Math.round(g / a * 255)));
        out[o + 2] = Math.max(0, Math.min(255, Math.round(b / a * 255)));
        out[o + 3] = Math.max(0, Math.min(255, Math.round(a * 255)));
      } else { out[o] = out[o + 1] = out[o + 2] = out[o + 3] = 0; }
    }
  }
  return out;
}

function renderFrame(spec, anim, idx, outSize, S) {
  const cv = new Canvas(outSize, 128, S || 3);
  drawCharacter(cv, spec, anim, idx);
  return { cv, rgba: downsample(cv) };
}

// ---------------------------------------------------------------- pack output
const CLIPS = {
  idle:  { row: 0, frames: 6, fps: 6,  loop: true },
  walk:  { row: 1, frames: 8, fps: 10, loop: true },
  happy: { row: 2, frames: 6, fps: 12, loop: false },
  sleep: { row: 3, frames: 4, fps: 4,  loop: true }
};
const CELL = 128, COLS = 8, ROWS = 4;

function makePack(id, spec, outDir) {
  const dir = path.join(outDir, id);
  fs.mkdirSync(dir, { recursive: true });
  const sheet = Buffer.alloc(CELL * COLS * CELL * ROWS * 4);
  for (const anim of Object.keys(CLIPS)) {
    const clip = CLIPS[anim];
    for (let i = 0; i < clip.frames; i++) {
      const { rgba } = renderFrame(spec, anim, i, CELL, 3);
      const col = i, row = clip.row;
      for (let y = 0; y < CELL; y++) {
        const src = y * CELL * 4;
        const dst = ((row * CELL + y) * CELL * COLS + col * CELL) * 4;
        rgba.copy(sheet, dst, src, src + CELL * 4);
      }
      if (process.env.WIFEY_DUMP_FRAMES) {
        const fd = path.join(process.env.WIFEY_DUMP_FRAMES, id);
        fs.mkdirSync(fd, { recursive: true });
        writePng(path.join(fd, `${anim}_${i}.png`), CELL, CELL, rgba);
      }
    }
  }
  writePng(path.join(dir, 'sheet.png'), CELL * COLS, CELL * ROWS, sheet);

  const manifest = {
    name: spec.name,
    accent: spec.accent,
    character: id,
    frameWidth: CELL,
    frameHeight: CELL,
    sheet: 'sheet.png',
    columns: COLS,
    animations: {}
  };
  for (const anim of Object.keys(CLIPS)) manifest.animations[anim] = Object.assign({ start: 0 }, CLIPS[anim]);
  fs.writeFileSync(path.join(dir, 'pack.json'), JSON.stringify(manifest, null, 2) + '\n');

  // 192px preview card with a soft pastel backdrop
  const pv = new Canvas(192, 192, 3);
  const bg = new D(pv);
  bg.rrect(96, 96, 196, 196, 46, grad(light(spec.accent, 0.82), light(spec.accent, 0.52), 70, 50, 190), {});
  // soft inner glow + floor dot
  bg.ellipse(96, 88, 74, 74, light(spec.accent, 0.92), { alpha: 0.28 });
  bg.ellipse(96, 176, 52, 9, dark(spec.accent, 0.25), { alpha: 0.22 });
  bg.pop();
  // character scaled up 1.55x and placed in the card: draw with transformed canvas
  const ch = new Canvas(192, 128, 3);
  drawCharacter(ch, spec, 'idle', 1);
  // composite ch onto pv with 1.45x centered scaling using premultiplied pixels
  const scale = 1.42, offX = 96 - 64 * scale, offY = 94 - 66 * scale;
  // nearest/bilinear not needed: redraw using a scaled coordinate canvas
  const pv2 = new Canvas(192, 192, 3);
  // easiest: render character into pv with a scaled wrapper (re-draw via a coordinate map)
  // Use the premultiplied ch buffer sampled bilinearly into pv2.
  for (let y = 0; y < pv2.W; y++) {
    for (let x = 0; x < pv2.W; x++) {
      const lx = ((x + 0.5) / pv2.k - offX) / scale;
      const ly = ((y + 0.5) / pv2.k - offY) / scale;
      const hx = lx * ch.k, hy = ly * ch.k;
      if (hx < 0 || hy < 0 || hx >= ch.W - 1 || hy >= ch.H - 1) continue;
      const x0 = Math.floor(hx), y0 = Math.floor(hy), fx = hx - x0, fy = hy - y0;
      const i00 = (y0 * ch.W + x0) * 4, i10 = i00 + 4, i01 = i00 + ch.W * 4, i11 = i01 + 4;
      for (let c = 0; c < 4; c++) {
        const v = (ch.buf[i00 + c] * (1 - fx) + ch.buf[i10 + c] * fx) * (1 - fy) + (ch.buf[i01 + c] * (1 - fx) + ch.buf[i11 + c] * fx) * fy;
        pv2.buf[(y * pv2.W + x) * 4 + c] = v;
      }
    }
  }
  const pvRgba = downsample(pv);
  // premultiplied source-over composite pv2 over pv
  const srcRgba = downsample(pv2);
  for (let i = 0; i < pvRgba.length; i += 4) {
    const sa = srcRgba[i + 3] / 255;
    if (sa <= 0) continue;
    const da = pvRgba[i + 3] / 255;
    const oa = sa + da * (1 - sa);
    if (oa <= 0) continue;
    for (let c = 0; c < 3; c++) {
      pvRgba[i + c] = Math.round((srcRgba[i + c] * sa + pvRgba[i + c] * da * (1 - sa)) / oa);
    }
    pvRgba[i + 3] = Math.round(oa * 255);
  }
  writePng(path.join(dir, 'preview.png'), 192, 192, pvRgba);
  console.log('built', id, '->', dir);
}

const outDir = process.argv[2] || path.join(__dirname, '..', '..', 'assets', 'wifey');
for (const id of Object.keys(SPECS)) makePack(id, SPECS[id], outDir);
