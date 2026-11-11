/** A navigation group owns its own page and that page's descendant routes. */
export const assetGroupOwnsPath = (groupPath: string, routePath: string): boolean => {
  const base = String(groupPath || '').trim().replace(/\/+$/, '')
  if (!base || base === '/') return false
  return routePath === base || routePath.startsWith(`${base}/`)
}
