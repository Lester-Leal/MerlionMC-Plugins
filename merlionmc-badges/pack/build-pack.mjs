// Builds the MerlionMC badge icon pack: one 16x16 pixel icon per badge (the dashboard's hexagon emblem in its colours,
// with its symbol), drawn here as pixel art, mapped to private-use characters in the font "merlionmc:badges".
// Output: orchestrator/assets/plugins/merlionmc-badges.zip (MerlionMC serves it and writes its SHA-1 into badges.yml).
// Run: node pack/build-pack.mjs
import { deflateSync } from "node:zlib";
import { createHash } from "node:crypto";
import { mkdirSync, writeFileSync, readFileSync, rmSync } from "node:fs";

import { dirname, join } from "node:path";
import { fileURLToPath } from "node:url";

const here = dirname(fileURLToPath(import.meta.url));
const out = join(here, "..", "..", "..", "orchestrator", "assets", "plugins");
const stage = join(here, "build");

// Same order as Glyphs.java: badge id -> U+E100, U+E101, ...
// Colours from web/src/components/badges.tsx (c1 light, c2 main, c3 deep).
const BADGES = [
  ["staff", "#8ff8c4", "#22c08a", "#0c5a46", "shield"],
  ["founding", "#8ff8c4", "#1fd67a", "#0a6b43", "star"],
  ["early", "#8af2e7", "#12c2b0", "#0b6b63", "rocket"],
  ["creator", "#dcd0ff", "#9b7bff", "#4b34b0", "play"],
  ["champion", "#ffe7a3", "#f2b632", "#7a4d06", "trophy"],
  ["bughunter", "#ffc1b6", "#ff7a66", "#8f2f25", "bug"],
  ["veteran1y", "#a8e4ff", "#2fb8f0", "#0e5a80", "hourglass"],
  ["veteran6m", "#a8e4ff", "#2fb8f0", "#0e5a80", "hourglass"],
  ["veteran3m", "#a8e4ff", "#2fb8f0", "#0e5a80", "hourglass"],
  ["supporter", "#ffd4a3", "#f5973d", "#9e4e0d", "heart"],
  ["upvoter", "#ffc4e0", "#ff5fae", "#9c1f60", "arrow"],
  ["booster", "#fde0ff", "#f47fff", "#9c2bb0", "gem"],
  ["booster3m", "#e6ddff", "#8b5cff", "#3e1fa3", "gem"],
  ["booster6m", "#fff4c2", "#ffc933", "#9a6400", "gem"],
  ["booster1y", "#ffffff", "#8ee8ff", "#1d6f85", "gem"],
];

// 8x8 symbols, drawn in the light colour inside the emblem. '#' = pixel.
const SYMBOLS = {
  star: ["...##...", "...##...", "########", ".######.", "..####..", ".######.", ".##..##.", "##....##"],
  rocket: ["...##...", "..####..", "..#..#..", "..####..", "..####..", ".######.", "##.##.##", "...##..."],
  play: ["..#.....", "..##....", "..###...", "..####..", "..####..", "..###...", "..##....", "..#....."],
  heart: [".##..##.", "########", "########", "########", ".######.", "..####..", "...##...", "........"],
  shield: [".######.", "########", "######.#", "##.##.##", "###..###", ".######.", "..####..", "...##..."],
  bug: [".#....#.", "..####..", ".######.", "##.##.##", ".######.", "##.##.##", ".######.", "..#..#.."],
  trophy: ["########", "#.####.#", "#.####.#", ".######.", "..####..", "...##...", "..####..", ".######."],
  arrow: ["...##...", "..####..", ".######.", "########", "..####..", "..####..", "..####..", "..####.."],
  hourglass: ["########", ".######.", "..####..", "...##...", "...##...", "..#..#..", ".######.", "########"],
  gem: ["........", ".######.", "########", "########", ".######.", "..####..", "...##...", "........"],
};

// Pointy-top hexagon in 16x16: [first, last] column filled on each row.
const HEX = [[6, 9], [4, 11], [2, 13], [1, 14], [1, 14], [1, 14], [1, 14], [1, 14], [1, 14], [1, 14], [1, 14], [1, 14], [1, 14], [2, 13], [4, 11], [6, 9]];
const inHex = (x, y) => y >= 0 && y < 16 && x >= HEX[y][0] && x <= HEX[y][1];

const rgb = (hex) => [1, 3, 5].map((i) => parseInt(hex.slice(i, i + 2), 16));
const mix = (a, b, t) => a.map((v, i) => Math.round(v + (b[i] - v) * t));

