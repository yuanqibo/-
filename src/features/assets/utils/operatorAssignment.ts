import type { CatalogNode } from '../types/assets'

type OperatorLike = { name: string }

export type OperatorAssignmentGroup<T extends OperatorLike> = {
  operatorName: string
  operator: T | null
  categories: string[]
}

export type OperatorAssignmentSummary<T extends OperatorLike> = {
  groups: OperatorAssignmentGroup<T>[]
  unmappedCategories: string[]
  missingOperatorNames: string[]
}

/** Asset category to default operator, keyed by the top-level catalog name. */
export const CATEGORY_DEFAULT_OPERATORS: Readonly<Record<string, string>> = {
  'it设备': '周洲',
  '租赁设备': '周洲',
  '封存资产': '周洲',
  '移动设备': '陈红琴',
  '摄影摄像直播设备': '陈红琴',
  '行政资产': '马宇丹',
  '实验设备': '马宇丹'
}

const normalizeName = (value: unknown): string => String(value ?? '')
  .replace(/\u00A0/g, ' ')
  .replace(/／/g, '/')
  .trim()
  .toLocaleLowerCase('zh-CN')
  .replace(/\s+/g, ' ')

const normalizedPathParts = (value: unknown): string[] => normalizeName(value)
  .split('/')
  .map((part) => part.trim())
  .filter(Boolean)

type CategoryEntry = { key: string; topKey: string; topName: string }

const collectCategoryEntries = (nodes: CatalogNode[] | undefined, ancestors: string[] = []): CategoryEntry[] => {
  if (!Array.isArray(nodes)) return []
  return nodes.flatMap((node) => {
    const name = String(node?.name || '').trim()
    if (!name) return []
    const path = [...ancestors, name]
    return [
      { key: normalizeName(name), topKey: normalizeName(path[0]), topName: path[0] },
      ...collectCategoryEntries(node.children, path)
    ]
  })
}

/**
 * Resolves an asset category (a leaf name or a legacy catalog path) to the
 * top-level catalog branch. Duplicate leaf names in different branches are
 * treated as ambiguous instead of silently choosing one.
 */
export const topLevelCategoryOf = (nodes: CatalogNode[] | undefined, category: unknown): string | null => {
  const entries = collectCategoryEntries(nodes)
  const parts = normalizedPathParts(category)
  if (!entries.length || !parts.length) return null
  for (const candidate of new Set([parts.join(' / '), parts[0], parts[parts.length - 1]])) {
    const matches = entries.filter((entry) => entry.key === candidate)
    const tops = new Map(matches.map((entry) => [entry.topKey, entry.topName]))
    if (tops.size === 1) return [...tops.values()][0]
    if (tops.size > 1) return null
  }
  return null
}

const directMappedCategory = (category: unknown): string | null => {
  const parts = normalizedPathParts(category)
  for (const candidate of [parts[0], parts[parts.length - 1]]) {
    if (candidate && CATEGORY_DEFAULT_OPERATORS[candidate]) return candidate
  }
  return null
}

/**
 * Groups selected asset categories by their mapped operator. The caller can
 * use this to block one order from mixing different handlers.
 */
export const summarizeOperatorAssignment = <T extends OperatorLike>(
  nodes: CatalogNode[] | undefined,
  categories: ReadonlyArray<string | null | undefined>,
  operators: readonly T[]
): OperatorAssignmentSummary<T> => {
  const groups = new Map<string, OperatorAssignmentGroup<T>>()
  const unmappedCategories = new Set<string>()
  for (const category of categories) {
    const label = String(category || '').trim()
    if (!label) {
      unmappedCategories.add('未填写分类')
      continue
    }
    const top = topLevelCategoryOf(nodes, label) || directMappedCategory(label)
    if (!top) {
      unmappedCategories.add(label)
      continue
    }
    const operatorName = CATEGORY_DEFAULT_OPERATORS[normalizeName(top)]
    if (!operatorName) {
      unmappedCategories.add(top)
      continue
    }
    const key = normalizeName(operatorName)
    const existing = groups.get(key)
    if (existing) {
      if (!existing.categories.includes(top)) existing.categories.push(top)
      continue
    }
    groups.set(key, {
      operatorName,
      operator: operators.find((item) => normalizeName(item.name) === key) || null,
      categories: [top]
    })
  }
  const values = [...groups.values()]
  return {
    groups: values,
    unmappedCategories: [...unmappedCategories],
    missingOperatorNames: values.filter((group) => !group.operator).map((group) => group.operatorName)
  }
}

/** Human-readable warning for a category/operator selection. */
export const operatorAssignmentWarning = <T extends OperatorLike>(summary: OperatorAssignmentSummary<T>): string => {
  const messages: string[] = []
  if (summary.groups.length > 1) {
    const detail = summary.groups.map((group) => `${group.operatorName}（${group.categories.join('、')}）`).join('；')
    messages.push(`所选资产涉及不同经办人：${detail}。请按经办人拆分提交。`)
  }
  if (summary.unmappedCategories.length) {
    messages.push(`以下资产分类未配置默认经办人：${summary.unmappedCategories.join('、')}，请手动确认本次经办人。`)
  }
  if (summary.missingOperatorNames.length) {
    messages.push(`经办人 ${summary.missingOperatorNames.join('、')} 不在授权列表中，请联系系统管理员。`)
  }
  return messages.join(' ')
}

/**
 * Returns the single default operator for a group of assets. Categories in
 * different branches are fine when they map to the same operator; a group with
 * mixed operators, unmapped categories or missing candidates returns null so
 * the user must choose explicitly rather than inheriting a wrong operator.
 */
export const defaultOperatorForCategories = <T extends OperatorLike>(
  nodes: CatalogNode[] | undefined,
  categories: ReadonlyArray<string | null | undefined>,
  operators: readonly T[]
): T | null => {
  if (!categories.length || !operators.length) return null
  const summary = summarizeOperatorAssignment(nodes, categories, operators)
  if (summary.groups.length !== 1 || summary.unmappedCategories.length || !summary.groups[0].operator) return null
  return summary.groups[0].operator
}
