import type { CatalogNode } from '../types/assets'
import { flattenManagedCatalog } from './managedCatalog'

const TEMPLATE_URL = '/assets/asset-import-template.xlsx'
const TEMPLATE_MIME = 'application/vnd.openxmlformats-officedocument.spreadsheetml.sheet'
const SHEET_NS = 'http://schemas.openxmlformats.org/spreadsheetml/2006/main'
const CATEGORY_DEFINED_NAME = '分类列表'

/**
 * Every configured category as a full path, including parent categories.
 * The import template uses paths so similarly named child categories stay
 * distinguishable; the import pipeline reduces them to catalog short names.
 */
export const assetImportCategoryPaths = (nodes: CatalogNode[]): string[] => Array.from(new Set(
  flattenManagedCatalog(nodes, [], false, 'path')
    .map((item) => item.value.trim())
    .filter(Boolean)
))

const columnNumber = (reference: string): number => {
  const letters = reference.match(/^[A-Z]+/)?.[0] || 'A'
  return letters.split('').reduce((value, letter) => value * 26 + letter.charCodeAt(0) - 64, 0)
}

const elementChildren = (element: Element, localName: string): Element[] =>
  Array.from(element.children).filter((child) => child.localName === localName)

const findCell = (row: Element, column: number): Element | undefined =>
  elementChildren(row, 'c').find((cell) => columnNumber(cell.getAttribute('r') || '') === column)

const setInlineText = (doc: Document, cell: Element, value: string): void => {
  while (cell.firstChild) cell.removeChild(cell.firstChild)
  cell.setAttribute('t', 'inlineStr')
  const inline = doc.createElementNS(SHEET_NS, 'is')
  const text = doc.createElementNS(SHEET_NS, 't')
  text.textContent = value
  inline.appendChild(text)
  cell.appendChild(inline)
}

const createCategoryCell = (doc: Document, reference: string, value: string, style: string): Element => {
  const cell = doc.createElementNS(SHEET_NS, 'c')
  cell.setAttribute('r', reference)
  cell.setAttribute('s', style)
  setInlineText(doc, cell, value)
  return cell
}

const updateCategorySheet = (doc: Document, paths: string[]): void => {
  const sheetData = doc.getElementsByTagNameNS(SHEET_NS, 'sheetData')[0]
  if (!sheetData) throw new Error('资产导入模板缺少系统选项数据')
  const rows = elementChildren(sheetData, 'row')
  const rowMap = new Map<number, Element>()
  rows.forEach((row, index) => rowMap.set(Number(row.getAttribute('r')) || index + 1, row))
  const firstDataRow = rowMap.get(2) || rows.find((row) => (Number(row.getAttribute('r')) || 0) > 1)
  const style = firstDataRow ? findCell(firstDataRow, 3)?.getAttribute('s') || '1' : '1'
  paths.forEach((path, index) => {
    const rowNumber = index + 2
    let row = rowMap.get(rowNumber)
    if (!row) {
      row = doc.createElementNS(SHEET_NS, 'row')
      row.setAttribute('r', String(rowNumber))
      const next = elementChildren(sheetData, 'row').find((candidate) => (Number(candidate.getAttribute('r')) || 0) > rowNumber)
      if (next) sheetData.insertBefore(row, next)
      else sheetData.appendChild(row)
      rowMap.set(rowNumber, row)
    }
    const existing = findCell(row, 3)
    const cell = createCategoryCell(doc, `C${rowNumber}`, path, existing?.getAttribute('s') || style)
    if (existing) row.replaceChild(cell, existing)
    else {
      const next = elementChildren(row, 'c').find((candidate) => columnNumber(candidate.getAttribute('r') || '') > 3)
      if (next) row.insertBefore(cell, next)
      else row.appendChild(cell)
    }
  })
  rowMap.forEach((row, rowNumber) => {
    if (rowNumber <= paths.length + 1) return
    const stale = findCell(row, 3)
    if (stale) row.removeChild(stale)
  })
  const dimension = doc.getElementsByTagNameNS(SHEET_NS, 'dimension')[0]
  if (dimension) {
    const maxRow = Math.max(paths.length + 1, ...Array.from(rowMap.keys()), 1)
    const reference = dimension.getAttribute('ref') || `A1:E${maxRow}`
    dimension.setAttribute('ref', `${reference.replace(/\d+$/, '')}${maxRow}`)
  }
}

const updateCategoryRange = (doc: Document, count: number): void => {
  const target = Array.from(doc.getElementsByTagNameNS(SHEET_NS, 'definedName'))
    .find((node) => node.getAttribute('name') === CATEGORY_DEFINED_NAME)
  if (!target) throw new Error('资产导入模板缺少分类下拉定义')
  target.textContent = `'系统选项'!$C$2:$C$${count + 1}`
}

/**
 * Rebuilds the bundled asset import template with the current category tree.
 * The workbook keeps its instructions, styles, comments and other dropdowns;
 * only the hidden "系统选项" category column and its named range are replaced.
 */
export const buildAssetImportTemplate = async (nodes: CatalogNode[]): Promise<Blob> => {
  const response = await fetch(TEMPLATE_URL, { cache: 'no-store' })
  if (!response.ok) throw new Error(`资产导入模板加载失败（${response.status}）`)
  const bytes = await response.arrayBuffer()
  const paths = assetImportCategoryPaths(nodes)
  if (!paths.length) return new Blob([bytes], { type: TEMPLATE_MIME })
  const { default: JSZip } = await import('jszip')
  const zip = await JSZip.loadAsync(bytes)
  const categoryEntry = zip.file('xl/worksheets/sheet4.xml')
  const workbookEntry = zip.file('xl/workbook.xml')
  if (!categoryEntry || !workbookEntry) throw new Error('资产导入模板结构不完整')
  const categoryDoc = new DOMParser().parseFromString(await categoryEntry.async('string'), 'application/xml')
  const workbookDoc = new DOMParser().parseFromString(await workbookEntry.async('string'), 'application/xml')
  updateCategorySheet(categoryDoc, paths)
  updateCategoryRange(workbookDoc, paths.length)
  zip.file('xl/worksheets/sheet4.xml', new XMLSerializer().serializeToString(categoryDoc))
  zip.file('xl/workbook.xml', new XMLSerializer().serializeToString(workbookDoc))
  return zip.generateAsync({ type: 'blob', mimeType: TEMPLATE_MIME })
}