function icon([, c1, c2, c3, symbol]) {
  const L = rgb(c1), M = rgb(c2), D = rgb(c3);
  const inner = mix([7, 26, 33], M, 0.28); // the emblem's dark centre, tinted with the badge colour
  const px = Array.from({ length: 16 }, () => Array(16).fill(null));
  for (let y = 0; y < 16; y++)
    for (let x = 0; x < 16; x++) {
      if (!inHex(x, y)) continue;
      const edge = !inHex(x - 1, y) || !inHex(x + 1, y) || !inHex(x, y - 1) || !inHex(x, y + 1);
      // Rim: light at the top, deep at the bottom, like the emblem's gradient frame.
      px[y][x] = edge ? (y < 6 ? L : y < 11 ? M : D) : inner;
    }
  SYMBOLS[symbol].forEach((row, y) => [...row].forEach((ch, x) => { if (ch === "#") px[y + 4][x + 4] = L; }));
  return px;
}

// Minimal PNG writer (RGBA, no filtering).
const CRC = Array.from({ length: 256 }, (_, n) => { let c = n; for (let k = 0; k < 8; k++) c = c & 1 ? 0xedb88320 ^ (c >>> 1) : c >>> 1; return c >>> 0; });
const crc32 = (buf) => { let c = 0xffffffff; for (const b of buf) c = CRC[(c ^ b) & 0xff] ^ (c >>> 8); return (c ^ 0xffffffff) >>> 0; };
function chunk(type, data) {
  const len = Buffer.alloc(4); len.writeUInt32BE(data.length);
  const td = Buffer.concat([Buffer.from(type), data]);
  const crc = Buffer.alloc(4); crc.writeUInt32BE(crc32(td));
  return Buffer.concat([len, td, crc]);
}
function png(width, height, pixel) {
  const raw = Buffer.alloc((width * 4 + 1) * height);
  for (let y = 0; y < height; y++) {
    raw[y * (width * 4 + 1)] = 0;
    for (let x = 0; x < width; x++) {
      const p = pixel(x, y);
      const o = y * (width * 4 + 1) + 1 + x * 4;
      if (p) { raw[o] = p[0]; raw[o + 1] = p[1]; raw[o + 2] = p[2]; raw[o + 3] = 255; }
    }
  }
  const ihdr = Buffer.alloc(13);
  ihdr.writeUInt32BE(width, 0); ihdr.writeUInt32BE(height, 4); ihdr[8] = 8; ihdr[9] = 6;
  return Buffer.concat([Buffer.from([137, 80, 78, 71, 13, 10, 26, 10]), chunk("IHDR", ihdr), chunk("IDAT", deflateSync(raw)), chunk("IEND", Buffer.alloc(0))]);
}

const icons = BADGES.map(icon);

// The STAFF pill shown before staff members' chat messages (U+E200): 24x8, drawn at 2x for a crisp 48x16 image.
// Staff green like the emblem: deep fill, bright rim, light letters in a 3x5 pixel font.
const LETTERS = {
  S: ["###", "#..", "###", "..#", "###"],
  T: ["###", ".#.", ".#.", ".#.", ".#."],
  A: [".#.", "#.#", "###", "#.#", "#.#"],
  F: ["###", "#..", "##.", "#..", "#.."],
};
function staffPill() {
  const [, c1, c2, c3] = BADGES.find(([id]) => id === "staff");
  const L = rgb(c1), M = rgb(c2), D = rgb(c3);
  const W = 24, H = 8;
  const px = Array.from({ length: H }, (_, y) => Array.from({ length: W }, (_, x) => {
    const corner = (x === 0 || x === W - 1) && (y === 0 || y === H - 1);
    if (corner) return null;
    const rim = x === 0 || x === W - 1 || y === 0 || y === H - 1;
    return rim ? (y === 0 ? L : M) : D;
  }));
  let x0 = 3;
  for (const ch of "STAFF") {
    LETTERS[ch].forEach((row, y) => [...row].forEach((c, x) => { if (c === "#") px[y + 2][x0 + x] = L; }));
    x0 += 4;
  }
  return { W, H, px };
}
const pill = staffPill();
const chars = BADGES.map((_, i) => String.fromCodePoint(0xe100 + i)).join("");

