import type { CatalogNode } from '../types/assets'

type CatalogNodeLike = {
  name?: unknown
  children?: unknown
}

const catalogNodes = (value: unknown): CatalogNode[] => {
  if (!Array.isArray(value)) return []
  return value.filter((node): node is CatalogNode => Boolean(
    node && typeof node === 'object' && typeof (node as CatalogNodeLike).name === 'string'
  ))
}

const catalogChildren = (node: CatalogNode): CatalogNode[] => catalogNodes((node as CatalogNodeLike).children)

export type ManagedCatalogOption = {
  value: string
  label: string
  unit?: string
  usefulLife?: string
}

export type ManagedCatalogTreeOption = ManagedCatalogOption & {
  children?: ManagedCatalogTreeOption[]
}

export type ManagedCatalogValueMode = 'path' | 'name'

export const normalizeManagedCatalogPath = (value: unknown): string => String(value ?? '')
  .replace(/\u00A0/g, ' ')
  .replace(/／/g, '/')
  .trim()
  .split(/\s*\/\s*/)
  .map((part) => part.trim())
  .filter(Boolean)
  .join(' / ')

/**
 * Resolves a catalog value to the short name stored on asset records. Old
 * records may still contain a complete path; those are reduced to the leaf
 * name. Unknown values are returned unchanged so the caller can warn instead
 * of silently guessing.
 */
export const resolveManagedCatalogPath = (nodes: CatalogNode[], value: unknown): string => {
  const normalized = normalizeManagedCatalogPath(value)
  if (!normalized) return ''
  const paths = flattenManagedCatalog(nodes).map((item) => normalizeManagedCatalogPath(item.value))
  if (paths.includes(normalized)) return normalized.split(' / ').pop() || normalized
  const names = managedCatalogNames(nodes)
  if (names.includes(normalized)) return normalized
  return normalized
}

export const managedCatalogNames = (nodes: CatalogNode[]): string[] => catalogNodes(nodes).flatMap((node) => [
  node.name,
  ...managedCatalogNames(catalogChildren(node))
])

export const flattenManagedCatalog = (
  nodes: CatalogNode[],
  parentPath: string[] = [],
  leafOnly = false,
  valueMode: ManagedCatalogValueMode = 'path'
): ManagedCatalogOption[] => catalogNodes(nodes).flatMap((node) => {
  const path = [...parentPath, node.name]
  const childNodes = catalogChildren(node)
  const children = flattenManagedCatalog(childNodes, path, leafOnly, valueMode)
  if (leafOnly && childNodes.length) return children
  return [{
    value: valueMode === 'name' || leafOnly ? node.name : path.join(' / '),
    label: path.join(' / '),
    unit: node.unit,
    usefulLife: node.usefulLife
  }, ...children]
})

export const buildManagedCatalogTree = (
  nodes: CatalogNode[],
  parentPath: string[] = [],
  leafOnly = false,
  valueMode: ManagedCatalogValueMode = 'path'
): ManagedCatalogTreeOption[] => catalogNodes(nodes).map((node) => {
  const path = [...parentPath, node.name]
  const children = buildManagedCatalogTree(catalogChildren(node), path, leafOnly, valueMode)
  return {
    value: valueMode === 'name' || leafOnly ? node.name : path.join(' / '),
    label: node.name,
    unit: node.unit,
    usefulLife: node.usefulLife,
    ...(children.length ? { children } : {})
  }
})
