// 상품 사진 넣기: 바탕화면 "쇼핑몰 옷 사진" 폴더 → frontend/public/images/products/<slug>/<n>.webp + backend demo/products.json
// 사용: (sharp 설치된 폴더에서) node photo-import.cjs "<사진 폴더>" "<저장소>" → node scripts/photo-colors.cjs (photo-colors.json의 사진별 컬러로 묶기)
// 이름이 같으면 같은 상품(폴더가 달라도), 폴더 = 대분류, 이름의 단어로 소분류
// 사용자 옷 사진 → frontend/public/images/products/<slug>/<n>.webp + backend demo/products.json
// node build.js <사진폴더> <저장소>
const fs = require('fs'), path = require('path'), sharp = require('sharp');
const [SRC, REPO] = process.argv.slice(2);
const OUT = path.join(REPO, 'frontend/public/images/products');
const JSON_OUT = path.join(REPO, 'backend/src/main/resources/demo/products.json');
const old = JSON.parse(fs.readFileSync(JSON_OUT, 'utf8'));
const palette = old.colors;

const FOLDER_TOP = { '아우터': 'OUTER', 'TOP': 'TOP', '셔츠': 'SHIRT', '니트': 'KNIT', 'BOTTOM': 'BOTTOM', '셋업': 'SETUP', 'ACC': 'ACC', '신발': 'SHOES' };
const TOPS = [
  ['OUTER', 'Outer', [['OUTER-CT', '코트', 'TOP', 'CLOTHING', 'FW', [289000, 689000]], ['OUTER-JK', '재킷·블루종', 'TOP', 'CLOTHING', 'FW', [239000, 529000]], ['OUTER-PD', '패딩·파카', 'TOP', 'CLOTHING', 'FW', [219000, 459000]]]],
  ['TOP', 'Top', [['TOP-TE', '티셔츠', 'TOP', 'CLOTHING', 'SS', [59000, 129000]], ['TOP-SW', '스웨터', 'TOP', 'CLOTHING', 'FW', [129000, 269000]]]],
  ['SHIRT', 'Shirt', [['SHIRT-SH', '셔츠', 'TOP', 'CLOTHING', 'FW', [98000, 228000]]]],
  ['KNIT', 'Knit', [['KNIT-KN', '니트', 'TOP', 'CLOTHING', 'FW', [149000, 329000]], ['KNIT-CD', '가디건', 'TOP', 'CLOTHING', 'FW', [169000, 349000]], ['KNIT-TN', '터틀넥', 'TOP', 'CLOTHING', 'FW', [159000, 329000]], ['KNIT-PL', '폴로', 'TOP', 'CLOTHING', 'FW', [149000, 289000]]]],
  ['BOTTOM', 'Bottom', [['BOTTOM-SL', '슬랙스', 'BOTTOM', 'CLOTHING', 'FW', [138000, 259000]], ['BOTTOM-DN', '데님', 'BOTTOM', 'CLOTHING', 'FW', [129000, 239000]], ['BOTTOM-PT', '팬츠', 'BOTTOM', 'CLOTHING', 'FW', [118000, 229000]]]],
  ['SETUP', 'Set-Up', [['SETUP-ST', '셋업', 'TOP', 'CLOTHING', 'FW', [359000, 789000]], ['SETUP-DN', '데님 셋업', 'BOTTOM', 'CLOTHING', 'FW', [189000, 289000]]]],
  ['ACC', 'Acc', [['ACC-MF', '머플러', 'FREE', 'ACCESSORY', 'FW', [129000, 289000]], ['ACC-CP', '모자', 'FREE', 'ACCESSORY', null, [69000, 129000]], ['ACC-BG', '가방', 'FREE', 'BAG', null, [189000, 459000]], ['ACC-BT', '벨트', 'FREE', 'ACCESSORY', null, [89000, 169000]], ['ACC-SK', '양말', 'FREE', 'CLOTHING', null, [19000, 39000]]]],
  ['SHOES', 'Shoes', [['SHOES-SN', '스니커즈', 'SHOES', 'SHOES', null, [229000, 389000]], ['SHOES-BT', '부츠', 'SHOES', 'SHOES', null, [389000, 589000]], ['SHOES-DR', '구두·로퍼', 'SHOES', 'SHOES', null, [329000, 489000]], ['SHOES-SL', '뮬', 'SHOES', 'SHOES', 'SS', [259000, 389000]]]],
];
function leafOf(top, n) {
  const has = (...w) => w.some((x) => n.includes(x));
  switch (top) {
    case 'OUTER': return has('COAT') ? 'OUTER-CT' : has('PADDED', 'PARKA') ? 'OUTER-PD' : 'OUTER-JK';
    case 'TOP': return has('SWEATER', 'PULLOVER') ? 'TOP-SW' : 'TOP-TE';
    case 'SHIRT': return 'SHIRT-SH';
    case 'KNIT': return has('CARDIGAN') ? 'KNIT-CD' : has('TURTLE') ? 'KNIT-TN' : has('POLO') ? 'KNIT-PL' : 'KNIT-KN';
    case 'BOTTOM': return has('DENIM', 'JEANS', 'RISO') ? 'BOTTOM-DN' : has('SLACKS', 'TROPICAL') ? 'BOTTOM-SL' : 'BOTTOM-PT';
    case 'SETUP': return has('DENIM') ? 'SETUP-DN' : 'SETUP-ST';
    case 'ACC': return has('BAG', 'BACKPACK', 'BRIEFCASE') ? 'ACC-BG' : has('STOLE') ? 'ACC-MF' : has('CAP') ? 'ACC-CP' : has('BELT') ? 'ACC-BT' : has('SOCKS') ? 'ACC-SK' : has('BAG', 'BACKPACK', 'BRIEFCASE') ? 'ACC-BG' : null;
    case 'SHOES': return has('SNEAKERS') ? 'SHOES-SN' : has('BOOTS') ? 'SHOES-BT' : has('MULE') ? 'SHOES-SL' : 'SHOES-DR';
  }
}
const title = (s) => s.replace(/^MHL\.\s*/i, '').toLowerCase().replace(/(^|[\s\-.(])([a-z])/g, (m, a, b) => a + b.toUpperCase()).replace(/\b(\d+)oz\b/i, '$1oz').replace(/\b5p\b/i, '5P');
const slug = (s) => s.toLowerCase().replace(/[^a-z0-9]+/g, '-').replace(/^-|-$/g, '');
function nearest([r, g, b]) {
  let best = null, bd = 1e9;
  for (const c of palette) {
    const h = c.hex.replace('#', ''); const cr = parseInt(h.slice(0, 2), 16), cg = parseInt(h.slice(2, 4), 16), cb = parseInt(h.slice(4, 6), 16);
    const d = 2 * (r - cr) ** 2 + 4 * (g - cg) ** 2 + 3 * (b - cb) ** 2;
    if (d < bd) { bd = d; best = c.code; }
  }
  return best;
}
function nameColor(n) {
  if (/BLACK/.test(n)) return 'BK';
  if (/RIGID|DENIM|JEANS/.test(n) && !/BLEACH/.test(n)) return 'DN';
  if (/BLEACH/.test(n)) return 'SB';
  if (/CAMEL/.test(n)) return 'BE';
  return null;
}

(async () => {
  // 1) 이름별로 모으기 (폴더를 넘어 같은 이름 = 같은 상품)
  const groups = new Map();
  for (const dir of fs.readdirSync(SRC)) {
    const m = dir.match(/\((.+)\)$/); if (!m) continue;
    const top = FOLDER_TOP[m[1]]; if (!top) throw new Error('모르는 폴더 ' + dir);
    for (const f of fs.readdirSync(path.join(SRC, dir))) {
      const mm = f.match(/^(.*?)\s+(\d+)\.(jpe?g|png|webp|avif)$/i); if (!mm) { console.log('건너뜀', f); continue; }
      const key = mm[1].trim();
      if (!groups.has(key)) groups.set(key, { name: key, files: [], folders: {} });
      const g = groups.get(key);
      g.files.push({ path: path.join(SRC, dir, f), n: +mm[2] });
      g.folders[top] = (g.folders[top] || 0) + 1;
    }
  }
  fs.rmSync(OUT, { recursive: true, force: true });
  const byLeaf = {};
  for (const g of groups.values()) {
    const top = Object.entries(g.folders).sort((a, b) => b[1] - a[1])[0][0];
    const N = g.name.toUpperCase();
    const leaf = leafOf(top, N); if (!leaf) throw new Error('분류 못 함: ' + g.name);
    g.files.sort((a, b) => a.n - b.n);
    const s = slug(title(g.name));
    fs.mkdirSync(path.join(OUT, s), { recursive: true });
    const urls = [];
    let i = 0;
    for (const f of g.files) {
      i++;
      await sharp(f.path).rotate().resize({ width: 960, height: 1280, fit: 'inside', withoutEnlargement: true }).webp({ quality: 80 }).toFile(path.join(OUT, s, i + '.webp'));
      urls.push(`/images/products/${s}/${i}.webp`);
    }
    // 대표 컬러: 이름에 있으면 그것, 아니면 첫 사진 가운데의 평균색에 가장 가까운 팔레트 색
    let color = nameColor(N);
    if (!color) {
      const img = sharp(g.files[0].path); const meta = await img.metadata();
      const w = meta.width, h = meta.height;
      const { data } = await sharp(g.files[0].path).extract({ left: Math.round(w * 0.35), top: Math.round(h * 0.35), width: Math.round(w * 0.3), height: Math.round(h * 0.3) }).resize(1, 1).raw().toBuffer({ resolveWithObject: true });
      color = nearest([data[0], data[1], data[2]]);
    }
    (byLeaf[leaf] ||= []).push({ name: title(g.name), colors: [{ url: urls[0], images: urls, alt: title(g.name), color }] });
    console.log(leaf.padEnd(10), color, String(urls.length).padStart(2), title(g.name));
  }
  const categories = TOPS.map(([code, name, leaves]) => ({ code, name, children: leaves.map(([lc, ln, size, notice, season, price]) => ({
    code: lc, name: ln, size, notice, season, price, products: (byLeaf[lc] || []).sort((a, b) => a.name.localeCompare(b.name)) })).filter((l) => l.products.length) }));
  fs.writeFileSync(JSON_OUT, JSON.stringify({ source: '쇼핑몰 운영자가 직접 모은 상품 사진 (데모용, 검증 필요)', colors: palette, categories }, null, 1));
  console.log('상품', groups.size, '사진', [...groups.values()].reduce((a, g) => a + g.files.length, 0));
})().catch((e) => { console.error(e); process.exit(1); });
