// 여러 도메인이 함께 쓰는 코드 그룹
const { G } = require('./h');
const groups = {
  ACTOR_TYPE: G('행위자 구분', 'COMMON', 'CUSTOMER:고객, ADMIN:관리자, SYSTEM:시스템, AGENT:에이전트', { desc: '처리자·변경자·요청자. 칸마다 허용 값은 CHECK IN으로 제한' }),
  USE_STATUS: G('사용 상태', 'COMMON', 'ACTIVE:사용, DISABLED:사용 중지', { desc: '기준 테이블의 사용·중지' }),
};
module.exports = { groups };
