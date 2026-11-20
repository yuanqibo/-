<script setup lang="ts">
import { computed } from 'vue'
import { createQrGraphic } from '../composables/qrGraphic'

const props = defineProps<{
  assetCode: string
  assetName: string
  qrText?: string
  ownershipText?: string
}>()

const scanLabel = computed(() => props.qrText || props.assetCode || '-')
const qr = computed(() => createQrGraphic(scanLabel.value, 'L'))
const ownership = computed(() => props.ownershipText || '此资产归Access集团所有')

const accessTextUnits = (value: string): number => Array.from(String(value || '')).reduce((total, character) => {
  if (/\s/.test(character)) return total + 0.28
  if (/[A-Z0-9]/.test(character)) return total + 0.62
  if (/[a-z]/.test(character)) return total + 0.52
  if (/[^\u0000-\u024f]/.test(character)) return total + 1
  return total + 0.7
}, 0)
const accessFontSize = (value: string, baseMm: number, widthMm: number, minMm: number): number => {
  const text = String(value || '')
  if (!text) return baseMm
  let measuredWidthMm = 0
  try {
    const context = typeof document === 'undefined' ? null : document.createElement('canvas').getContext('2d')
    if (context) {
      context.font = `500 ${baseMm * 96 / 25.4}px Arial, "Microsoft YaHei", "PingFang SC", sans-serif`
      measuredWidthMm = context.measureText(text).width / (96 / 25.4)
    }
  } catch {
    measuredWidthMm = 0
  }
  const estimatedWidthMm = measuredWidthMm || accessTextUnits(text) * baseMm
  const safeWidthMm = Math.max(1, widthMm - 0.8)
  return Math.round(Math.max(minMm, Math.min(baseMm, baseMm * safeWidthMm / estimatedWidthMm)) * 100) / 100
}
</script>

<template>
  <svg class="access-template-svg-print" viewBox="0 0 530 340" role="img" aria-label="Access资产标签" shape-rendering="crispEdges">
    <rect x="0" y="0" width="530" height="340" fill="#000000"/>
    <rect x="4" y="4" width="522" height="332" fill="#ffffff"/>

    <rect x="12" y="12" width="188" height="188" fill="#000000"/>
    <rect x="16" y="16" width="180" height="180" fill="#ffffff"/>
    <rect x="208" y="12" width="310" height="90" fill="#000000"/>
    <rect x="212" y="16" width="302" height="82" fill="#ffffff"/>
    <rect x="208" y="110" width="310" height="90" fill="#000000"/>
    <rect x="212" y="114" width="302" height="82" fill="#ffffff"/>
    <rect x="12" y="208" width="506" height="120" fill="#000000"/>
    <rect x="16" y="212" width="498" height="112" fill="#ffffff"/>

    <svg class="asset-label-qr" x="18" y="18" width="176" height="176" :viewBox="qr.viewBox" preserveAspectRatio="none" role="img" :aria-label="scanLabel" shape-rendering="crispEdges">
      <rect width="100%" height="100%" fill="#ffffff"/>
      <path :d="qr.path" fill="#000000"/>
    </svg>
    <text class="access-template-svg-code" x="223" y="57" text-anchor="start" dominant-baseline="middle" :font-size="accessFontSize(assetCode, 4, 28, 2.4) * 10">{{ assetCode }}</text>
    <text class="access-template-svg-name" x="223" y="155" text-anchor="start" dominant-baseline="middle" :font-size="accessFontSize(assetName, 3.8, 28, 1.4) * 10">{{ assetName }}</text>
    <text class="access-template-svg-owner" x="265" y="268" text-anchor="middle" dominant-baseline="middle" :font-size="accessFontSize(ownership, 3.3, 46.8, 2) * 10">{{ ownership }}</text>
  </svg>
</template>
