// Draws the posters, backdrops, stills and service logos of catalogue.json.
//   node tools/store-shots/art.mjs      (needs Playwright with Chromium)
// The pictures are committed in images/, so this only runs when a title changes.
import { readFileSync, mkdirSync } from 'node:fs';
import { createRequire } from 'node:module';
import { fileURLToPath } from 'node:url';
import path from 'node:path';
const { chromium } = createRequire(import.meta.url)('playwright');

const here = path.dirname(fileURLToPath(import.meta.url));
const catalogue = JSON.parse(readFileSync(path.join(here, 'catalogue.json')));
const out = path.join(here, 'images');
mkdirSync(out, { recursive: true });

const random = seed => () => {
  seed = (seed + 0x6d2b79f5) | 0;
  let t = Math.imul(seed ^ (seed >>> 15), 1 | seed);
  t = (t + Math.imul(t ^ (t >>> 7), 61 | t)) ^ t;
  return ((t ^ (t >>> 14)) >>> 0) / 4294967296;
};
const range = n => [...Array(n).keys()];

// --- Pieces. Every one draws into a w x h box. ------------------------------
const sky = (p, w, h, stops = [0, 1, 2]) =>
  `<defs><linearGradient id="sky" x1="0" y1="0" x2="0" y2="1">${stops.map((c, i) =>
    `<stop offset="${i / (stops.length - 1)}" stop-color="${p[c]}"/>`).join('')}</linearGradient></defs>
   <rect width="${w}" height="${h}" fill="url(#sky)"/>`;
const stars = (r, w, h, n, color = '#fff') => range(n).map(() =>
  `<circle cx="${r() * w}" cy="${r() * h}" r="${0.6 + r() * 1.8}" fill="${color}" opacity="${0.25 + r() * 0.7}"/>`).join('');
const glow = (x, y, rad, color, id, strength = 0.9) =>
  `<defs><radialGradient id="${id}"><stop offset="0" stop-color="${color}" stop-opacity="${strength}"/><stop offset="1" stop-color="${color}" stop-opacity="0"/></radialGradient></defs>
   <circle cx="${x}" cy="${y}" r="${rad}" fill="url(#${id})"/>`;
const ridge = (r, w, h, y, rough, color, opacity = 1) => {
  const phase = r() * 9, k = 2 + r() * 2;
  const points = range(61).map(i => {
    const x = i / 60;
    const wave = Math.sin(x * k * 3.1 + phase) * 0.5 + Math.sin(x * k * 7.3 + phase * 2) * 0.28 + (r() - 0.5) * 0.3;
    return `${x * w},${y + wave * rough}`;
  });
  return `<polygon points="0,${h} ${points.join(' ')} ${w},${h}" fill="${color}" opacity="${opacity}"/>`;
};
const water = (r, w, h, y, color, light) =>
  `<rect y="${y}" width="${w}" height="${h - y}" fill="${color}"/>` + range(46).map(() => {
    const yy = y + Math.pow(r(), 1.4) * (h - y), ww = (20 + r() * 120) * (0.4 + (yy - y) / (h - y));
    return `<rect x="${w / 2 - ww / 2 + (r() - 0.5) * w * 0.5}" y="${yy}" width="${ww}" height="${1.5 + (yy - y) / (h - y) * 4}" rx="2" fill="${light}" opacity="${0.12 + r() * 0.4}"/>`;
  }).join('');
const pine = (x, y, s, color) => range(4).map(i =>
  `<polygon points="${x},${y - s * (1 - i * 0.18)} ${x - s * (0.14 + i * 0.07)},${y - s * (0.55 - i * 0.18)} ${x + s * (0.14 + i * 0.07)},${y - s * (0.55 - i * 0.18)}" fill="${color}"/>`).join('');

