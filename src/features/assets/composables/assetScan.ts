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
      const hash = url.hash.slice(1)
      const queries = [url.searchParams, new URLSearchParams(hash.includes('?') ? hash.slice(hash.indexOf('?') + 1) : hash)]
      for (const query of queries) {
        // A generic id/code can belong to a login or tracking link. URL labels
        // must explicitly name an asset identifier.
        const values = Object.fromEntries(Array.from(query.entries()).filter(([key]) =>
          ['assetcode', 'legacyassetcode', 'assetid', 'legacyassetid', '资产编码', '资产编号'].includes(key.toLowerCase())))
        const code = identifier(values)
        if (code) return code
      }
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
  const item = record(asset)
  const snapshot = record(item.assetSnapshot)
  const sources = [item, snapshot]
  const aliases = sources.flatMap((source) => {
    const legacy = record(source.legacySourcePayload)
    return [source.id, source.assetId, source.assetCode, source.legacyAssetCode, source.sn, source.assetTag,
      legacy.assetCode, legacyId(source.legacyAssetId), legacyId(legacy.assetId)]
  })
  return aliases.some((alias) => scalar(alias).toLowerCase() === code)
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
