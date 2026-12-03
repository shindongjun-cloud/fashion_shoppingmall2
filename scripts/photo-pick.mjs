// 데모 상품 사진 고르기 (Unsplash 실사진)
// 키: 저장소 맨 위 .env 의 UNSPLASH_ACCESS_KEY (사진을 고를 때만 필요, 앱 실행에는 필요 없음)
//
//   node scripts/photo-pick.mjs search <작업폴더>   → 카테고리마다 후보를 모아 <작업폴더>/candidates.json + 확인용 모음 HTML
//                                                    (시간당 50번 한도: 다 쓰면 기다렸다가 이어서. 끊겨도 다시 돌리면 이어서 해요)
//   (사람/Claude가 모음을 눈으로 보고 <작업폴더>/picks.txt 작성: 아래 readPicks 설명)
//   node scripts/photo-pick.mjs group <작업폴더>    → picks-single.txt(사진 1장 = 상품 1개)를 컬러 2~4개 묶음으로 picks.txt에
//   node scripts/photo-pick.mjs build <작업폴더>    → backend/src/main/resources/demo/products.json
//   node scripts/photo-pick.mjs track <작업폴더>    → 고른 사진마다 Unsplash에 "사용함" 신호 (API 가이드라인, 한도 때문에 오래 걸려요)
//
// Unsplash 라이선스(검증 필요): 상업·비상업 무료. API로 쓸 때는 사진 주소를 그대로 걸어 쓰고(파일 보관 X),
// 작가 + Unsplash 출처를 표시해요 (상세 화면 사진 아래).
import fs from 'node:fs';
import path from 'node:path';
import { fileURLToPath } from 'node:url';

const ROOT = path.resolve(path.dirname(fileURLToPath(import.meta.url)), '..');
const OUT = path.join(ROOT, 'backend', 'src', 'main', 'resources', 'demo', 'products.json');
const UTM = 'utm_source=portfolio_fashion_demo&utm_medium=referral';   // 출처 링크에 붙이라는 가이드라인
const QUERIES_PER_CATEGORY = 2;   // 한도(시간당 50번) 때문에 카테고리당 2번 × 30장

