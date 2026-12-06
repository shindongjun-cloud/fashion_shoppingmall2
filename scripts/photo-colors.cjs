// 사진별 컬러(photo-colors.json, 사진을 보고 손으로 고름)로 상품마다 컬러칩을 여러 개 만들어요.
// 같은 컬러 사진끼리 한 컬러로 묶고, 1번 사진의 컬러가 대표예요. 사진 파일은 그대로 두고 products.json 묶음만 바꿔요.
// 사용: node scripts/photo-colors.cjs   (저장소 맨 위에서)
const fs = require('fs'), path = require('path');
const P = path.join(__dirname, '../backend/src/main/resources/demo/products.json');
const j = JSON.parse(fs.readFileSync(P, 'utf8'));
const pick = JSON.parse(fs.readFileSync(path.join(__dirname, 'photo-colors.json'), 'utf8'));

// 기본 팔레트에 없던 색 (사진에 자주 나와서 추가)
const extra = [
  { code: 'CR', name: '크림', hex: '#EFE6BE', family: '옐로우' },
  { code: 'CM', name: '카멜', hex: '#B5884F', family: '브라운' },
  { code: 'MT', name: '민트', hex: '#B9DCCB', family: '그린' },
  { code: 'LM', name: '라임', hex: '#CFE39A', family: '그린' },
  { code: 'SG', name: '세이지', hex: '#9DAA82', family: '그린' },
  { code: 'LG', name: '라이트그레이', hex: '#CFCFCB', family: '그레이' },
  { code: 'TQ', name: '터쿼이즈', hex: '#1A9AA6', family: '블루' },
  { code: 'CO', name: '코랄', hex: '#F07A62', family: '오렌지' },
  { code: 'LV', name: '라벤더', hex: '#8C86D8', family: '퍼플' },
];
for (const c of extra) if (!j.colors.some((x) => x.code === c.code)) j.colors.push(c);
const known = new Set(j.colors.map((c) => c.code));

let i = 0, multi = 0, total = 0;
for (const t of j.categories) for (const l of t.children) for (const p of l.products) {
  const images = p.colors.flatMap((c) => c.images);            // 지금 묶음을 펼쳐 사진 1번부터
  images.sort((a, b) => parseInt(path.basename(a)) - parseInt(path.basename(b)));
  const codes = (pick[String(i)] || '').split(' ').filter(Boolean);
  if (codes.length !== images.length) throw new Error(`${i} ${p.name}: 사진 ${images.length}장, 컬러 ${codes.length}개`);
  const by = new Map();
  codes.forEach((c, k) => {
    if (!known.has(c)) throw new Error(`${i} ${p.name}: 모르는 컬러 ${c}`);
    if (!by.has(c)) by.set(c, []);
    by.get(c).push(images[k]);
  });
  const base = p.colors[0];
  p.colors = [...by].map(([color, imgs]) => ({ ...base, color, url: imgs[0], images: imgs, alt: p.name }));
  if (p.colors.length > 1) multi++;
  total += p.colors.length;
  i++;
}
fs.writeFileSync(P, JSON.stringify(j, null, 1));
console.log(`상품 ${i}개, 컬러 ${total}개, 컬러 2개 이상 ${multi}개`);
