import { describe, expect, it } from 'vitest'
import { defaultOperatorForCategories, operatorAssignmentWarning, summarizeOperatorAssignment, topLevelCategoryOf } from '../../../src/features/assets/utils/operatorAssignment'
import type { CatalogNode } from '../../../src/features/assets/types/assets'

const node = (name: string, children: CatalogNode[] = []): CatalogNode => ({ id: name, name, children })

const tree: CatalogNode[] = [
  node('IT设备', [node('笔记本电脑'), node('服务器')]),
  node('租赁设备', [node('租赁电脑')]),
  node('封存资产', [node('封存主机')]),
  node('移动设备', [node('手机')]),
  node('摄影摄像直播设备', [node('相机')]),
  node('行政资产', [node('办公家具')]),
  node('实验设备', [node('实验仪器')]),
  node('软件权限', [node('设计软件')]),
  node('供应链设备', [node('扫码枪')])
]

const operators = [
  { subject: 'zhou', name: '周洲' },
  { subject: 'chen', name: '陈红琴' },
  { subject: 'ma', name: '马宇丹' }
]

describe('operator assignment by asset category', () => {
  it('maps leaf categories through their top-level branch', () => {
    expect(defaultOperatorForCategories(tree, ['笔记本电脑'], operators)?.name).toBe('周洲')
    expect(defaultOperatorForCategories(tree, ['手机'], operators)?.name).toBe('陈红琴')
    expect(defaultOperatorForCategories(tree, ['相机'], operators)?.name).toBe('马宇丹')
    expect(defaultOperatorForCategories(tree, ['办公家具'], operators)?.name).toBe('马宇丹')
    expect(defaultOperatorForCategories(tree, ['实验仪器'], operators)?.name).toBe('马宇丹')
  })

  it('accepts legacy category paths and case-insensitive top-level names', () => {
    expect(topLevelCategoryOf(tree, 'IT设备 / 笔记本电脑')).toBe('IT设备')
    expect(defaultOperatorForCategories(tree, ['IT设备 / 服务器'], operators)?.name).toBe('周洲')
    expect(defaultOperatorForCategories([], ['it设备'], operators)?.name).toBe('周洲')
  })

  it('keeps one operator when all selected assets share the same mapping', () => {
    expect(defaultOperatorForCategories(tree, ['笔记本电脑', '服务器'], operators)?.name).toBe('周洲')
    expect(defaultOperatorForCategories(tree, ['租赁电脑', '封存主机'], operators)?.name).toBe('周洲')
  })

  it('does not guess for mixed, unmapped, ambiguous or missing operators', () => {
    expect(defaultOperatorForCategories(tree, ['笔记本电脑', '手机'], operators)).toBeNull()
    expect(defaultOperatorForCategories(tree, ['设计软件'], operators)).toBeNull()
    expect(defaultOperatorForCategories(tree, ['手机'], [{ subject: 'zhou', name: '周洲' }])).toBeNull()
    expect(defaultOperatorForCategories([
      node('IT设备', [node('公用设备')]),
      node('移动设备', [node('公用设备')])
    ], ['公用设备'], operators)).toBeNull()
  })

  it('groups mixed categories by operator and blocks one order', () => {
    const summary = summarizeOperatorAssignment(tree, ['笔记本电脑', '办公家具'], operators)
    expect(summary.groups.map((group) => group.operatorName)).toEqual(['周洲', '马宇丹'])
    expect(summary.groups.map((group) => group.categories)).toEqual([['IT设备'], ['行政资产']])
    expect(operatorAssignmentWarning(summary)).toContain('请按经办人拆分提交')
  })

  it('keeps categories together when they share the same operator', () => {
    const summary = summarizeOperatorAssignment(tree, ['笔记本电脑', '租赁电脑', '封存主机'], operators)
    expect(summary.groups.map((group) => group.operatorName)).toEqual(['周洲'])
    expect(summary.groups[0].categories).toEqual(['IT设备', '租赁设备', '封存资产'])
    expect(operatorAssignmentWarning(summary)).toBe('')
  })

  it('reports unmapped categories without blocking a single known operator', () => {
    const summary = summarizeOperatorAssignment(tree, ['笔记本电脑', '设计软件'], operators)
    expect(summary.groups.map((group) => group.operatorName)).toEqual(['周洲'])
    expect(summary.unmappedCategories).toEqual(['软件权限'])
    expect(operatorAssignmentWarning(summary)).toContain('未配置默认经办人')
  })

  it('returns no operator before assets are selected', () => {
    expect(defaultOperatorForCategories(tree, [], operators)).toBeNull()
  })
})