// ---------------------------------------------------------------- 카테고리 (사용자 결정 2026-12-03)
// size: TOP(S~XL) | BOTTOM(28~36) | SHOES(250~280) | FREE,  notice: CLOTHING | SHOES | BAG | ACCESSORY
export const CATEGORIES = [
  { code: 'OUTER', name: 'Outer', children: [
    { code: 'OUTER-JK', name: '자켓', size: 'TOP', notice: 'CLOTHING', season: 'FW', price: [89000, 229000], noun: ['jacket', 'blazer'], q: ['men jacket street style', 'man wearing jacket', 'men blazer casual', 'man bomber jacket'] },
    { code: 'OUTER-CT', name: '코트', size: 'TOP', notice: 'CLOTHING', season: 'FW', price: [129000, 289000], noun: ['coat', 'overcoat', 'trench'], q: ['man wearing coat', 'men overcoat street', 'man trench coat', 'men wool coat winter'] },
    { code: 'OUTER-PD', name: '패딩', size: 'TOP', notice: 'CLOTHING', season: 'FW', price: [119000, 259000], noun: ['puffer', 'down', 'padded', 'jacket'], q: ['man puffer jacket', 'men down jacket winter', 'man padded jacket snow', 'men winter puffer coat'] },
    { code: 'OUTER-JP', name: '점퍼', size: 'TOP', notice: 'CLOTHING', season: 'FW', price: [69000, 169000], noun: ['jacket', 'windbreaker', 'jumper', 'anorak'], q: ['man windbreaker jacket', 'men track jacket', 'man varsity jacket', 'men zip jacket casual'] },
  ] },
  { code: 'TOP', name: 'Top', children: [
    { code: 'TOP-SS', name: '반팔티', size: 'TOP', notice: 'CLOTHING', season: 'SS', price: [19000, 49000], noun: ['t-shirt', 'shirt', 'tee'], q: ['man white t-shirt', 'men t-shirt casual', 'man black t-shirt', 'men graphic tee'] },
    { code: 'TOP-LS', name: '긴팔티', size: 'TOP', notice: 'CLOTHING', season: 'FW', price: [25000, 59000], noun: ['shirt', 'sleeve', 'top'], q: ['man long sleeve shirt', 'men long sleeve t-shirt', 'man henley shirt', 'man striped long sleeve'] },
    { code: 'TOP-SW', name: '맨투맨', size: 'TOP', notice: 'CLOTHING', season: 'FW', price: [35000, 79000], noun: ['sweatshirt', 'sweater', 'crewneck'], q: ['man sweatshirt', 'men crewneck sweatshirt', 'man wearing sweatshirt street', 'men pullover sweatshirt'] },
    { code: 'TOP-HD', name: '후드티', size: 'TOP', notice: 'CLOTHING', season: 'FW', price: [39000, 89000], noun: ['hoodie', 'hood'], q: ['man hoodie', 'men hoodie street', 'man wearing hoodie', 'men hooded sweatshirt'] },
  ] },
  { code: 'KNIT', name: 'Knit', children: [
    { code: 'KNIT-KN', name: '니트', size: 'TOP', notice: 'CLOTHING', season: 'FW', price: [49000, 129000], noun: ['sweater', 'knit', 'jumper'], q: ['man knit sweater', 'men wool sweater', 'man wearing sweater', 'men cable knit sweater'] },
    { code: 'KNIT-CD', name: '가디건', size: 'TOP', notice: 'CLOTHING', season: 'FW', price: [55000, 139000], noun: ['cardigan'], q: ['man cardigan', 'men cardigan sweater', 'man wearing cardigan'] },
    { code: 'KNIT-TN', name: '목폴라', size: 'TOP', notice: 'CLOTHING', season: 'FW', price: [39000, 99000], noun: ['turtleneck', 'sweater'], q: ['man turtleneck', 'men turtleneck sweater', 'man wearing turtleneck'] },
  ] },
  { code: 'BOTTOM', name: 'Bottom', children: [
    { code: 'BOTTOM-SL', name: '슬렉스', size: 'BOTTOM', notice: 'CLOTHING', season: 'FW', price: [45000, 109000], noun: ['trousers', 'pants', 'slacks'], q: ['man trousers', 'men dress pants', 'man slacks fashion', 'men tailored trousers'] },
    { code: 'BOTTOM-DN', name: '데님', size: 'BOTTOM', notice: 'CLOTHING', season: 'FW', price: [49000, 129000], noun: ['jeans', 'denim'], q: ['man jeans', 'men denim jeans', 'man wearing jeans street', 'men black jeans'] },
    { code: 'BOTTOM-CN', name: '면바지', size: 'BOTTOM', notice: 'CLOTHING', season: 'FW', price: [39000, 89000], noun: ['chinos', 'pants', 'trousers'], q: ['man chino pants', 'men khaki pants', 'man cotton pants casual', 'men chinos'] },
    { code: 'BOTTOM-TR', name: '트레이닝', size: 'BOTTOM', notice: 'CLOTHING', season: 'FW', price: [35000, 79000], noun: ['sweatpants', 'joggers', 'pants', 'track'], q: ['man sweatpants', 'men joggers', 'man track pants', 'men jogger pants street'] },
    { code: 'BOTTOM-SH', name: '반바지', size: 'BOTTOM', notice: 'CLOTHING', season: 'SS', price: [25000, 59000], noun: ['shorts'], q: ['man shorts', 'men shorts summer', 'man wearing shorts', 'men denim shorts'] },
  ] },
  { code: 'SETUP', name: 'Set-Up', children: [
    { code: 'SETUP-ST', name: '수트', size: 'TOP', notice: 'CLOTHING', season: 'FW', price: [199000, 459000], noun: ['suit'], q: ['man suit', 'men suit fashion', 'man wearing suit street', 'men casual suit'] },
    { code: 'SETUP-TR', name: '트레이닝', size: 'TOP', notice: 'CLOTHING', season: 'FW', price: [79000, 169000], noun: ['tracksuit', 'track', 'suit'], q: ['man tracksuit', 'men tracksuit street', 'man wearing tracksuit', 'men sweatsuit'] },
    { code: 'SETUP-DN', name: '데님', size: 'TOP', notice: 'CLOTHING', season: 'FW', price: [129000, 249000], noun: ['denim', 'jeans', 'jacket'], q: ['man denim jacket jeans', 'men double denim', 'man denim outfit', 'men denim on denim'] },
  ] },
  { code: 'ACC', name: 'Acc', children: [
    { code: 'ACC-GL', name: '안경', size: 'FREE', notice: 'ACCESSORY', season: null, price: [59000, 189000], noun: ['glasses', 'eyeglasses', 'spectacles'], q: ['eyeglasses', 'glasses frame', 'man wearing glasses', 'eyewear product'] },
    { code: 'ACC-MF', name: '목도리', size: 'FREE', notice: 'ACCESSORY', season: 'FW', price: [29000, 89000], noun: ['scarf'], q: ['man scarf', 'men winter scarf', 'scarf knitted', 'man wearing scarf'] },
    { code: 'ACC-NK', name: '목걸이', size: 'FREE', notice: 'ACCESSORY', season: null, price: [39000, 149000], noun: ['necklace', 'chain'], q: ['men necklace', 'silver chain necklace', 'man wearing necklace', 'chain necklace jewelry'] },
    { code: 'ACC-BR', name: '팔찌', size: 'FREE', notice: 'ACCESSORY', season: null, price: [29000, 119000], noun: ['bracelet', 'bracelets'], q: ['men bracelet', 'bracelet jewelry', 'man wearing bracelet', 'beaded bracelet'] },
    { code: 'ACC-CP', name: '모자', size: 'FREE', notice: 'ACCESSORY', season: null, price: [25000, 59000], noun: ['cap', 'hat', 'beanie'], q: ['man baseball cap', 'men beanie', 'man wearing cap', 'baseball cap product'] },
    { code: 'ACC-BG', name: '가방', size: 'FREE', notice: 'BAG', season: null, price: [49000, 199000], noun: ['bag', 'backpack', 'tote'], q: ['men backpack', 'leather bag', 'man carrying bag', 'tote bag canvas'] },
    { code: 'ACC-BT', name: '벨트', size: 'FREE', notice: 'ACCESSORY', season: null, price: [29000, 89000], noun: ['belt'], q: ['leather belt', 'men belt', 'belt buckle'] },
    { code: 'ACC-SK', name: '양말', size: 'FREE', notice: 'CLOTHING', season: null, price: [5900, 12900], noun: ['socks', 'sock'], q: ['socks', 'colorful socks', 'man socks', 'socks pair'] },
  ] },
  { code: 'SHOES', name: 'Shoes', children: [
    { code: 'SHOES-SL', name: '슬리퍼', size: 'SHOES', notice: 'SHOES', season: 'SS', price: [19000, 69000], noun: ['slippers', 'slides', 'sandals', 'flip'], q: ['slides sandals', 'men slippers', 'slide sandals', 'flip flops'] },
    { code: 'SHOES-SN', name: '운동화', size: 'SHOES', notice: 'SHOES', season: null, price: [69000, 189000], noun: ['sneakers', 'shoes', 'sneaker'], q: ['sneakers', 'men sneakers', 'white sneakers', 'running shoes'] },
    { code: 'SHOES-DR', name: '구두', size: 'SHOES', notice: 'SHOES', season: null, price: [99000, 259000], noun: ['shoes', 'oxford', 'loafers', 'boots'], q: ['men leather shoes', 'oxford shoes', 'men dress shoes', 'loafers'] },
  ] },
];

