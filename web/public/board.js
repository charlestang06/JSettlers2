// SPDX-License-Identifier: GPL-3.0-only
export const W = 800;
export const H = 650;
export const R = 65;
const HALF_WIDTH = Math.sqrt(3) * R / 2;
export const RESOURCE = ['Wood', 'Brick', 'Wool', 'Grain', 'Ore'];
export const RESOURCE_COLORS = ['#486d4b', '#a85237', '#718b43', '#ab762b', '#596d77'];
export const SEAT_COLORS = ['#d96545', '#3988bd', '#f2c274', '#9a74ba'];
const TERRAIN = {1: 'Brick hills', 2: 'Ore mountains', 3: 'Wool pasture', 4: 'Grain fields', 5: 'Wood forest', 6: 'Desert'};
const PALETTE = {
  1: ['#d98a58', '#b05f40', '#a24f34', '#edab80'],
  2: ['#a0aaab', '#64767b', '#536369', '#c8d2ce'],
  3: ['#a4b475', '#7e9658', '#677d47', '#c1c983'],
  4: ['#e4bd66', '#b58a3f', '#a67a36', '#f0d58d'],
  5: ['#819960', '#4d704c', '#365341', '#a1b67b'],
  6: ['#d8bb85', '#ac8e5f', '#977c51', '#ead3a5'],
};
const VERTICES = [[0, -1], [Math.sqrt(3) / 2, -.5], [Math.sqrt(3) / 2, .5], [0, 1],
  [-Math.sqrt(3) / 2, .5], [-Math.sqrt(3) / 2, -.5]];
const PORT_RESOURCE = [-1, 1, 4, 2, 3, 0];

export function point(x, y) {
  return [W / 2 + x * HALF_WIDTH, H / 2 + y * R / 2];
}

function polygon(ctx, vertices, fill, stroke, width = 1) {
  ctx.beginPath();
  vertices.forEach(([x, y], i) => i ? ctx.lineTo(x, y) : ctx.moveTo(x, y));
  ctx.closePath();
  if (fill) { ctx.fillStyle = fill; ctx.fill(); }
  if (stroke) { ctx.strokeStyle = stroke; ctx.lineWidth = width; ctx.stroke(); }
}

function line(ctx, vertices, color, width = 1) {
  ctx.beginPath();
  vertices.forEach(([x, y], i) => i ? ctx.lineTo(x, y) : ctx.moveTo(x, y));
  ctx.strokeStyle = color;
  ctx.lineWidth = width;
  ctx.stroke();
}

function circle(ctx, x, y, r, fill, stroke, width = 1) {
  ctx.beginPath();
  ctx.arc(x, y, r, 0, Math.PI * 2);
  if (fill) { ctx.fillStyle = fill; ctx.fill(); }
  if (stroke) { ctx.strokeStyle = stroke; ctx.lineWidth = width; ctx.stroke(); }
}

function ellipse(ctx, x, y, w, h, color) {
  ctx.beginPath();
  ctx.ellipse(x, y, w, h, 0, 0, Math.PI * 2);
  ctx.fillStyle = color;
  ctx.fill();
}

function rounded(ctx, x, y, width, height, radius, fill, stroke) {
  ctx.beginPath();
  ctx.roundRect(x, y, width, height, radius);
  ctx.fillStyle = fill;
  ctx.fill();
  if (stroke) { ctx.strokeStyle = stroke; ctx.lineWidth = 1.3; ctx.stroke(); }
}

function hexVertices(x, y, r) {
  return VERTICES.map(([dx, dy]) => [x + dx * r, y + dy * r]);
}

function random(seed) {
  let value = seed;
  return () => {
    value = (Math.imul(1664525, value) + 1013904223) >>> 0;
    return value / 4294967296;
  };
}

