<script setup lang="ts">
import StandardPortalLayout from '../core/layout/StandardPortalLayout.vue'
import AuditLogView from '../features/audit/components/AuditLogView.vue'
</script>

<template>
  <StandardPortalLayout page-title="操作日志" section="system">
    <AuditLogView />
  </StandardPortalLayout>
</template>