// ---------------------------------------------------------------- 기준 컬러
export const COLORS = [
  ['BK', '블랙', '#111111', '블랙', ['black']],
  ['WH', '화이트', '#F5F5F5', '화이트', ['white']],
  ['IV', '아이보리', '#F2EBDD', '화이트', ['ivory', 'cream', 'off-white']],
  ['GY', '그레이', '#8E8E8E', '그레이', ['gray', 'grey']],
  ['CH', '차콜', '#3C3C3C', '그레이', ['charcoal']],
  ['NV', '네이비', '#1F2A44', '블루', ['navy']],
  ['BL', '블루', '#2F5DA8', '블루', ['blue']],
  ['SB', '스카이블루', '#8DB8E0', '블루', ['light blue', 'sky blue']],
  ['DN', '데님', '#3B5B85', '블루', ['denim']],
  ['BE', '베이지', '#D8C3A5', '베이지', ['beige', 'tan', 'camel', 'sand']],
  ['BR', '브라운', '#6B4A2E', '브라운', ['brown', 'chocolate']],
  ['KH', '카키', '#8A7F55', '그린', ['khaki']],
  ['OL', '올리브', '#556B2F', '그린', ['olive']],
  ['GR', '그린', '#2E7D4F', '그린', ['green']],
  ['RD', '레드', '#B22222', '레드', ['red']],
  ['BU', '버건디', '#6D1A2A', '레드', ['burgundy', 'maroon', 'wine']],
  ['YE', '옐로우', '#E8C547', '옐로우', ['yellow', 'mustard']],
  ['OR', '오렌지', '#E07B2A', '오렌지', ['orange']],
  ['PK', '핑크', '#E8A0B4', '핑크', ['pink']],
  ['PU', '퍼플', '#6A4C93', '퍼플', ['purple', 'violet', 'lilac']],
  ['SV', '실버', '#C0C0C0', '메탈', ['silver']],
  ['GD', '골드', '#C9A44C', '메탈', ['gold', 'golden']],
];