// --- One scene per title. cx, cy is where the subject sits. -----------------
const scenes = {
  harbour: (p, r, w, h, cx, cy, u) => sky(p, w, h, [0, 1, 2]) + stars(r, w, h * 0.4, 70) + glow(cx, cy, u * 3, p[3], 'g') +
    `<circle cx="${cx}" cy="${cy - u * 0.9}" r="${u * 0.55}" fill="${p[3]}"/>` +
    range(15).map(i => { const x = cx + (i - 7) * u * 0.42, t = u * (0.5 + r() * 1.5);
      return `<rect x="${x}" y="${cy + u - t}" width="${u * 0.36}" height="${t}" fill="${p[0]}" opacity=".88"/>` +
        range(4).map(k => r() > 0.35 ? `<rect x="${x + u * 0.1}" y="${cy + u - t + u * 0.12 + k * u * 0.28}" width="${u * 0.12}" height="${u * 0.1}" fill="${p[3]}"/>` : '').join(''); }).join('') +
    water(r, w, h, cy + u, p[0], p[2]) +
    `<g transform="translate(0 ${2 * (cy + u)}) scale(1 -1)" opacity=".28">${range(15).map(i => `<rect x="${cx + (i - 7) * u * 0.42}" y="${cy - r() * u * 0.6}" width="${u * 0.36}" height="${u * 1.6}" fill="${p[2]}"/>`).join('')}</g>`,
  planet: (p, r, w, h, cx, cy, u) => sky(p, w, h, [0, 0, 1]) + stars(r, w, h, 170) + glow(cx, cy, u * 3.2, p[2], 'g', 0.6) +
    `<defs><linearGradient id="pl" x1="0" y1="0" x2="1" y2="1"><stop offset="0" stop-color="${p[3]}"/><stop offset=".55" stop-color="${p[2]}"/><stop offset="1" stop-color="${p[0]}"/></linearGradient><clipPath id="front"><rect x="0" y="${cy}" width="${w}" height="${h}" transform="rotate(-18 ${cx} ${cy})"/></clipPath></defs>` +
    `<g fill="none" stroke="${p[3]}" transform="rotate(-18 ${cx} ${cy})">${[2.1, 2.3, 2.45].map((k, i) => `<ellipse cx="${cx}" cy="${cy}" rx="${u * k}" ry="${u * k * 0.22}" stroke-width="${[9, 3, 2][i]}" opacity=".6"/>`).join('')}</g>` +
    `<circle cx="${cx}" cy="${cy}" r="${u * 1.25}" fill="url(#pl)"/>` +
    `<g clip-path="url(#front)"><g fill="none" stroke="${p[3]}" transform="rotate(-18 ${cx} ${cy})">${[2.1, 2.3, 2.45].map((k, i) => `<ellipse cx="${cx}" cy="${cy}" rx="${u * k}" ry="${u * k * 0.22}" stroke-width="${[9, 3, 2][i]}"/>`).join('')}</g></g>` +
    `<path d="M${cx - u * 1.7} ${cy + u * 1.7} l${u * 0.5} -${u * 0.14} l-${u * 0.16} ${u * 0.2} z" fill="#fff"/>`,
  fox: (p, r, w, h, cx, cy, u) => sky([p[0], p[1], p[2]], w, h, [0, 0, 1]) + `<circle cx="${cx + u * 0.3}" cy="${cy - u * 0.6}" r="${u * 1.3}" fill="${p[0]}" opacity=".9"/>` +
    ridge(r, w, h, cy + u * 1.1, u * 0.35, p[1]) + ridge(r, w, h, cy + u * 1.5, u * 0.25, p[2], 0.75) +
    `<g transform="translate(${cx} ${cy})">` + [
      [[-1.3, 1.3], [-0.5, 0.1], [0.5, 1.3], p[2]], [[-0.5, 0.1], [0.7, 0.35], [0.5, 1.3], '#f5793b'], [[0.7, 0.35], [1.2, 1.3], [0.5, 1.3], p[3]],
      [[-1.3, 1.3], [-2.1, 0.2], [-0.9, 0.7], '#fff'], [[-2.1, 0.2], [-0.5, 0.1], [-0.9, 0.7], '#f5793b'],
      [[0.3, -0.5], [1.1, -0.35], [0.7, 0.35], '#ff9152'], [[0.3, -0.5], [0.7, 0.35], [-0.5, 0.1], p[2]], [[1.1, -0.35], [1.75, 0.05], [0.7, 0.35], '#fff'],
      [[0.3, -0.5], [0.35, -1.1], [0.72, -0.44], p[3]], [[0.75, -0.43], [0.95, -1.05], [1.1, -0.35], p[2]],
    ].map(([a, b, c, f]) => `<polygon points="${[a, b, c].map(q => q.map(v => v * u).join()).join(' ')}" fill="${f}"/>`).join('') + `</g>`,
  ferry: (p, r, w, h, cx, cy, u) => sky(p, w, h, [0, 1, 1]) + stars(r, w, h * 0.35, 40) + glow(cx, cy + u * 0.3, u * 2.8, p[3], 'g', 0.55) +
    water(r, w, h, cy + u * 0.8, p[0], p[3]) +
    `<g transform="translate(${cx} ${cy + u * 0.8})" fill="#04070d"><path d="M${-1.9 * u} ${-0.45 * u} H${2 * u} L${1.6 * u} ${0.2 * u} H${-1.6 * u} Z"/><rect x="${-1.5 * u}" y="${-0.85 * u}" width="${2.7 * u}" height="${0.42 * u}"/><rect x="${-1.1 * u}" y="${-1.2 * u}" width="${1.8 * u}" height="${0.36 * u}"/><rect x="${-0.5 * u}" y="${-1.8 * u}" width="${0.4 * u}" height="${0.62 * u}"/>` +
    range(11).map(i => `<rect x="${(-1.35 + i * 0.235) * u}" y="${-0.72 * u}" width="${0.12 * u}" height="${0.12 * u}" fill="${p[3]}"/>`).join('') + range(7).map(i => `<rect x="${(-0.98 + i * 0.24) * u}" y="${-1.08 * u}" width="${0.12 * u}" height="${0.1 * u}" fill="${p[3]}" opacity="${i === 4 ? 0.1 : 0.9}"/>`).join('') + `</g>` +
    range(5).map(i => `<ellipse cx="${cx - u * 0.3 + i * u * 0.35}" cy="${cy - u * (1.2 + i * 0.28)}" rx="${u * (0.25 + i * 0.13)}" ry="${u * (0.12 + i * 0.05)}" fill="${p[2]}" opacity="${0.35 - i * 0.05}"/>`).join(''),
  cafe: (p, r, w, h, cx, cy, u) => sky(p, w, h, [0, 0, 1]) + stars(r, w, h, 120) + `<circle cx="${cx}" cy="${h + u * 2.1}" r="${u * 4}" fill="${p[1]}"/><circle cx="${cx}" cy="${h + u * 2.3}" r="${u * 4}" fill="${p[2]}" opacity=".55"/>` +
    `<g transform="translate(${cx} ${cy}) rotate(-12)"><rect x="${-2.6 * u}" y="${-0.35 * u}" width="${1.2 * u}" height="${0.7 * u}" fill="${p[1]}" stroke="#fff" stroke-width="3"/><rect x="${1.4 * u}" y="${-0.35 * u}" width="${1.2 * u}" height="${0.7 * u}" fill="${p[1]}" stroke="#fff" stroke-width="3"/><rect x="${-1.5 * u}" y="${-0.06 * u}" width="${3 * u}" height="${0.12 * u}" fill="#fff"/>` +
    `<path d="M${-0.9 * u} ${-0.7 * u} H${0.9 * u} L${0.65 * u} ${0.9 * u} H${-0.65 * u} Z" fill="#fff"/><path d="M${-0.84 * u} ${-0.3 * u} H${0.84 * u} L${0.74 * u} ${0.35 * u} H${-0.74 * u} Z" fill="${p[2]}"/><path d="M${0.85 * u} ${-0.45 * u} q${0.7 * u} ${0.45 * u} ${-0.12 * u} ${0.95 * u}" fill="none" stroke="#fff" stroke-width="${0.16 * u}"/><rect x="${-1 * u}" y="${-0.85 * u}" width="${2 * u}" height="${0.2 * u}" rx="6" fill="${p[3]}"/></g>` +
    range(3).map(i => `<path d="M${cx - u * 0.1 + i * u * 0.35} ${cy - u * 1.1} q${u * 0.25} -${u * 0.3} 0 -${u * 0.6} t0 -${u * 0.6}" fill="none" stroke="${p[3]}" stroke-width="6" stroke-linecap="round" opacity=".7"/>`).join(''),
  mountains: (p, r, w, h, cx, cy, u) => sky([p[1], p[2], p[3]], w, h, [0, 1, 2]) + `<circle cx="${cx + u}" cy="${cy - u * 0.5}" r="${u * 0.7}" fill="${p[3]}"/>` +
    range(5).map(i => ridge(r, w, h, cy + u * (0.1 + i * 0.62), u * (0.75 - i * 0.07), [p[2], '#7fa8a3', p[1], '#35596b', p[0]][i], 0.95)).join('') +
    range(16).map(i => `<path d="M0 ${cy + u * (0.9 + i * 0.22)} q${w * 0.25} ${-u * 0.5 * Math.sin(i)} ${w * 0.5} 0 t${w * 0.5} 0" fill="none" stroke="${p[3]}" stroke-width="1.6" opacity=".26"/>`).join('') +
    `<path d="M${cx - u * 1.6} ${cy + u * 2.4} q${u * 0.8} -${u * 0.9} ${u * 1.5} -${u * 0.7} t${u * 1.3} -${u * 1.1}" fill="none" stroke="#c8553d" stroke-width="5" stroke-dasharray="14 11"/><circle cx="${cx + u * 1.2}" cy="${cy + u * 0.6}" r="9" fill="#c8553d"/>`,
  moth: (p, r, w, h, cx, cy, u) => sky(p, w, h, [0, 1, 0]) + glow(cx, cy, u * 3.3, p[3], 'g', 0.85) + `<g transform="translate(${cx} ${cy})">` +
    [-1, 1].map(s => `<g transform="scale(${s} 1)"><path d="M0 ${-0.3 * u} C${0.6 * u} ${-1.7 * u} ${2.1 * u} ${-1.5 * u} ${1.9 * u} ${-0.5 * u} C${1.8 * u} ${0.1 * u} ${0.8 * u} ${0.35 * u} 0 ${0.15 * u} Z" fill="${p[1]}"/><path d="M0 ${0.05 * u} C${0.9 * u} ${0.1 * u} ${1.5 * u} ${0.7 * u} ${1 * u} ${1.25 * u} C${0.7 * u} ${1.5 * u} ${0.2 * u} ${0.9 * u} 0 ${0.5 * u} Z" fill="${p[2]}"/><circle cx="${1.25 * u}" cy="${-0.65 * u}" r="${0.27 * u}" fill="${p[3]}"/><circle cx="${1.25 * u}" cy="${-0.65 * u}" r="${0.13 * u}" fill="${p[0]}"/><path d="M0 ${-0.5 * u} q${0.15 * u} ${-0.6 * u} ${0.55 * u} ${-0.75 * u}" fill="none" stroke="${p[0]}" stroke-width="5"/></g>`).join('') +
    `<ellipse rx="${0.17 * u}" ry="${0.62 * u}" cy="${0.05 * u}" fill="${p[0]}"/></g>` + stars(r, w, h, 60, p[3]),
  ridge: (p, r, w, h, cx, cy, u) => sky(p, w, h, [0, 1, 2]) + `<circle cx="${cx}" cy="${cy + u * 0.3}" r="${u * 1.15}" fill="${p[3]}"/>` +
    range(4).map(i => ridge(r, w, h, cy + u * (0.9 + i * 0.6), u * 0.42, ['#c4574a', '#87323f', '#5a2336', p[0]][i])).join('') +
    `<path transform="translate(${cx + u * 0.3} ${cy - u * 0.5})" d="M0 0 C${-0.5 * u} ${-0.5 * u} ${-1.2 * u} ${-0.5 * u} ${-1.7 * u} ${-0.15 * u} C${-1.1 * u} ${-0.25 * u} ${-0.5 * u} ${0.05 * u} ${-0.12 * u} ${0.28 * u} L${-0.05 * u} ${0.7 * u} L${0.15 * u} ${0.3 * u} C${0.6 * u} 0 ${1.1 * u} ${-0.35 * u} ${1.7 * u} ${-0.5 * u} C${1.1 * u} ${-0.6 * u} ${0.5 * u} ${-0.4 * u} ${0.14 * u} ${-0.05 * u} Z" fill="${p[0]}"/>`,
  antenna: (p, r, w, h, cx, cy, u) => sky(p, w, h, [0, 1, 2]) + range(7).map(i => `<circle cx="${cx}" cy="${cy - u}" r="${u * (0.35 + i * 0.5)}" fill="none" stroke="${p[3]}" stroke-width="3" opacity="${0.75 - i * 0.1}"/>`).join('') +
    ridge(r, w, h, cy + u * 1.9, u * 0.3, '#123338') + `<g stroke="${p[0]}" stroke-width="7" fill="none"><path d="M${cx} ${cy - u} L${cx - u * 0.6} ${cy + u * 2.1} M${cx} ${cy - u} L${cx + u * 0.6} ${cy + u * 2.1}"/>${range(6).map(i => `<path d="M${cx - u * 0.1 * (i + 1)} ${cy - u * 0.5 + i * u * 0.5} H${cx + u * 0.1 * (i + 1)} L${cx - u * 0.1 * (i + 2)} ${cy + i * u * 0.5}" stroke-width="4"/>`).join('')}</g><circle cx="${cx}" cy="${cy - u}" r="11" fill="#ff5d5d"/>` +
    range(9).map(i => `<rect y="${r() * h}" width="${w}" height="${2 + r() * 5}" fill="#fff" opacity=".07"/>`).join('') + ridge(r, w, h, cy + u * 2.5, u * 0.2, p[0]),
  lantern: (p, r, w, h, cx, cy, u) => sky(p, w, h, [0, 1, 2]) + stars(r, w, h * 0.6, 90) + range(13).map(i => { const s = 0.16 + r() * 0.3, x = r() * w, y = r() * h * 0.75; return glow(x, y, u * s * 2.4, p[3], 's' + i, 0.5) + `<rect x="${x - u * s / 2}" y="${y - u * s * 0.65}" width="${u * s}" height="${u * s * 1.3}" rx="${u * s * 0.3}" fill="${p[3]}" opacity=".85"/>`; }).join('') +
    glow(cx, cy, u * 3, p[3], 'g') + `<path d="M${cx - u * 0.75} ${cy - u} Q${cx} ${cy - u * 1.5} ${cx + u * 0.75} ${cy - u} L${cx + u * 0.55} ${cy + u} H${cx - u * 0.55} Z" fill="${p[3]}"/><path d="M${cx - u * 0.3} ${cy - u * 1.15} L${cx - u * 0.2} ${cy + u} M${cx + u * 0.3} ${cy - u * 1.15} L${cx + u * 0.2} ${cy + u}" stroke="${p[2]}" stroke-width="5"/><rect x="${cx - u * 0.6}" y="${cy + u * 0.92}" width="${u * 1.2}" height="${u * 0.14}" fill="${p[1]}"/>` + ridge(r, w, h, h * 0.9, u * 0.2, p[0]),
  comet: (p, r, w, h, cx, cy, u) => sky(p, w, h, [0, 1, 0]) + stars(r, w, h, 180) + `<defs><linearGradient id="tail" x1="0" y1="1" x2="1" y2="0"><stop offset="0" stop-color="${p[3]}"/><stop offset="1" stop-color="${p[2]}" stop-opacity="0"/></linearGradient></defs>` +
    range(5).map(i => `<path d="M${cx - u * 0.9} ${cy + u * 0.9} Q${cx + u * (0.4 + i * 0.1)} ${cy - u * (0.1 + i * 0.35)} ${w * (1 + i * 0.03)} ${-u + i * u * 0.55}" fill="none" stroke="url(#tail)" stroke-width="${u * (0.62 - i * 0.1)}" stroke-linecap="round" opacity="${0.34 + i * 0.06}"/>`).join('') + glow(cx - u * 0.9, cy + u * 0.9, u * 1.3, p[3], 'g') + `<circle cx="${cx - u * 0.9}" cy="${cy + u * 0.9}" r="${u * 0.38}" fill="#fff"/>` + ridge(r, w, h, h * 0.92, u * 0.25, p[0]),
  lighthouse: (p, r, w, h, cx, cy, u) => sky(p, w, h, [0, 1, 2]) + stars(r, w, h * 0.4, 60) + `<polygon points="${cx},${cy - u} ${-w * 0.2},${cy - u * 2.6} ${-w * 0.2},${cy - u * 0.6}" fill="${p[3]}" opacity=".32"/><polygon points="${cx},${cy - u} ${w * 1.2},${cy - u * 2} ${w * 1.2},${cy}" fill="${p[3]}" opacity=".32"/>` + water(r, w, h, cy + u * 1.7, p[1], '#fff') +
    `<path d="M${cx - u * 1.7} ${cy + u * 2.2} q${u * 0.6} -${u * 0.9} ${u * 1.5} -${u * 0.8} t${u * 1.9} ${u * 0.8} z" fill="${p[0]}"/><polygon points="${cx - u * 0.3},${cy - u * 0.7} ${cx + u * 0.3},${cy - u * 0.7} ${cx + u * 0.5},${cy + u * 1.6} ${cx - u * 0.5},${cy + u * 1.6}" fill="#f7f3ea"/>` + range(3).map(i => `<polygon points="${cx - u * (0.35 + i * 0.065)},${cy - u * 0.2 + i * u * 0.66} ${cx + u * (0.35 + i * 0.065)},${cy - u * 0.2 + i * u * 0.66} ${cx + u * (0.385 + i * 0.065)},${cy + u * 0.13 + i * u * 0.66} ${cx - u * (0.385 + i * 0.065)},${cy + u * 0.13 + i * u * 0.66}" fill="#d1495b"/>`).join('') +
    `<rect x="${cx - u * 0.25}" y="${cy - u * 1.2}" width="${u * 0.5}" height="${u * 0.5}" fill="${p[3]}"/><polygon points="${cx - u * 0.36},${cy - u * 1.2} ${cx + u * 0.36},${cy - u * 1.2} ${cx},${cy - u * 1.6}" fill="${p[0]}"/>` + glow(cx, cy - u, u * 1.2, p[3], 'g', 0.8),
  pines: (p, r, w, h, cx, cy, u) => sky([p[1], p[2], p[3]], w, h, [0, 1, 2]) + ridge(r, w, h, cy, u * 0.6, p[1], 0.5) + range(26).map(i => pine(i / 25 * w, cy + u * 1.1 + r() * u * 0.2, u * (0.9 + r() * 0.5), '#6f8ea8')).join('') + `<rect y="${cy + u}" width="${w}" height="${h}" fill="#eaf1f6"/>` +
    range(11).map(i => pine(r() * w, cy + u * (1.5 + r() * 0.5), u * (1.5 + r() * 0.9), p[0])).join('') + ridge(r, w, h, cy + u * 2, u * 0.16, '#fff') + `<g fill="#c1121f"><circle cx="${cx}" cy="${cy + u * 1.62}" r="${u * 0.09}"/><rect x="${cx - u * 0.1}" y="${cy + u * 1.7}" width="${u * 0.2}" height="${u * 0.36}" rx="5"/></g>` + stars(r, w, h, 130),
  motel: (p, r, w, h, cx, cy, u) => sky(p, w, h, [0, 1, 2]) + `<circle cx="${cx}" cy="${cy + u * 0.9}" r="${u * 1.5}" fill="${p[3]}"/>` + ridge(r, w, h, cy + u * 1.3, u * 0.2, '#8a2f3c') + `<rect y="${cy + u * 1.7}" width="${w}" height="${h}" fill="${p[0]}"/><g fill="#160710"><rect x="${cx - u * 2.2}" y="${cy + u * 1.05}" width="${u * 3}" height="${u * 0.75}"/><rect x="${cx + u * 1.3}" y="${cy - u * 0.9}" width="${u * 0.12}" height="${u * 2.7}"/><rect x="${cx + u * 0.75}" y="${cy - u * 1.4}" width="${u * 1.2}" height="${u * 0.75}" rx="8"/></g>` +
    `<text x="${cx + u * 1.35}" y="${cy - u * 0.9}" font-family="sans-serif" font-weight="800" font-size="${u * 0.34}" fill="${p[3]}" text-anchor="middle">MOTEL</text>` + range(6).map(i => `<rect x="${cx - u * 2.05 + i * u * 0.48}" y="${cy + u * 1.25}" width="${u * 0.24}" height="${u * 0.3}" fill="${i === 3 ? p[3] : '#4a1a29'}"/>`).join(''),
  road: (p, r, w, h, cx, cy, u) => sky(p, w, h, [0, 1, 2, 3]) + stars(r, w, h * 0.35, 60) + ridge(r, w, h, cy + u * 0.5, u * 0.5, p[1]) + ridge(r, w, h, cy + u * 0.9, u * 0.2, '#1d2b4f') + `<rect y="${cy + u}" width="${w}" height="${h}" fill="${p[0]}"/><polygon points="${cx - u * 0.06},${cy + u} ${cx + u * 0.06},${cy + u} ${cx + w * 0.5},${h} ${cx - w * 0.5},${h}" fill="#26324f"/>` + range(7).map(i => { const t = Math.pow((i + 1) / 7, 2.2), y = cy + u + t * (h - cy - u); return `<rect x="${cx - 1 - t * 6}" y="${y}" width="${2 + t * 12}" height="${4 + t * 60}" fill="${p[3]}"/>`; }).join('') +
    glow(cx + u * 0.3, cy + u * 1.35, u * 0.8, p[3], 'g') + `<rect x="${cx + u * 0.1}" y="${cy + u * 1.25}" width="${u * 0.42}" height="${u * 0.24}" rx="6" fill="#0a0f1d"/><circle cx="${cx + u * 0.16}" cy="${cy + u * 1.38}" r="5" fill="#ff4d4d"/><circle cx="${cx + u * 0.46}" cy="${cy + u * 1.38}" r="5" fill="#ff4d4d"/>`,
  greenhouse: (p, r, w, h, cx, cy, u) => sky(p, w, h, [0, 1, 0]) + glow(cx, cy + u * 0.4, u * 3.2, p[2], 'g', 0.75) + `<path d="M${cx - u * 1.7} ${cy + u * 1.8} V${cy} Q${cx} ${cy - u * 2.3} ${cx + u * 1.7} ${cy} V${cy + u * 1.8} Z" fill="${p[3]}" opacity=".82"/>` + range(17).map(() => { const x = cx + (r() - 0.5) * u * 3, t = u * (0.5 + r() * 1.5), b = (r() - 0.5) * u * 0.7; return `<path d="M${x} ${cy + u * 1.8} q${b} -${t / 2} ${b / 2} -${t}" fill="none" stroke="${p[1]}" stroke-width="6"/>` + range(4).map(k => `<ellipse cx="${x + b * 0.5 + (k % 2 ? 1 : -1) * u * 0.13}" cy="${cy + u * 1.8 - t * (0.35 + k * 0.2)}" rx="${u * 0.19}" ry="${u * 0.075}" transform="rotate(${k % 2 ? -30 : 30} ${x + b * 0.5} ${cy + u * 1.8 - t * (0.35 + k * 0.2)})" fill="${k % 2 ? p[1] : '#1f7a43'}"/>`).join(''); }).join('') +
    `<g stroke="${p[0]}" stroke-width="5" fill="none"><path d="M${cx - u * 1.7} ${cy + u * 1.8} V${cy} Q${cx} ${cy - u * 2.3} ${cx + u * 1.7} ${cy} V${cy + u * 1.8} M${cx} ${cy - u * 1.15} V${cy + u * 1.8} M${cx - u * 0.85} ${cy - u * 0.85} V${cy + u * 1.8} M${cx + u * 0.85} ${cy - u * 0.85} V${cy + u * 1.8} M${cx - u * 1.7} ${cy + u * 0.3} H${cx + u * 1.7}"/></g><rect y="${cy + u * 1.8}" width="${w}" height="${h}" fill="${p[0]}"/>`,
  theatre: (p, r, w, h, cx, cy, u) => `<rect width="${w}" height="${h}" fill="${p[0]}"/><polygon points="${cx - u * 0.3},0 ${cx + u * 0.3},0 ${cx + u * 1.6},${cy + u * 2} ${cx - u * 1.6},${cy + u * 2}" fill="${p[3]}" opacity=".35"/><ellipse cx="${cx}" cy="${cy + u * 2}" rx="${u * 1.6}" ry="${u * 0.32}" fill="${p[3]}"/>` + [-1, 1].map(s => range(6).map(i => `<path d="M${cx + s * (w * 0.5 - i * u * 0.3)} 0 q${-s * u * 0.25} ${h * 0.5} ${s * u * 0.1} ${h} h${s * u * 0.3} V0 Z" fill="${i % 2 ? p[1] : p[2]}"/>`).join('')).join('') +
    `<path d="M${cx - u * 0.45} ${cy + u * 1.9} Q${cx - u * 0.55} ${cy} ${cx} ${cy - u * 0.2} Q${cx + u * 0.55} ${cy} ${cx + u * 0.45} ${cy + u * 1.9} q-${u * 0.11} -${u * 0.2} -${u * 0.22} 0 t-${u * 0.23} 0 t-${u * 0.22} 0 t-${u * 0.23} 0" fill="#fff" opacity=".88"/><circle cx="${cx - u * 0.15}" cy="${cy + u * 0.3}" r="6" fill="${p[0]}"/><circle cx="${cx + u * 0.15}" cy="${cy + u * 0.3}" r="6" fill="${p[0]}"/>`,
  clock: (p, r, w, h, cx, cy, u) => sky(p, w, h, [0, 1, 2]) + range(3).map(i => `<circle cx="${cx}" cy="${cy}" r="${u * (2.5 - i * 0.35)}" fill="#fff" opacity=".16"/>`).join('') + `<circle cx="${cx}" cy="${cy}" r="${u * 1.45}" fill="#fff" stroke="${p[3]}" stroke-width="${u * 0.14}"/>` + range(12).map(i => `<rect x="${cx - 4}" y="${cy - u * 1.25}" width="8" height="${u * (i % 3 ? 0.12 : 0.24)}" fill="${p[3]}" transform="rotate(${i * 30} ${cx} ${cy})"/>`).join('') +
    `<g stroke-linecap="round" stroke="${p[3]}"><path d="M${cx} ${cy} L${cx - u * 0.45} ${cy - u * 0.5}" stroke-width="${u * 0.13}"/><path d="M${cx} ${cy} L${cx + u * 0.2} ${cy - u * 0.98}" stroke-width="${u * 0.09}"/></g><path d="M${cx - u * 0.05} ${cy + u * 0.55} q-${u * 0.3} -${u * 0.35} 0 -${u * 0.25} q${u * 0.3} -${u * 0.1} 0 ${u * 0.25}" fill="${p[2]}"/>` + ridge(r, w, h, cy + u * 2.4, u * 0.2, p[3]),
  robots: (p, r, w, h, cx, cy, u) => sky([p[1], p[2], p[3]], w, h, [0, 1, 2]) + `<circle cx="${cx - u}" cy="${cy - u * 0.2}" r="${u * 0.8}" fill="${p[3]}"/>` + ridge(r, w, h, cy + u, u * 0.15, '#c79a3b') + [[-1.5, 0.5], [1.6, 0.62], [0.2, 1]].map(([x, s]) => `<g transform="translate(${cx + x * u} ${cy + u * (1.1 + s * 0.6)}) scale(${s})" fill="${p[0]}"><rect x="${-0.5 * u}" y="${-1.7 * u}" width="${u}" height="${u}" rx="14"/><rect x="${-0.33 * u}" y="${-2.3 * u}" width="${0.66 * u}" height="${0.48 * u}" rx="10"/><rect x="${-0.04 * u}" y="${-2.6 * u}" width="${0.08 * u}" height="${0.3 * u}"/><rect x="${-0.4 * u}" y="${-0.8 * u}" width="${0.24 * u}" height="${0.9 * u}"/><rect x="${0.16 * u}" y="${-0.8 * u}" width="${0.24 * u}" height="${0.9 * u}"/><rect x="${-0.78 * u}" y="${-1.6 * u}" width="${0.2 * u}" height="${1.1 * u}" rx="8"/><rect x="${0.58 * u}" y="${-1.6 * u}" width="${0.2 * u}" height="${1.1 * u}" rx="8"/><circle cx="${-0.13 * u}" cy="${-2.07 * u}" r="${0.06 * u}" fill="${p[2]}"/><circle cx="${0.13 * u}" cy="${-2.07 * u}" r="${0.06 * u}" fill="${p[2]}"/></g>`).join('') +
    range(170).map(() => { const y = cy + u * 1.5 + r() * (h - cy - u * 1.5), x = r() * w; return `<path d="M${x} ${y + 30} q4 -26 ${(r() - 0.5) * 22} -52" stroke="${r() > 0.5 ? p[2] : '#a67c2d'}" stroke-width="4" fill="none"/>`; }).join(''),
  cake: (p, r, w, h, cx, cy, u) => sky(p, w, h, [0, 0, 1]) + range(50).map(() => `<rect x="${r() * w}" y="${r() * h}" width="16" height="6" rx="3" fill="${p[1 + Math.floor(r() * 3)]}" opacity=".7" transform="rotate(${r() * 180} ${r() * w} ${r() * h})"/>`).join('') + [[1.7, 1.1, 0.75, p[2]], [1.25, 0.4, 0.72, '#fff'], [0.8, -0.25, 0.68, p[3]]].map(([ww, y, hh, c]) => `<rect x="${cx - ww * u}" y="${cy + y * u}" width="${2 * ww * u}" height="${hh * u}" rx="10" fill="${c}"/>` + range(Math.round(ww * 6)).map(i => `<circle cx="${cx - ww * u + (i + 0.5) * (2 * ww * u / Math.round(ww * 6))}" cy="${cy + y * u + 4}" r="${ww * u / Math.round(ww * 6)}" fill="${p[1]}"/>`).join('')).join('') +
    `<rect x="${cx - u * 2.1}" y="${cy + u * 1.85}" width="${u * 4.2}" height="${u * 0.14}" rx="8" fill="${p[3]}"/><circle cx="${cx}" cy="${cy + u * 0.77}" r="${u * 0.24}" fill="none" stroke="${p[3]}" stroke-width="7"/>${range(4).map(i => `<rect x="${cx - 3}" y="${cy + u * 0.46}" width="6" height="${u * 0.62}" fill="${p[3]}" transform="rotate(${i * 45} ${cx} ${cy + u * 0.77})"/>`).join('')}<circle cx="${cx}" cy="${cy - u * 0.5}" r="${u * 0.17}" fill="#d90429"/>`,
  flags: (p, r, w, h, cx, cy, u) => sky(p, w, h, [0, 1, 2]) + ridge(r, w, h, cy + u * 1.4, u * 0.3, p[1]) + [[-1.15, -1], [1.15, 1]].map(([x, s]) => `<g transform="translate(${cx + x * u} ${cy + u * 1.5}) scale(${s} 1)"><rect x="${-0.35 * u}" y="0" width="${0.7 * u}" height="${h}" fill="${p[0]}"/><circle cy="${-1.15 * u}" r="${0.17 * u}" fill="${p[0]}"/><path d="M${-0.2 * u} 0 V${-0.9 * u} H${0.2 * u} V0 Z" fill="${p[0]}"/><path d="M0 ${-0.8 * u} L${0.75 * u} ${-1.6 * u} M0 ${-0.8 * u} L${0.85 * u} ${-0.5 * u}" stroke="${p[0]}" stroke-width="${0.1 * u}"/><g transform="translate(${0.75 * u} ${-1.6 * u}) rotate(-20)"><path d="M0 0 h${0.55 * u} v${-0.55 * u} h${-0.55 * u} Z" fill="${p[3]}"/><path d="M0 0 h${0.55 * u} l${-0.55 * u} ${-0.55 * u} Z" fill="#fff"/></g><g transform="translate(${0.85 * u} ${-0.5 * u}) rotate(10)"><path d="M0 0 h${0.55 * u} v${0.55 * u} h${-0.55 * u} Z" fill="${p[3]}"/><path d="M0 0 h${0.55 * u} l${-0.55 * u} ${0.55 * u} Z" fill="#fff"/></g></g>`).join(''),
};

