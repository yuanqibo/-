const record = (value: unknown): Record<string, unknown> =>
  value && typeof value === 'object' && !Array.isArray(value) ? value as Record<string, unknown> : {}

const scalar = (value: unknown): string => typeof value === 'string' ? value.trim()
  : typeof value === 'number' && Number.isSafeInteger(value) ? String(value) : ''

const legacyId = (value: unknown): string => {
  const id = scalar(value)
  return /^\d+$/.test(id) && /[1-9]/.test(id) ? `legacy-asset-${id.replace(/^0+/, '')}` : ''
}

const identifier = (values: Record<string, unknown>): string => {
  const normalized = Object.fromEntries(Object.entries(values).map(([key, value]) => [key.toLowerCase(), value]))
  for (const key of ['assetcode', 'legacyassetcode', '资产编码', '资产编号', 'code']) {
    const code = scalar(normalized[key])
    if (code) return code
  }
  for (const key of ['legacyassetid', 'assetid', 'id']) {
    const id = scalar(normalized[key])
    if (id) return legacyId(id) || id
  }
  return ''
}

const ASSET_URL_PATH = /(?:^|\/)(?:assets?|assets?[-_]?(?:detail|info)|labels?|scan|qr)(?:\/|$)/i
const ASSET_INFO_PATH = /(?:^|\/)assets?[-_]?info(?:\/|$)/i

const assetLikePath = (pathname: string): boolean => ASSET_URL_PATH.test(pathname)

/** Old labels often carry an internal numeric id in the path, not a query field. */
const numericPathIdentifier = (pathname: string): string => {
  const segments = pathname.split('/').map((segment) => {
    try { return decodeURIComponent(segment).trim() } catch { return segment.trim() }
  }).filter(Boolean)
  if (!assetLikePath(pathname)) return ''
  for (let index = segments.length - 1; index >= 0; index -= 1) {
    const segment = segments[index]
    if (/^\d{1,19}$/.test(segment)) return segment
  }
  return ''
}

const urlIdentifier = (url: URL, pathname: string): string => {
  const generic = assetLikePath(pathname)
  const keys = ['assetcode', 'legacyassetcode', 'assetid', 'legacyassetid', '资产编码', '资产编号']
  if (generic) keys.push('id', 'code')
  const queryIdentifier = (values: URLSearchParams): string => {
    const allowed = Object.fromEntries(Array.from(values.entries()).filter(([key]) => keys.includes(key.toLowerCase())))
    return identifier(allowed)
  }
  const fromQuery = queryIdentifier(url.searchParams)
  if (fromQuery) return fromQuery
  const hash = url.hash.slice(1)
  const hashPath = hash.startsWith('/') ? (hash.split('?')[0] || hash) : ''
  // The legacy portal labels used the short `a` parameter on its assetsInfo
  // route (for example /view/#/assetsInfo?a=4563837). Treat it as a source id
  // only on that asset route, never on a generic login or tracking link.
  if (ASSET_INFO_PATH.test(pathname) || ASSET_INFO_PATH.test(hashPath)) {
    const hashQuery = hash.includes('?') ? new URLSearchParams(hash.slice(hash.indexOf('?') + 1)) : null
    for (const query of [url.searchParams, hashQuery]) {
      const shortId = scalar(query?.get('a'))
      if (shortId) return legacyId(shortId) || shortId
    }
  }
  if (hash.includes('?')) {
    const fromHashQuery = queryIdentifier(new URLSearchParams(hash.slice(hash.indexOf('?') + 1)))
    if (fromHashQuery) return fromHashQuery
  }
  if (hashPath) return numericPathIdentifier(hashPath)
  return numericPathIdentifier(pathname)
}

/**
 * A bare number or a numeric id in an asset URL may be the source row id.
 * An explicit `assetCode` field is a code even when it looks numeric, so it
 * must not be silently reinterpreted as a different asset.
 */