function hexToRgb(h) { const n = parseInt(h.slice(1), 16); return [(n >> 16) & 255, (n >> 8) & 255, n & 255]; }
function nearestColor(hex) {
  const [r, g, b] = hexToRgb(hex);
  let best = null;
  for (const c of COLORS) {
    if (c[0] === 'DN' || c[0] === 'SV' || c[0] === 'GD') continue;
    const [r2, g2, b2] = hexToRgb(c[2]);
    const d = (r - r2) ** 2 + (g - g2) ** 2 + (b - b2) ** 2;
    if (!best || d < best.d) best = { code: c[0], d };
  }
  return best.code;
}

/** 설명에서 상품 단어(jacket 등) 바로 앞의 색 단어를 우선, 없으면 첫 색 단어, 없으면 평균색 */
export function guessColor(alt, nouns, avgColor) {
  const text = (alt || '').toLowerCase();
  const words = text.split(/[^a-z-]+/).filter(Boolean);
  const colorAt = (i) => {
    const two = `${words[i]} ${words[i + 1] ?? ''}`.trim();
    for (const c of COLORS) if (c[4].some((w) => w.includes(' ') && two.startsWith(w))) return c[0];
    for (const c of COLORS) if (c[4].includes(words[i])) return c[0];
    return null;
  };
  for (let i = 0; i < words.length; i++) {
    if (nouns.some((n) => words[i].startsWith(n))) {
      for (let j = i - 1; j >= Math.max(0, i - 3); j--) { const c = colorAt(j); if (c) return { code: c, how: 'alt' }; }
    }
  }
  for (let i = 0; i < words.length; i++) { const c = colorAt(i); if (c) return { code: c, how: 'alt-first' }; }
  return { code: avgColor ? nearestColor(avgColor) : 'BK', how: 'avg' };
}