function fir(ctx, x, y, size, shade, light, trunk) {
  ellipse(ctx, x + size * .17, y + 1, size * .46, size * .15, '#243c322d');
  polygon(ctx, [[x - 1.5, y - 7], [x + 1.5, y - 7], [x + 1.4, y + 2], [x - 1.4, y + 2]], trunk);
  for (let i = 2; i >= 0; i--) {
    const top = y - size * (1 - i * .2);
    const base = top + size * .54;
    const half = size * (.22 + i * .03);
    polygon(ctx, [[x, top], [x + half, base], [x, base + 2], [x - half, base]], shade);
    polygon(ctx, [[x, top], [x, base + 2], [x - half, base]], light);
  }
}

function sheep(ctx, x, y, scale, wool, face) {
  ellipse(ctx, x + 1, y + 3 * scale, 8 * scale, 2.5 * scale, '#304a3155');
  line(ctx, [[x - 4 * scale, y - 1], [x - 5 * scale, y + 4 * scale]], face, 1.8 * scale);
  line(ctx, [[x + 3 * scale, y - 1], [x + 4 * scale, y + 4 * scale]], face, 1.8 * scale);
  ellipse(ctx, x, y - 3 * scale, 7 * scale, 4.5 * scale, wool);
  circle(ctx, x + 6 * scale, y - 4 * scale, 3.4 * scale, face);
  circle(ctx, x + 7 * scale, y - 5 * scale, .65 * scale, wool);
}

function mountain(ctx, x, y, size, dark, light, ice) {
  const top = [x, y - size];
  polygon(ctx, [[x - size * .65, y], top, [x + size * .77, y]], dark);
  polygon(ctx, [[x - size * .65, y], top, [x + size * .21, y]], light);
  polygon(ctx, [top, [x + size * .24, y - size * .68], [x + 1, y - size * .76],
    [x - size * .18, y - size * .67], [x - size * .23, y - size * .65]], ice);
}

function grain(ctx, x, y, size, shade) {
  line(ctx, [[x - size * .22, y], [x + size * .15, y - size]], shade, Math.max(1, size * .075));
  for (let i = 0; i < 3; i++) {
    const yy = y - size * (.35 + i * .18);
    const xx = x + size * (i * .062 - .08);
    ctx.save();
    ctx.translate(xx, yy);
    ctx.rotate(-.67);
    ellipse(ctx, 0, -size * .13, size * .055, size * .19, shade);
    ctx.restore();
    ctx.save();
    ctx.translate(xx, yy);
    ctx.rotate(.92);
    ellipse(ctx, 0, -size * .13, size * .055, size * .19, shade);
    ctx.restore();
  }
}

