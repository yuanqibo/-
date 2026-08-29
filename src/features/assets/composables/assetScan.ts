/**
 * Normalize values returned by keyboard-wedge and mobile QR scanners.
 * Access labels contain a small human-readable payload; accepting the
 * labeled code line keeps that payload useful without breaking plain codes.
 */
export const extractScannedAssetCode = (value: unknown): string => {
  const text = String(value ?? '').trim()
  if (!text) return ''

  const labeledCode = text.match(/(?:^|\r?\n)\s*资产编码\s*[:：]\s*([^\r\n]+)/i)
  if (labeledCode?.[1]) return labeledCode[1].trim()

  try {
    const parsed = JSON.parse(text) as Record<string, unknown>
    const jsonCode = parsed.assetCode ?? parsed.assetId ?? parsed.id ?? parsed.code ?? parsed['资产编码']
    if (jsonCode !== undefined && jsonCode !== null) return String(jsonCode).trim()
  } catch {
    // QR scanners usually return plain text; non-JSON content is handled below.
  }

  return text
}
