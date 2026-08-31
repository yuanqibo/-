import { computed, onMounted, reactive, readonly } from 'vue'
import { fetchDashboardData } from '../api/dashboard.api'
import type { AssetRecord } from '../../assets/types/assets'
import type { ApprovalRecord } from '../../approvals/types/approval'

const state = reactive({ assets: [] as AssetRecord[], disposedCount: 0, requests: [] as ApprovalRecord[], loading: false, errorMessage: '' })

const load = async (): Promise<void> => {
  state.loading = true
  state.errorMessage = ''
  try {
    const payload = await fetchDashboardData()
    state.assets = payload.assets
    state.disposedCount = payload.disposedCount
    state.requests = payload.requests as ApprovalRecord[]
  } catch (error) {
    state.errorMessage = error instanceof Error ? error.message : '首页数据加载失败'
  } finally {
    state.loading = false
  }
}

export const useDashboard = () => {
  onMounted(() => void load())
  return {
    state: readonly(state),
    assets: computed(() => state.assets),
    disposedCount: computed(() => state.disposedCount),
    requests: computed(() => state.requests),
    load
  }
}