function terrain(ctx, tile, x, y) {
  const [light, base, dark, bright] = PALETTE[tile.type] ?? PALETTE[6];
  const rnd = random(tile.id * 371);
  const vertices = hexVertices(x, y, R - 1.5);
  ctx.save();
  polygon(ctx, vertices, null);
  ctx.clip();
  ctx.translate(x, y);
  ctx.scale(R / 57, R / 57);
  ctx.translate(-x, -y);
  const wash = ctx.createLinearGradient(x - 15, y - R, x + 20, y + R);
  wash.addColorStop(0, light);
  wash.addColorStop(1, base);
  ctx.fillStyle = wash;
  ctx.fillRect(x - R, y - R, R * 2, R * 2);
  switch (tile.type) {
    case 1:
      for (let i = 0; i < 7; i++) {
        const bx = x - 44 + i * 15, by = y - 9 + rnd() * 28, size = 15 + rnd() * 23;
        polygon(ctx, [[bx - size, by + 8], [bx - size * .52, by - size * .53],
          [bx + size * .13, by - size * .74], [bx + size * .65, by - size * .2], [bx + size, by + 8]],
        i % 2 ? light : base);
        line(ctx, [[bx - size * .74, by], [bx - size * .25, by - size * .1],
          [bx + size * .22, by - size * .28], [bx + size * .53, by - size * .22]], dark, 1.7);
      }
      break;
    case 2:
      mountain(ctx, x - 35, y + 9, 32, dark, base, bright);
      mountain(ctx, x + 9, y - 4, 44, dark, base, bright);
      mountain(ctx, x + 37, y + 14, 28, dark, base, bright);
      mountain(ctx, x - 12, y + 9, 35, dark, '#83908f', bright);
      break;
    case 3:
      for (let i = 0; i < 4; i++) {
        const yy = y - 15 + i * 16;
        ellipse(ctx, x + (i % 2 ? 35 : -30), yy + 30, 66, 33, [base, light, base, light][i]);
      }
      sheep(ctx, x - 23, y - 13, .91, '#eadfc4', '#485847');
      sheep(ctx, x + 21, y - 19, .86, '#eadfc4', '#485847');
      sheep(ctx, x + 31, y + 3, .64, '#dcd7b6', '#485847');
      break;
    case 4:
      for (let i = 0; i < 12; i++) {
        const yy = y - 41 + i * 8;
        ctx.beginPath();
        ctx.moveTo(x - 59, yy + 23);
        ctx.quadraticCurveTo(x - 7, yy - 21, x + 58, yy - 7);
        ctx.strokeStyle = i % 2 ? '#f4d99185' : '#976d2f65';
        ctx.lineWidth = i % 2 ? 3 : 2;
        ctx.stroke();
      }
      for (let i = 0; i < 5; i++) grain(ctx, x - 22 + i * 9, y - 11 - rnd() * 5, 17 + rnd() * 8, dark);
      break;
    case 5:
      for (let r = 0; r < 4; r++) {
        for (let i = 0; i < 7; i++) {
          const fx = x - 49 + i * 16 + rnd() * 7;
          const fy = y - 26 + r * 20 + rnd() * 7;
          fir(ctx, fx, fy, 17 + rnd() * 16, dark, r % 2 ? base : light, '#5e5943');
        }
      }
      break;
    default:
      for (let i = 0; i < 5; i++) {
        ctx.beginPath();
        ctx.moveTo(x - 61, y - 22 + i * 15);
        ctx.quadraticCurveTo(x - 11, y - 48 + i * 17, x + 57, y - 1 + i * 15);
        ctx.lineTo(x + 65, y + R);
        ctx.lineTo(x - 65, y + R);
        ctx.fillStyle = [bright, light, '#caa871', '#bd9c66', '#d4b57b'][i];
        ctx.fill();
      }
      break;
  }
  for (let i = 0; i < 450; i++) {
    ctx.fillStyle = i % 2 ? '#352c2015' : '#faefcd27';
    ctx.fillRect(x + (rnd() - .5) * 110, y + (rnd() - .5) * 120, 1.1, 1.1);
  }
  ctx.restore();
  polygon(ctx, vertices, null, '#423f324f', 1.5);
  polygon(ctx, hexVertices(x, y, R - 4.2), null, '#f6e9b747', 1);
}

function token(ctx, x, y, number, lastRoll, blocked) {
  const hot = number === 6 || number === 8;
  circle(ctx, x, y + 2.5, 16, '#433b3d60');
  circle(ctx, x, y, 16, number === lastRoll ? '#efc96f' : '#e8dcc7', '#795d4580', 1.4);
  circle(ctx, x, y, 13.5, null, '#a2856b5c');
  ctx.fillStyle = blocked ? '#615b50' : hot ? '#9c3b2a' : '#322f25';
  ctx.font = '800 21px Georgia, serif';
  ctx.textAlign = 'center';
  ctx.textBaseline = 'middle';
  ctx.fillText(number, x, y - 2);
  const pips = 6 - Math.abs(7 - number);
  for (let i = 0; i < pips; i++) circle(ctx, x + (i - (pips - 1) / 2) * 3.2, y + 8.6, 1, ctx.fillStyle);
}

function robber(ctx, x, y) {
  ellipse(ctx, x + 2, y + 9, 12, 4, '#322c2a66');
  polygon(ctx, [[x - 9, y + 8], [x - 6, y - 5], [x - 3, y - 8], [x + 3, y - 8],
    [x + 6, y - 5], [x + 9, y + 8]], '#292b2b', '#171c1b', 1.4);
  circle(ctx, x, y - 12, 5.8, '#343938', '#171c1b', 1.4);
  line(ctx, [[x - 5, y + 5], [x - 2, y - 4]], '#64655d', 1.5);
}

