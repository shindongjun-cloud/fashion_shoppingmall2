// spec 작성 도우미
// C(그룹ID, {def, nn, only}) : 공통 코드 칸 (VARCHAR(71) + FK + 접두어 CHECK)
// G(이름, 도메인, '값:한글, 값:한글', {desc, manage, setting}) : 코드 그룹 정의
const C = (group, opt = {}) => ({ group, ...opt });
const G = (name, domain, values, opt = {}) => ({
  name, domain, ...opt,
  values: values.split(/\s*,\s*/).filter(Boolean).map(s => {
    const [v, ...rest] = s.split(':');
    return [v.trim(), rest.join(':').trim()];
  }),
});
// 설정 값이 있는 그룹: S(이름, 도메인, 형식, [[값, 한글, 설정값, 설명]...])
const S = (name, domain, type, rows, opt = {}) => ({
  name, domain, setting: type, ...opt,
  values: rows.map(([v, n, s, d]) => [v, n, { setting: s, desc: d }]),
});
// 코드값 문자열: V('MEMBER_STATUS','ACTIVE') → 'MEMBER_STATUS.ACTIVE' (SQL 따옴표 포함)
const V = (g, ...vs) => vs.map(v => `'${g}.${v}'`).join(',');
module.exports = { C, G, S, V };