const numericSourceIdPayload = (value: unknown): boolean => {
  const text = String(value ?? '').trim()
  if (/^\d{1,19}$/.test(text)) return true
  try {
    const url = new URL(text, 'https://asset-scan.invalid')
    const hash = url.hash.slice(1)
    const hashPath = hash.startsWith('/') ? (hash.split('?')[0] || hash) : ''
    if (!['http:', 'https:'].includes(url.protocol)
      || (!assetLikePath(url.pathname) && !assetLikePath(hashPath))) return false
    const codeKeys = new Set(['assetcode', 'legacyassetcode', '资产编码', '资产编号'])
    if (Array.from(url.searchParams.keys()).some((key) => codeKeys.has(key.toLowerCase()))) return false
    const hashQuery = hash.includes('?') ? hash.slice(hash.indexOf('?') + 1) : ''
    if (Array.from(new URLSearchParams(hashQuery).keys()).some((key) => codeKeys.has(key.toLowerCase()))) return false
    return Boolean(numericPathIdentifier(url.pathname) || (hashPath && numericPathIdentifier(hashPath)))
  } catch {
    return false
  }
}

/** Decode asset identifiers locally; scanning a link never opens or fetches it. */
export const extractScannedAssetCode = (value: unknown): string => {
  const text = String(value ?? '').trim()
  if (!text) return ''

  const labeledCode = text.match(/(?:^|\r?\n|\s)(?:资产编码|资产编号)\s*[:：]\s*([^\s\r\n]+)/i)
  if (labeledCode?.[1]) return labeledCode[1].trim()

  try {
    const jsonCode = identifier(record(JSON.parse(text)))
    if (jsonCode) return jsonCode
  } catch {
    // QR scanners usually return plain text; non-JSON content is handled below.
  }

  try {
    const url = new URL(text, 'https://asset-scan.invalid')
    if (['http:', 'https:'].includes(url.protocol)) {
      // Generic id/code fields are accepted only on asset-like paths. A login
      // or tracking link must not be interpreted as an asset label.
      const code = urlIdentifier(url, url.pathname)
      if (code) return code
    }
  } catch {
    // Preserve unknown formats so they cannot accidentally select an asset.
  }

  return text
}

/** Match both the portal record and the source identifiers retained by AMS sync. */
export const matchesAssetScan = (asset: unknown, value: unknown): boolean => {
  const code = extractScannedAssetCode(value).toLowerCase()
  if (!code) return false
  // Some labels encode the source database id (4563837) while the portal row
  // is addressed as legacy-asset-4563837. Try both forms; an exact asset code
  // still wins first when matching aliases.
  const candidates = new Set([code])
  if (numericSourceIdPayload(value)) {
    const legacyAlias = legacyId(code)
    if (legacyAlias) candidates.add(legacyAlias.toLowerCase())
  }
  const item = record(asset)
  const snapshot = record(item.assetSnapshot)
  const sources = [item, snapshot]
  const aliases = sources.flatMap((source) => {
    const legacy = record(source.legacySourcePayload)
    return [source.id, source.assetId, source.assetCode, source.legacyAssetCode, source.sn, source.assetTag,
      legacy.assetCode, legacyId(source.legacyAssetId), legacyId(legacy.assetId)]
  })
  return aliases.some((alias) => candidates.has(scalar(alias).toLowerCase()))
}

/**
 * Labels carry the code plus the human-readable fields. The first line keeps
 * the "资产编码" label so `extractScannedAssetCode` can still resolve the code
 * for portal lookups and the legacy AMS scanner.
 */
export const labelAssetCode = (asset: unknown): string => {
  const item = record(asset)
  return scalar(item.legacyAssetCode) || scalar(record(item.legacySourcePayload).assetCode)
    || scalar(item.assetCode) || scalar(item.id) || '-'
}

export const assetLabelScanText = (asset: unknown): string => {
  const item = record(asset)
  const code = labelAssetCode(item)
  const lines = [`资产编码：${code}`]
  const name = scalar(item.name)
  if (name) lines.push(`资产名称：${name}`)
  const sn = scalar(item.sn)
  if (sn) lines.push(`序列号：${sn}`)
  const location = scalar(item.location)
  if (location) lines.push(`资产位置：${location}`)
  return lines.join('\n')
}