rmSync(stage, { recursive: true, force: true });
mkdirSync(join(stage, "assets", "merlionmc", "font"), { recursive: true });
mkdirSync(join(stage, "assets", "merlionmc", "textures", "font"), { recursive: true });
// All icons in one strip; the font maps each 16x16 cell to one character.
writeFileSync(join(stage, "assets", "merlionmc", "textures", "font", "badges.png"), png(16 * icons.length, 16, (x, y) => icons[Math.floor(x / 16)][y][x % 16]));
writeFileSync(join(stage, "assets", "merlionmc", "textures", "font", "staff.png"), png(pill.W * 2, pill.H * 2, (x, y) => pill.px[Math.floor(y / 2)][Math.floor(x / 2)]));
// height 8 / ascent 7: the size and baseline of a capital letter, so icons and the pill sit on the text's line.
writeFileSync(join(stage, "assets", "merlionmc", "font", "badges.json"), JSON.stringify({ providers: [
  { type: "bitmap", file: "merlionmc:font/badges.png", height: 8, ascent: 7, chars: [chars] },
  { type: "bitmap", file: "merlionmc:font/staff.png", height: 8, ascent: 7, chars: [""] },
] }, null, 2));
// Accepted by every client from 1.19.4 (format 13) up; newer clients read min_format / max_format.
writeFileSync(join(stage, "pack.mcmeta"), JSON.stringify({ pack: { pack_format: 13, supported_formats: { min_inclusive: 13, max_inclusive: 999 }, min_format: 13, max_format: 999, description: "MerlionMC badges" } }, null, 2));
// Every icon at 8x size, for reviewing the art.
writeFileSync(join(here, "preview.png"), png(16 * icons.length * 8 + (icons.length - 1) * 16, 16 * 8, (x, y) => {
  const cell = 16 * 8 + 16, i = Math.floor(x / cell), lx = x % cell;
  return lx >= 128 ? null : icons[i]?.[Math.floor(y / 8)][Math.floor(lx / 8)];
}));

// The zip is written here: Windows' Compress-Archive stores paths with backslashes, which Minecraft doesn't read as
// folders (the pack then loads but is empty). Stored (uncompressed) entries, forward slashes, a fixed date so the same
// icons always give the same SHA-1 and clients keep their cached copy.
function zipFiles(files) {
  const locals = [], centrals = [];
  let offset = 0;
  for (const [name, data] of files) {
    const n = Buffer.from(name, "utf8"), crc = crc32(data);
    const head = Buffer.alloc(30);
    head.writeUInt32LE(0x04034b50, 0); head.writeUInt16LE(20, 4); head.writeUInt16LE(0x0800, 6); head.writeUInt16LE(0, 8);
    head.writeUInt16LE(0, 10); head.writeUInt16LE(0x21, 12); // 1980-01-01
    head.writeUInt32LE(crc, 14); head.writeUInt32LE(data.length, 18); head.writeUInt32LE(data.length, 22); head.writeUInt16LE(n.length, 26);
    locals.push(head, n, data);
    const cen = Buffer.alloc(46);
    cen.writeUInt32LE(0x02014b50, 0); cen.writeUInt16LE(20, 4); cen.writeUInt16LE(20, 6); cen.writeUInt16LE(0x0800, 8);
    cen.writeUInt16LE(0, 12); cen.writeUInt16LE(0x21, 14);
    cen.writeUInt32LE(crc, 16); cen.writeUInt32LE(data.length, 20); cen.writeUInt32LE(data.length, 24); cen.writeUInt16LE(n.length, 28);
    cen.writeUInt32LE(offset, 42);
    centrals.push(cen, n);
    offset += 30 + n.length + data.length;
  }
  const central = Buffer.concat(centrals);
  const end = Buffer.alloc(22);
  end.writeUInt32LE(0x06054b50, 0); end.writeUInt16LE(files.length, 8); end.writeUInt16LE(files.length, 10);
  end.writeUInt32LE(central.length, 12); end.writeUInt32LE(offset, 16);
  return Buffer.concat([...locals, central, end]);
}

mkdirSync(out, { recursive: true });
const zip = join(out, "merlionmc-badges.zip");
const entries = ["pack.mcmeta", "assets/merlionmc/font/badges.json", "assets/merlionmc/textures/font/badges.png", "assets/merlionmc/textures/font/staff.png"];
writeFileSync(zip, zipFiles(entries.map((name) => [name, readFileSync(join(stage, ...name.split("/")))])));
const sha1 = createHash("sha1").update(readFileSync(zip)).digest("hex");
writeFileSync(join(here, "pack.sha1"), sha1 + "\n");
console.log(zip + "\nsha1 " + sha1 + "\n" + icons.length + " icons");