const svg = (title, w, h, seed, { text = false, shift = 0, zoom = 1 } = {}) => {
  const r = random(title.id * 97 + seed);
  const u = Math.min(w, h * 0.85) * 0.19 * zoom;
  const cx = w * (0.5 + shift), cy = h * (text ? 0.36 : 0.42);
  const body = scenes[title.scene](title.palette, r, w, h, cx, cy, u);
  return `<svg xmlns="http://www.w3.org/2000/svg" width="${w}" height="${h}" viewBox="0 0 ${w} ${h}">${body}</svg>`;
};
const html = (title, w, h, seed, options = {}) => `<style>*{margin:0}body{width:${w}px;height:${h}px;overflow:hidden;position:relative}
  .shade{position:absolute;inset:55% 0 0;background:linear-gradient(transparent,#000000c8 70%)}
  .grain{position:absolute;inset:0;opacity:.13;mix-blend-mode:overlay}
  h1{position:absolute;left:36px;right:36px;bottom:52px;color:#fff;text-align:center;text-wrap:balance;line-height:1.04;letter-spacing:.01em;
     font:${title.type === 'tv' ? '800' : '700'} ${title.name.length > 20 ? 62 : 74}px ${title.type === 'tv' ? "'DejaVu Sans Condensed','DejaVu Sans'" : "'DejaVu Serif'"};text-shadow:0 3px 18px #0009}</style>
  <body>${svg(title, w, h, seed, options)}
  <svg class="grain" width="${w}" height="${h}"><filter id="n"><feTurbulence baseFrequency=".8" numOctaves="2"/></filter><rect width="100%" height="100%" filter="url(#n)"/></svg>
  ${options.text ? `<div class="shade"></div><h1>${title.name}</h1>` : ''}</body>`;