function building(ctx, x, y, color, city, scale = 1) {
  ctx.save();
  ctx.translate(x, y);
  ctx.scale(scale, scale);
  ellipse(ctx, 1, 8, city ? 14 : 10, 5, '#25342f68');
  const body = city ? [[-13, 7], [-13, -5], [-5, -5], [-5, -12], [0, -17],
    [7, -13], [7, -6], [13, -6], [13, 7]]
    : [[-9, 7], [-9, -3], [0, -11], [9, -3], [9, 7]];
  polygon(ctx, body, color, '#352c27', 2.2);
  line(ctx, city ? [[-12, -4], [-5, -4], [-5, -11], [0, -16], [6, -13]]
    : [[-8, -2], [0, -10], [8, -2]], '#ffffff8a', 2);
  line(ctx, [[-7, 5], [7, 5]], '#332c3b60', 1.5);
  ctx.fillStyle = '#382d2b8f';
  ctx.fillRect(-1.8, 0, 3.8, 5.6);
  ctx.restore();
}

function port(ctx, type, a, b, tile) {
  const middle = [(a[0] + b[0]) / 2, (a[1] + b[1]) / 2];
  const toward = [(middle[0] - tile[0]) / HALF_WIDTH, (middle[1] - tile[1]) / HALF_WIDTH];
  const x = middle[0] + toward[0] * 36;
  const y = middle[1] + toward[1] * 36;
  for (const p of [a, b]) {
    const end = [x + (p[0] - middle[0]) * .24, y + (p[1] - middle[1]) * .24];
    line(ctx, [p, end], '#503d325c', 6.2);
    line(ctx, [p, end], '#c49e70', 3.2);
  }
  circle(ctx, x, y + 2, 16, '#123b418c');
  circle(ctx, x, y, 16, '#e8dcc7', '#55746d', 1.6);
  if (type > 0) symbol(ctx, PORT_RESOURCE[type], x, y - 4.3, 15, RESOURCE_COLORS[PORT_RESOURCE[type]]);
  else {
    ctx.fillStyle = '#3d3b2e';
    ctx.font = '800 14px system-ui, sans-serif';
    ctx.textAlign = 'center';
    ctx.textBaseline = 'middle';
    ctx.fillText('?', x, y - 4.3);
  }
  ctx.fillStyle = '#3d3b2e';
  ctx.font = '800 10px system-ui, sans-serif';
  ctx.textAlign = 'center';
  ctx.textBaseline = 'middle';
  ctx.fillText(type === 0 ? '3:1' : '2:1', x, y + 7.5);
}

// Normalize boards from the first preview so existing games can resume after a reload.
export function normalizeGeometry(geometry) {
  const nodes = new Map(geometry.nodes.map(([id, x, y]) => [id, [x, y]]));
  const valid = geometry.edges.every(([, a, b]) => {
    const [x, y] = nodes.get(a), [xx, yy] = nodes.get(b);
    return 3 * (x - xx) ** 2 + (y - yy) ** 2 === 4;
  });
  if (valid) return geometry;

  const offsets = [1, 0x12, 0x21, 0x10, -1, -0x10];
  const corners = [[0, -2], [1, -1], [1, 1], [0, 2], [-1, 1], [-1, -1]];
  const corrected = new Map();
  const tiles = geometry.tiles.map(tile => {
    const a = tile.id >> 4, b = tile.id & 15;
    const x = (a + b - 14) / 2, y = (a - b) * 3 / 2;
    offsets.forEach((offset, i) => {
      corrected.set(tile.id + offset, [tile.id + offset, x + corners[i][0], y + corners[i][1]]);
    });
    return { ...tile, x, y };
  });
  return { ...geometry, tiles, nodes: [...corrected.values()] };
}

