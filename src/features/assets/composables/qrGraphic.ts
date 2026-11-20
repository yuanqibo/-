import QRCode from 'qrcode'

export type QrGraphic = { viewBox: string; path: string; label: string }

/**
 * Build a standards-compliant QR matrix and expose it as an SVG path.
 * The four-module quiet zone is kept in the viewBox so phone scanners can
 * distinguish the code from the surrounding label border.
 */
export const createQrGraphic = (text: string, errorCorrectionLevel: 'L' | 'M' | 'Q' | 'H' = 'M'): QrGraphic => {
  const value = String(text || '-').trim() || '-'
  const qr = QRCode.create(value, { errorCorrectionLevel })
  const size = qr.modules.size
  const path: string[] = []
  qr.modules.data.forEach((active, index) => {
    if (!active) return
    const x = index % size
    const y = Math.floor(index / size)
    path.push(`M${x + 4} ${y + 4}h1v1H${x + 4}z`)
  })
  return {
    viewBox: `0 0 ${size + 8} ${size + 8}`,
    path: path.join(''),
    label: value.replace(/\s+/g, ' ').trim()
  }
}