const browser = await chromium.launch();
const page = await browser.newPage();
const shoot = async (content, w, h, file) => {
  await page.setViewportSize({ width: w, height: h });
  await page.setContent(content);
  await page.screenshot({ path: path.join(out, file), ...(file.endsWith('jpg') ? { type: 'jpeg', quality: 80 } : {}) });
};
const only = process.argv[2];
for (const title of catalogue.titles) {
  if (only && !title.slug.includes(only)) continue;
  await shoot(html(title, 600, 900, 1, { text: true }), 600, 900, `${title.slug}-poster.jpg`);
  await shoot(html(title, 1280, 720, 2), 1280, 720, `${title.slug}-backdrop.jpg`);
  if (title.type === 'tv') for (const n of [1, 2, 3, 4]) {
    await shoot(html(title, 640, 360, 10 + n, { shift: [-0.22, 0.2, 0, 0.3][n - 1], zoom: [1.5, 1.15, 2.1, 1.7][n - 1] }), 640, 360, `${title.slug}-still-${n}.jpg`);
  }
}
for (const s of catalogue.services) {
  await shoot(`<body style="margin:0;width:200px;height:200px;display:grid;place-items:center;background:linear-gradient(135deg,${s.colors});color:#fff;font:800 120px 'DejaVu Sans'">${s.art}</body>`, 200, 200, `service-${s.id}.jpg`);
}
await browser.close();
