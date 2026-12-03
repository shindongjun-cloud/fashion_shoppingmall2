// 백엔드 공통 코드 API (backend/.../code/CommonCodeController.java)
export type CodeGroup = {
  codeGroupId: string
  codeGroupName: string
  domainType: string
  description: string | null
}

export type Code = {
  codeId: string
  codeValue: string
  adminCodeName: string
  customerCodeName: string | null
  description: string | null
  displayOrder: number
  settingValue: string | null
}

async function getJson<T>(url: string): Promise<T> {
  const res = await fetch(url)
  if (!res.ok) throw new Error(`서버 응답 ${res.status}`)
  return res.json() as Promise<T>
}

export const fetchGroups = () => getJson<CodeGroup[]>('/api/common-code-groups')
export const fetchCodes = (group: string) =>
  getJson<Code[]>(`/api/common-codes?group=${encodeURIComponent(group)}`)