function readKey() {
  const env = fs.readFileSync(path.join(ROOT, '.env'), 'utf8');
  const m = env.match(/^UNSPLASH_ACCESS_KEY=["']?([^"'\r\n]+)/m);
  if (!m) throw new Error('.env에 UNSPLASH_ACCESS_KEY가 없어요');
  return m[1].trim();
}

const sleep = (ms) => new Promise((r) => setTimeout(r, ms));

/** 한도를 다 쓰면 기다렸다가 다시 (Unsplash는 1시간 단위로 다시 채워져요) */
async function api(url, key) {
  for (;;) {
    const res = await fetch(url, { headers: { Authorization: `Client-ID ${key}`, 'Accept-Version': 'v1' } });
    const left = Number(res.headers.get('x-ratelimit-remaining'));
    if (res.status === 403 || res.status === 429) {
      console.log(`[${new Date().toLocaleTimeString('ko-KR')}] 한도를 다 써서 10분 뒤 다시 해요`);
      await sleep(10 * 60 * 1000);
      continue;
    }
    if (!res.ok) throw new Error(`Unsplash ${res.status}`);
    return { json: await res.json(), left };
  }
}

function contactSheet(dir, cat, list) {
  const cells = list.map((p, i) => `<div class="c"><img src="${p.thumb}"><b>${i}</b> <span style="background:${COLORS.find((c) => c[0] === p.color)[2]}">&nbsp;&nbsp;</span> ${p.color}<br><small>${(p.alt || '').slice(0, 70)}</small></div>`).join('');
  fs.writeFileSync(path.join(dir, `${cat.code}.html`), `<!doctype html><meta charset="utf-8"><style>body{margin:4px;font:11px sans-serif}.c{display:inline-block;width:150px;height:250px;vertical-align:top;margin:2px;overflow:hidden}.c img{width:150px;height:190px;object-fit:cover;display:block}b{font-size:14px}</style><h3>${cat.code} ${cat.name}</h3>${cells}`);
}

async function search(dir) {
  const key = readKey();
  fs.mkdirSync(dir, { recursive: true });
  const file = path.join(dir, 'candidates.json');
  const all = fs.existsSync(file) ? JSON.parse(fs.readFileSync(file, 'utf8')) : {};
  const seen = new Set(Object.values(all).flat().map((p) => p.id));   // 같은 사진을 두 카테고리에 쓰지 않아요
  for (const top of CATEGORIES) {
    for (const cat of top.children) {
      if (all[cat.code]) continue;   // 이미 모은 카테고리는 건너뛰기 (이어서 하기)
      const list = [];
      for (const q of cat.q.slice(0, QUERIES_PER_CATEGORY)) {
        const url = `https://api.unsplash.com/search/photos?query=${encodeURIComponent(q)}&per_page=30&orientation=portrait&content_filter=high`;
        const { json, left } = await api(url, key);
        for (const p of json.results) {
          if (seen.has(p.id)) continue;
          seen.add(p.id);
          const color = guessColor(p.alt_description, cat.noun, p.color);
          list.push({ id: p.id, alt: p.alt_description, pageUrl: p.links.html, photographer: p.user.name,
                      photographerUrl: p.user.links.html, avg: p.color, raw: p.urls.raw, thumb: p.urls.small,
                      downloadLocation: p.links.download_location, color: color.code, colorHow: color.how });
        }
        console.log(`  "${q}" → ${json.results.length}장 (남은 한도 ${left})`);
      }
      all[cat.code] = list;
      fs.writeFileSync(file, JSON.stringify(all, null, 1));   // 카테고리마다 저장 (끊겨도 이어서)
      contactSheet(dir, cat, list);
      console.log(`${cat.code} ${cat.name}: 후보 ${list.length}장`);
    }
  }
  console.log('후보 모으기 끝');
}

/** picks.txt → products.json. 상품 하나 = 사진 묶음(컬러마다 사진 1장) */
function build(dir) {
  const cand = JSON.parse(fs.readFileSync(path.join(dir, 'candidates.json'), 'utf8'));
  const picks = readPicks(dir);
  const used = new Set();
  const out = { source: 'Unsplash (https://unsplash.com/license) — 작가와 Unsplash 출처를 사진 아래에 표시해요 (검증 필요)',
                colors: COLORS.map(([code, name, hex, family]) => ({ code, name, hex, family })), categories: [] };
  const sizes = {};
  for (const top of CATEGORIES) {
    out.categories.push({ code: top.code, name: top.name, children: top.children.map((c) => {
      const products = (picks[c.code] || []).map((group) => {
        const colorsInProduct = new Set();
        const colors = group.map(({ i, color, from }) => {
          const p = cand[from || c.code]?.[i];
          if (!p) throw new Error(`${c.code}: ${from || c.code} ${i}번 후보가 없어요`);
          if (used.has(p.id)) throw new Error(`${c.code}: 같은 사진을 두 번 골랐어요 (${p.id})`);
          used.add(p.id);
          if (!COLORS.some((k) => k[0] === color)) throw new Error(`${c.code} ${i}번: 모르는 컬러 ${color}`);
          if (colorsInProduct.has(color)) throw new Error(`${c.code}: 한 상품에 같은 컬러 ${color}가 두 번 있어요`);
          colorsInProduct.add(color);
          // raw 주소의 ixid는 남겨야 해요 (가이드라인). 크기는 뒤에 붙여요
          return { photoId: p.id, url: `${p.raw}&w=900&h=1200&fit=crop&crop=entropy&q=80&fm=jpg`,
                   pageUrl: `${p.pageUrl}?${UTM}`, photographer: p.photographer, photographerUrl: `${p.photographerUrl}?${UTM}`,
                   alt: p.alt, color };
        });
        sizes[colors.length] = (sizes[colors.length] || 0) + 1;
        return { colors };
      });
      const { q, noun, ...meta } = c;
      return { ...meta, products };
    }) });
  }
  fs.mkdirSync(path.dirname(OUT), { recursive: true });
  fs.writeFileSync(OUT, JSON.stringify(out, null, 1));
  const all = out.categories.flatMap((t) => t.children);
  const n = all.reduce((s, c) => s + c.products.length, 0);
  console.log(`products.json: 상품 ${n}개, 컬러(사진) ${used.size}개`);
  console.log('컬러 수별 상품:', Object.entries(sizes).map(([k, v]) => `${k}컬러 ${v}개`).join(', '));
  console.log(all.map((c) => `${c.code} ${c.products.length}`).join(' | '));
}

/** 고른 사진마다 download_location 호출 (끊겨도 이어서: <작업폴더>/tracked.json) */
async function track(dir) {
  const key = readKey();
  const cand = JSON.parse(fs.readFileSync(path.join(dir, 'candidates.json'), 'utf8'));
  const picks = readPicks(dir);
  const doneFile = path.join(dir, 'tracked.json');
  const done = new Set(fs.existsSync(doneFile) ? JSON.parse(fs.readFileSync(doneFile, 'utf8')) : []);
  const todo = Object.entries(picks).flatMap(([code, groups]) => groups.flat().map(({ i, from }) => cand[from || code][i]))
    .filter((p) => !done.has(p.id));
  console.log(`보낼 신호 ${todo.length}개`);
  for (const p of todo) {
    await api(p.downloadLocation, key);
    done.add(p.id);
    fs.writeFileSync(doneFile, JSON.stringify([...done]));
  }
  console.log('신호 보내기 끝');
}

/**
 * 고른 목록: <작업폴더>/picks.txt (한 줄 = 카테고리 하나, 띄어쓰기 = 상품 구분, + = 같은 상품의 다른 컬러)
 *   OUTER-JK 0:BE+1:BR+3:BK 8:DN+10:BK   ← 후보 번호:컬러. 첫 번째가 대표 컬러
 *   TOP-HD 0:BK+TOP-SW#2:GY              ← 다른 카테고리 후보를 가져올 때 "카테고리#번호"
 */
function readPicks(dir, file = 'picks.txt') {
  const picks = {};
  for (const line of fs.readFileSync(path.join(dir, file), 'utf8').split(/\r?\n/)) {
    const [code, ...items] = line.trim().split(/\s+/);
    if (!code) continue;
    picks[code] = items.map((g) => g.split('+').map((t) => {
      const m = t.match(/^(?:([A-Z]+-[A-Z]+)#)?(\d+):([A-Z]{2})$/);
      if (!m) throw new Error(`${code}: 읽을 수 없는 항목 ${t}`);
      return { from: m[1], i: Number(m[2]), color: m[3] };
    }));
  }
  return picks;
}

/**
 * 사진 1장 = 상품 1개였던 목록(picks-single.txt)을 "비슷한 옷끼리, 서로 다른 컬러 2~4개" 묶음으로 바꿔 picks.txt에 써요.
 * 비슷함 = 사진 설명(alt)에 같은 낱말이 많은 것 (예: "hooded", "zip", "denim"). 컬러마다 사진이 다른 옷이라 완전히 같지는 않아요.
 * 어느 상품에도 못 들어간 사진(같은 컬러만 남은 경우)은 빼요.
 */
function group(dir) {
  const cand = JSON.parse(fs.readFileSync(path.join(dir, 'candidates.json'), 'utf8'));
  const single = readPicks(dir, 'picks-single.txt');
  const STOP = new Set(['a', 'an', 'the', 'and', 'in', 'on', 'of', 'with', 'at', 'to', 'is', 'man', 'men', 'person', 'wearing',
    'standing', 'sitting', 'his', 'her', 'for', 'by', 'from', 'near', 'next', 'front', 'while', 'that', 'it', 'photo', 'white',
    'black', 'blue', 'red', 'green', 'brown', 'gray', 'grey', 'beige', 'navy', 'yellow', 'orange', 'pink', 'purple', 'khaki']);
  const words = (alt) => new Set(String(alt || '').toLowerCase().split(/[^a-z]+/).filter((w) => w.length > 2 && !STOP.has(w)));
  const sim = (a, b) => { let n = 0; for (const w of a) if (b.has(w)) n++; return n / Math.max(1, Math.min(a.size, b.size)); };
  const lines = [];
  let dropped = 0;
  for (const [code, list] of Object.entries(single)) {
    const items = list.flat().map((it) => ({ ...it, w: words(cand[it.from || code][it.i].alt) }));
    const left = [...items];
    const groups = [];
    while (left.length) {
      const seed = left.shift();
      const g = [seed];
      // 남은 사진 수에 맞춰 3개를 기본으로, 끝에 1장이 남지 않게 조절
      const want = left.length + 1 === 4 ? 4 : left.length + 1 === 2 ? 2 : Math.min(3, left.length + 1);
      while (g.length < want) {
        let best = -1, bestScore = -1;
        left.forEach((x, k) => {
          if (g.some((y) => y.color === x.color)) return;
          const s = g.reduce((t, y) => t + sim(x.w, y.w), 0);
          if (s > bestScore) { bestScore = s; best = k; }
        });
        if (best < 0) break;
        g.push(left.splice(best, 1)[0]);
      }
      groups.push(g);
    }
    // 1장짜리: 컬러가 겹치지 않는 3장 이하 묶음 중 가장 비슷한 곳에 넣고, 없으면 빼요
    const final = groups.filter((g) => g.length >= 2);
    for (const g of groups.filter((g) => g.length < 2)) {
      const x = g[0];
      let best = null, bestScore = -1;
      for (const h of final) {
        if (h.length >= 4 || h.some((y) => y.color === x.color)) continue;
        const s = h.reduce((t, y) => t + sim(x.w, y.w), 0);
        if (s > bestScore) { bestScore = s; best = h; }
      }
      if (best) best.push(x); else dropped++;
    }
    const tok = (it) => `${it.from ? it.from + '#' : ''}${it.i}:${it.color}`;
    lines.push(`${code} ${final.map((g) => g.map(tok).join('+')).join(' ')}`);
  }
  fs.writeFileSync(path.join(dir, 'picks.txt'), lines.join('\n') + '\n');
  console.log(`picks.txt 작성 (뺀 사진 ${dropped}장)`);
}

const [cmd, dir] = process.argv.slice(2);
if (cmd === 'search') await search(dir);
else if (cmd === 'group') group(dir);
else if (cmd === 'build') build(dir);
else if (cmd === 'track') await track(dir);
else if (cmd) console.log('사용: node scripts/photo-pick.mjs search|group|build|track <작업폴더>');
