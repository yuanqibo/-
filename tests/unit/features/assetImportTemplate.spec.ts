import { readFile } from 'node:fs/promises'
import { resolve } from 'node:path'
import JSZip from 'jszip'
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest'
import { assetImportCategoryPaths, buildAssetImportTemplate } from '../../../src/features/assets/composables/assetImportTemplate'
import type { CatalogNode } from '../../../src/features/assets/types/assets'

const tree: CatalogNode[] = [{
  id: 'it', code: '01', name: 'IT设备', children: [
    { id: 'laptop', code: '0101', name: '笔记本电脑', children: [] },
    { id: 'phone', code: '0102', name: '手机', children: [
      { id: 'iphone', code: '010201', name: '苹果手机', children: [] }
    ] }
  ]
}, {
  id: 'admin', code: '08', name: '行政资产', children: [
    { id: 'facility', code: '0803', name: '后勤设备', children: [
      { id: 'aircon', code: '080310', name: '空调', children: [] }
    ] },
    { id: 'transport', code: '0804', name: '运输设备', children: [
      { id: 'car', code: '080401', name: '车辆', children: [] }
    ] }
  ]
}]

const templateBytes = async (): Promise<ArrayBuffer> => {
  const bytes = await readFile(resolve(process.cwd(), 'public/assets/asset-import-template.xlsx'))
  return Uint8Array.from(bytes).buffer
}

const blobBytes = (blob: Blob): Promise<ArrayBuffer> => new Promise((resolveBytes, reject) => {
  const reader = new FileReader()
  reader.onload = () => resolveBytes(reader.result as ArrayBuffer)
  reader.onerror = () => reject(reader.error)
  reader.readAsArrayBuffer(blob)
})

const sheetValues = (xml: string, column: string): string[] => Array.from(xml.matchAll(new RegExp(`<c r="${column}\\d+"[^>]*>.*?<t[^>]*>(.*?)</t>`, 'gs')))
  .map((match) => match[1])

describe('asset import template', () => {
  beforeEach(() => {
    vi.stubGlobal('fetch', vi.fn(async () => {
      const bytes = await templateBytes()
      return { ok: true, status: 200, arrayBuffer: async () => bytes } as Response
    }))
  })

  afterEach(() => {
    vi.unstubAllGlobals()
  })

  it('lists every category level as a distinct path', () => {
    expect(assetImportCategoryPaths(tree)).toEqual([
      'IT设备',
      'IT设备 / 笔记本电脑',
      'IT设备 / 手机',
      'IT设备 / 手机 / 苹果手机',
      '行政资产',
      '行政资产 / 后勤设备',
      '行政资产 / 后勤设备 / 空调',
      '行政资产 / 运输设备',
      '行政资产 / 运输设备 / 车辆'
    ])
  })

  it('writes current categories into the hidden option sheet and named range', async () => {
    const blob = await buildAssetImportTemplate(tree)
    const zip = await JSZip.loadAsync(await blobBytes(blob))
    const sheet = await zip.file('xl/worksheets/sheet4.xml')?.async('string')
    const workbook = await zip.file('xl/workbook.xml')?.async('string')
    const validation = await zip.file('xl/worksheets/sheet1.xml')?.async('string')

    expect(sheet).toBeTruthy()
    expect(sheetValues(sheet || '', 'C')).toEqual([
      '资产分类',
      'IT设备',
      'IT设备 / 笔记本电脑',
      'IT设备 / 手机',
      'IT设备 / 手机 / 苹果手机',
      '行政资产',
      '行政资产 / 后勤设备',
      '行政资产 / 后勤设备 / 空调',
      '行政资产 / 运输设备',
      '行政资产 / 运输设备 / 车辆'
    ])
    expect(workbook).toContain('<definedName name="分类列表">\'系统选项\'!$C$2:$C$10</definedName>')
    expect(validation).toContain('<formula1>分类列表</formula1>')
    expect(validation).toContain('<c r="D4"')
    expect(sheet).not.toContain('xmlns=""')
  })

  it('keeps the bundled template unchanged when no category is configured', async () => {
    const blob = await buildAssetImportTemplate([])
    const zip = await JSZip.loadAsync(await blobBytes(blob))
    const sheet = await zip.file('xl/worksheets/sheet4.xml')?.async('string')
    const workbook = await zip.file('xl/workbook.xml')?.async('string')

    expect(sheetValues(sheet || '', 'C')).toHaveLength(83)
    expect(workbook).toContain('<definedName name="分类列表">\'系统选项\'!$C$2:$C$83</definedName>')
  })

  it('adds option rows when the category tree grows beyond the bundled list', async () => {
    const many = Array.from({ length: 90 }, (_, index) => ({ id: `category-${index}`, name: `分类${index + 1}`, children: [] }))
    const blob = await buildAssetImportTemplate(many)
    const zip = await JSZip.loadAsync(await blobBytes(blob))
    const sheet = await zip.file('xl/worksheets/sheet4.xml')?.async('string')
    const workbook = await zip.file('xl/workbook.xml')?.async('string')

    expect(sheetValues(sheet || '', 'C')).toHaveLength(91)
    expect(sheetValues(sheet || '', 'C').at(-1)).toBe('分类90')
    expect(workbook).toContain('<definedName name="分类列表">\'系统选项\'!$C$2:$C$91</definedName>')
  })
})