export class Island {
  constructor(geometry) {
    geometry = normalizeGeometry(geometry);
    this.geometry = geometry;
    this.nodes = new Map(geometry.nodes.map(([id, x, y]) => [id, point(x, y)]));
    this.edges = new Map(geometry.edges.map(([id, a, b]) => [id, [a, b]]));
    this.tiles = new Map(geometry.tiles.map(tile => [tile.id, point(tile.x, tile.y)]));
    this.near = new Map();
    this.nodeTiles = new Map();
    for (const tile of geometry.tiles) {
      const center = this.tiles.get(tile.id);
      for (const [id, positions] of this.edges) {
        const a = this.nodes.get(positions[0]);
        const b = this.nodes.get(positions[1]);
        const delta = Math.hypot((a[0] + b[0]) / 2 - center[0], (a[1] + b[1]) / 2 - center[1]);
        if (Math.abs(delta - HALF_WIDTH) < .05) {
          if (!this.near.has(id)) this.near.set(id, []);
          this.near.get(id).push(tile.id);
        }
      }
      for (const [id, pos] of this.nodes) {
        if (Math.abs(Math.hypot(pos[0] - center[0], pos[1] - center[1]) - R) < .05) {
          if (!this.nodeTiles.has(id)) this.nodeTiles.set(id, []);
          this.nodeTiles.get(id).push(tile);
        }
      }
    }
  }

  location(type, id) {
    if (type === 'robber') return this.tiles.get(id);
    if (type !== 'road') return this.nodes.get(id);
    const [first, second] = this.edges.get(id);
    const a = this.nodes.get(first), b = this.nodes.get(second);
    return [(a[0] + b[0]) / 2, (a[1] + b[1]) / 2, Math.atan2(b[1] - a[1], b[0] - a[0])];
  }

  describe(type, id) {
    const describe = tile => TERRAIN[tile.type] + (tile.number > 0 ? ' ' + tile.number : '');
    const byId = key => this.geometry.tiles.find(tile => tile.id === key);
    if (type === 'robber') return 'Move robber to ' + describe(byId(id));
    if (type === 'road') return 'Road along ' + (this.near.get(id) ?? []).map(byId).map(describe).join(' and ');
    return (type === 'city' ? 'Upgrade to city by ' : 'Settlement by ') + (this.nodeTiles.get(id) ?? []).map(describe).join(', ');
  }

  // Cache terrain and port art. Rolls, pieces, and the robber are a separate layer.
  paint(canvas, state = {}) {
    if (!this.base) this.paintBase();
    const ctx = canvas.getContext('2d');
    ctx.clearRect(0, 0, W, H);
    ctx.drawImage(this.base, 0, 0);
    for (const tile of this.geometry.tiles) {
      const [x, y] = this.tiles.get(tile.id);
      if (tile.number > 0) token(ctx, x, y + 16, tile.number, state.roll, tile.id === state.robber);
      if (tile.id === state.robber) robber(ctx, x + (tile.number > 0 ? 16 : 0), y + (tile.number > 0 ? -5 : 3));
    }
    const pieces = state.pieces ?? [];
    ctx.lineCap = 'round';
    for (const [type, id, player] of pieces) {
      if (type !== 0 || !this.edges.has(id)) continue;
      const [a, b] = this.edges.get(id).map(node => this.nodes.get(node));
      const start = [a[0] * .86 + b[0] * .14, a[1] * .86 + b[1] * .14];
      const end = [b[0] * .86 + a[0] * .14, b[1] * .86 + a[1] * .14];
      line(ctx, [[start[0], start[1] + 1.6], [end[0], end[1] + 1.6]], '#24312e60', 10);
      line(ctx, [start, end], '#342f29', 8);
      line(ctx, [start, end], SEAT_COLORS[player], 5.5);
    }
    for (const [type, id, player] of pieces) {
      if (type === 0 || !this.nodes.has(id)) continue;
      const [x, y] = this.nodes.get(id);
      building(ctx, x, y, SEAT_COLORS[player], type === 2);
    }
  }

  paintBase() {
    this.base = document.createElement('canvas');
    this.base.width = W;
    this.base.height = H;
    const ctx = this.base.getContext('2d');
    ctx.lineJoin = 'round';
    ctx.lineCap = 'round';
    const coastline = [];
    for (const [id, adjacent] of this.near) {
      if (adjacent.length === 1) coastline.push(this.edges.get(id).map(node => this.nodes.get(node)));
    }
    for (const [width, color] of [[42, '#639d9416'], [32, '#8bc0aa23'], [23, '#94bea756'],
      [15, '#ddb985'], [10, '#d9b684'], [5, '#f4d5a5']]) {
      for (const points of coastline) line(ctx, points, color, width);
    }
    for (const tile of this.geometry.tiles) terrain(ctx, tile, ...this.tiles.get(tile.id));
    for (const {edge, type} of this.geometry.ports) {
      const nearby = this.near.get(edge);
      if (nearby?.length === 1) port(ctx, type, ...this.edges.get(edge).map(node => this.nodes.get(node)), this.tiles.get(nearby[0]));
    }
  }
}

function symbol(ctx, type, x, y, size, color) {
  ctx.save();
  ctx.translate(x, y);
  ctx.scale(size / 30, size / 30);
  ctx.lineCap = 'round';
  ctx.lineJoin = 'round';
  switch (type) {
    case 0:
      fir(ctx, -4, 10, 24, color, color, color);
      fir(ctx, 7, 10, 17, color, color, color);
      break;
    case 1:
      for (const [xx, yy] of [[-10, -9], [2, -9], [-14, -2], [-2, -2], [5, -2], [-10, 5], [2, 5]]) {
        rounded(ctx, xx, yy, 10, 5, 1.1, color);
      }
      break;
    case 2: sheep(ctx, -2, 2, 1.25, color, color); break;
    case 3:
      grain(ctx, -2, 11, 24, color);
      grain(ctx, -8, 11, 15, color);
      break;
    case 4:
      mountain(ctx, -5, 8, 17, color, color, '#e8dcc77a');
      mountain(ctx, 7, 8, 12, color, color, '#e8dcc77a');
      break;
    case 'road':
      line(ctx, [[-10, 8], [9, -9]], color, 7);
      line(ctx, [[-10, 7], [9, -10]], '#e8dcc785', 1.3);
      break;
    case 'settlement': building(ctx, 0, 1, color, false); break;
    case 'city': building(ctx, 0, 4, color, true, .9); break;
    case 'dev': case 'cards':
      rounded(ctx, -7, -11, 15, 21, 3, color);
      rounded(ctx, -11, -8, 15, 21, 3, color, '#e8dcc7');
      if (type === 'dev') {
        polygon(ctx, [[-3.5, -3], [0, 2.5], [-3.5, 8], [-7, 2.5]], '#e8dcc7');
      } else {
        line(ctx, [[-7, 0], [0, 0]], '#e8dcc7', 1.6);
        line(ctx, [[-7, 4], [0, 4]], '#e8dcc7', 1.6);
      }
      break;
    case 'trade':
      line(ctx, [[-11, -5], [9, -5], [5, -9]], color, 2.2);
      line(ctx, [[11, 5], [-9, 5], [-5, 9]], color, 2.2);
      break;
    case 'bank':
      polygon(ctx, [[-11, -5], [0, -12], [11, -5]], color);
      for (const xx of [-7, 0, 7]) line(ctx, [[xx, -3], [xx, 7]], color, 3.2);
      line(ctx, [[-11, 9], [11, 9]], color, 2.4);
      break;
    case 'army':
      polygon(ctx, [[-8, -7], [0, -10], [8, -7], [7, 4], [0, 10], [-7, 4]], color);
      line(ctx, [[0, -5], [0, 5]], '#e8dcc7', 1.6);
      break;
    case 'point':
      polygon(ctx, [[0, -10], [3, -3], [10, -2], [5, 3], [6, 10], [0, 6], [-6, 10],
        [-5, 3], [-10, -2], [-3, -3]], color);
      break;
  }
  ctx.restore();
}

export function icon(type, color, size = 22) {
  const canvas = document.createElement('canvas');
  canvas.width = size * 2;
  canvas.height = size * 2;
  canvas.style.width = size + 'px';
  canvas.style.height = size + 'px';
  canvas.className = 'icon';
  canvas.setAttribute('aria-hidden', 'true');
  symbol(canvas.getContext('2d'), type, size, size, size * 2, color ?? RESOURCE_COLORS[type] ?? '#35594b');
  return canvas;
}
