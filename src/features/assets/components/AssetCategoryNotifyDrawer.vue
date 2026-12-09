<script setup lang="ts">
import { computed, nextTick, reactive, ref, watch } from 'vue'
import { ElMessage } from 'element-plus'
import { searchDirectoryPeople } from '../api/assets.api'
import type {
  CatalogNode,
  CategoryNotifyRule,
  DirectoryPerson
} from '../types/assets'

const props = defineProps<{
  modelValue: boolean
  categories: CatalogNode[]
  rules: CategoryNotifyRule[]
  canEdit: boolean
  saving: boolean
}>()

const emit = defineEmits<{
  'update:modelValue': [value: boolean]
  save: [rules: CategoryNotifyRule[]]
}>()

const notifyTypeOptions = [
  { value: 'request-borrow', label: '借用申请' },
  { value: 'request-return', label: '归还/退库申请' },
  { value: 'request-handover', label: '交接申请' },
  { value: 'return', label: '退库完成' },
  { value: 'borrow-return', label: '借用归还完成' },
  { value: 'handover-complete', label: '交接完成' },
  { value: 'handover-reject', label: '交接退回' },
  { value: 'handover-cancel', label: '交接取消' }
]
const allNotifyTypes = notifyTypeOptions.map((item) => item.value)

type FlatCategory = { id: string; name: string; path: string }

const draftRules = ref<CategoryNotifyRule[]>([])
const editorOpen = ref(false)
const editorRef = ref<HTMLElement | null>(null)
const editingIndex = ref(-1)
const people = ref<DirectoryPerson[]>([])
const peopleLoading = ref(false)
let peopleRequestSeq = 0

const blankEditor = (): CategoryNotifyRule => ({
  categoryIds: [],
  categoryNames: [],
  recipients: [],
  notifyTypes: [...allNotifyTypes],
  inheritChildren: true
})

const editor = reactive<CategoryNotifyRule>(blankEditor())

const clone = <T,>(value: T): T => JSON.parse(JSON.stringify(value)) as T

const flattenCategories = (nodes: CatalogNode[], ancestors: string[] = []): FlatCategory[] =>
  nodes.flatMap((node) => {
    const path = [...ancestors, node.name]
    return [
      { id: node.id, name: node.name, path: path.join(' / ') },
      ...flattenCategories(node.children || [], path)
    ]
  })

const flatCategories = computed(() => flattenCategories(props.categories))
const categoryIndex = computed(() => new Map(flatCategories.value.map((item) => [item.id, item])))
const flatCategoryOptions = computed(() =>
  flatCategories.value.map((item) => ({ value: item.id, label: item.name })))

type StoredCategoryNotifyRule = Partial<CategoryNotifyRule> & {
  categoryId?: string
  categoryName?: string
}

const normalizeRule = (rule: StoredCategoryNotifyRule): CategoryNotifyRule => {
  const sourceIds = Array.isArray(rule.categoryIds) ? rule.categoryIds : rule.categoryId ? [rule.categoryId] : []
  const categoryIds = Array.from(new Set(
    sourceIds.map((value) => String(value || '').trim()).filter(Boolean)
  ))
  const sourceNames = Array.isArray(rule.categoryNames) ? rule.categoryNames : rule.categoryName ? [rule.categoryName] : []
  const categoryNames = categoryIds.map((id, index) =>
    categoryIndex.value.get(id)?.name || String(sourceNames[index] || '') || id)
  return {
    categoryIds,
    categoryNames,
    recipients: clone(rule.recipients || []),
    notifyTypes: clone(rule.notifyTypes || [...allNotifyTypes]),
    inheritChildren: rule.inheritChildren !== false
  }
}

const usedCategoryIds = computed(() => new Set(
  draftRules.value
    .filter((_, index) => index !== editingIndex.value)
    .flatMap((rule) => rule.categoryIds)
))

const markDisabled = (nodes: CatalogNode[]): Array<CatalogNode & { disabled?: boolean }> =>
  nodes.map((node) => ({
    ...node,
    disabled: usedCategoryIds.value.has(node.id),
    children: markDisabled(node.children || [])
  }))

const categoryOptions = computed(() => markDisabled(props.categories))

const recipientOptions = computed(() => {
  const result = new Map<string, DirectoryPerson>()
  people.value.forEach((person) => result.set(person.subject, person))
  editor.recipients.forEach((recipient) => {
    if (!recipient.subject || result.has(recipient.subject)) return
    result.set(recipient.subject, {
      subject: recipient.subject,
      name: recipient.name,
      email: recipient.email || '',
      account: '',
      department: '',
      company: ''
    })
  })
  return [...result.values()]
})

const searchPeople = async (query: string): Promise<void> => {
  const keyword = query.trim()
  const requestSeq = ++peopleRequestSeq
  peopleLoading.value = true
  try {
    const result = await searchDirectoryPeople(keyword)
    if (requestSeq === peopleRequestSeq) people.value = result
  } catch {
    if (requestSeq === peopleRequestSeq) ElMessage.warning('员工目录查询失败，请稍后重试')
  } finally {
    if (requestSeq === peopleRequestSeq) peopleLoading.value = false
  }
}

const onRecipientsChange = (): void => {
  void searchPeople('')
}

const resetEditor = (): void => {
  Object.assign(editor, blankEditor())
  editingIndex.value = -1
  editorOpen.value = false
}

const startAdd = (): void => {
  Object.assign(editor, blankEditor())
  editingIndex.value = -1
  editorOpen.value = true
  void searchPeople('')
}

const startEdit = (index: number): void => {
  const rule = draftRules.value[index]
  if (!rule) return
  Object.assign(editor, normalizeRule(rule))
  editingIndex.value = index
  editorOpen.value = true
  void searchPeople('')
}

const onCategoriesChange = (categoryIds: string[]): void => {
  editor.categoryNames = categoryIds
    .map((categoryId) => categoryIndex.value.get(categoryId)?.name || categoryId)
}

const saveEditor = (): void => {
  if (!props.canEdit) return
  if (!editor.categoryIds.length) {
    ElMessage.warning('请选择资产分类')
    return
  }
  if (!editor.recipients.length) {
    ElMessage.warning('请至少添加一个提醒接收人')
    return
  }
  if (!editor.notifyTypes.length) {
    ElMessage.warning('请至少选择一种提醒动作')
    return
  }
  const selected = new Set(editor.categoryIds)
  const duplicate = draftRules.value.some((rule, index) =>
    index !== editingIndex.value && rule.categoryIds.some((categoryId) => selected.has(categoryId)))
  if (duplicate) {
    ElMessage.warning('所选资产分类中已有规则配置，请直接编辑已有规则')
    return
  }
  const next = normalizeRule(clone(editor))
  if (editingIndex.value >= 0) draftRules.value.splice(editingIndex.value, 1, next)
  else draftRules.value.push(next)
  resetEditor()
}

const removeRule = (index: number): void => {
  if (!props.canEdit) return
  draftRules.value.splice(index, 1)
}

const close = (): void => {
  resetEditor()
  emit('update:modelValue', false)
}

const submit = (): void => {
  if (!props.canEdit || props.saving) return
  if (editorOpen.value) {
    ElMessage.warning('请先保存或取消当前规则')
    return
  }
  emit('save', clone(draftRules.value))
}

const categoryPath = (rule: CategoryNotifyRule, index: number): string =>
  categoryIndex.value.get(rule.categoryIds[index])?.path || rule.categoryNames[index] || ''

const isAllNotifyTypes = (rule: CategoryNotifyRule): boolean =>
  rule.notifyTypes.length === allNotifyTypes.length

const scopeLabel = (rule: CategoryNotifyRule): string =>
  isAllNotifyTypes(rule) ? '全部提醒' : `${rule.notifyTypes.length} 项动作`

const scopeTitle = (rule: CategoryNotifyRule): string =>
  rule.notifyTypes
    .map((value) => notifyTypeOptions.find((item) => item.value === value)?.label || value)
    .join('、')

const coveredCategoryCount = computed(() => new Set(
  draftRules.value.flatMap((rule) => rule.categoryIds)
).size)

const recipientCount = computed(() => new Set(
  draftRules.value.flatMap((rule) => rule.recipients.map((person) => person.subject))
).size)

const recipientNames = (rule: CategoryNotifyRule): string =>
  rule.recipients.map((person) => person.name).join('、')

watch(editorOpen, (open) => {
  if (!open) return
  nextTick(() => editorRef.value?.scrollIntoView({ block: 'nearest', behavior: 'smooth' }))
})

watch(() => props.modelValue, (open) => {
  if (!open) {
    resetEditor()
    return
  }
  draftRules.value = (props.rules || []).map((rule) => normalizeRule(clone(rule)))
  resetEditor()
}, { immediate: true })
</script>

<template>
  <el-drawer
    :model-value="modelValue"
    size="min(800px, 94vw)"
    class="category-notify-drawer"
    append-to-body
    destroy-on-close
    @update:model-value="emit('update:modelValue', $event)"
  >
    <template #header>
      <div class="cn-head">
        <div class="cn-head-text">
          <h2>飞书提醒</h2>
          <p>按资产分类指定飞书动作提醒的接收人</p>
        </div>
      </div>
    </template>

    <div class="cn-body">
      <div class="cn-stats">
        <div class="cn-stat">
          <span>提醒规则</span>
          <strong>{{ draftRules.length }}</strong>
        </div>
        <div class="cn-stat">
          <span>覆盖分类</span>
          <strong>{{ coveredCategoryCount }}</strong>
        </div>
        <div class="cn-stat">
          <span>接收人</span>
          <strong>{{ recipientCount }}</strong>
        </div>
      </div>

      <p class="cn-hint">
        <svg viewBox="0 0 24 24" fill="currentColor" aria-hidden="true">
          <path d="M12 2a10 10 0 1 0 0 20 10 10 0 0 0 0-20Zm0 5a1.2 1.2 0 0 1 1.2 1.2v4.6a1.2 1.2 0 0 1-2.4 0V8.2A1.2 1.2 0 0 1 12 7Zm0 9.4a1.3 1.3 0 1 0 0 2.6 1.3 1.3 0 0 0 0-2.6Z" />
        </svg>
        <span>未单独配置的分类会<em>自动继承最近上级分类</em>；顶级分类也未配置时，继续发送给现有的资产审批 / 运营管理员。员工本人的结果通知不受影响。</span>
      </p>

      <div class="cn-section">
        <div class="cn-section-head">
          <strong>提醒规则 <span>共 {{ draftRules.length }} 条</span></strong>
          <el-button v-if="!editorOpen" type="primary" size="small" :disabled="!canEdit" @click="startAdd">＋ 新增规则</el-button>
        </div>

        <div v-if="editorOpen" ref="editorRef" class="cn-editor cn-notify-editor">
          <div class="cn-editor-head">
            <div class="cn-editor-title">
              <strong>{{ editingIndex >= 0 ? '编辑提醒规则' : '新增提醒规则' }}</strong>
              <span>可同时覆盖多个分类，接收人从飞书通讯录中选择</span>
            </div>
            <button type="button" class="cn-editor-close" aria-label="关闭编辑" @click="resetEditor">
              <svg viewBox="0 0 24 24" aria-hidden="true">
                <path d="M18.3 5.7a1 1 0 0 0-1.4 0L12 10.6 7.1 5.7a1 1 0 1 0-1.4 1.4L10.6 12l-4.9 4.9a1 1 0 0 0 1.4 1.4L12 13.4l4.9 4.9a1 1 0 0 0 1.4-1.4L13.4 12l4.9-4.9a1 1 0 0 0 0-1.4Z" />
              </svg>
            </button>
          </div>
          <el-form label-position="top" class="cn-form">
            <div class="cn-form-grid">
              <el-form-item label="资产分类（可多选）" required>
                <el-tree-select
                  v-model="editor.categoryIds"
                  :data="categoryOptions"
                  :cache-data="flatCategoryOptions"
                  :props="{ label: 'name', children: 'children', disabled: 'disabled' }"
                  node-key="id"
                  multiple
                  show-checkbox
                  check-strictly
                  :render-after-expand="false"
                  placeholder="请选择资产分类"
                  class="cn-full"
                  @change="onCategoriesChange"
                />
              </el-form-item>
              <el-form-item label="提醒接收人" required>
                <el-select
                  v-model="editor.recipients"
                  multiple
                  filterable
                  remote
                  :reserve-keyword="false"
                  value-key="subject"
                  :remote-method="searchPeople"
                  :loading="peopleLoading"
                  placeholder="搜索姓名、工号或邮箱"
                  class="cn-full"
                  @change="onRecipientsChange"
                >
                  <el-option
                    v-for="person in recipientOptions"
                    :key="person.subject"
                    :label="person.department ? `${person.name}（${person.department}）` : person.name"
                    :value="person"
                  />
                </el-select>
              </el-form-item>
            </div>
            <el-form-item label="提醒动作" required>
              <div class="cn-types">
                <el-checkbox-group v-model="editor.notifyTypes">
                  <el-checkbox v-for="item in notifyTypeOptions" :key="item.value" :value="item.value">
                    {{ item.label }}
                  </el-checkbox>
                </el-checkbox-group>
              </div>
            </el-form-item>
            <div class="cn-switch-row">
              <div>
                <strong>子分类继承</strong>
                <span>子分类未单独配置时，沿用本规则的接收人</span>
              </div>
              <el-switch v-model="editor.inheritChildren" />
            </div>
          </el-form>
          <div class="cn-editor-actions">
            <el-button @click="resetEditor">取消</el-button>
            <el-button type="primary" :disabled="!canEdit" @click="saveEditor">保存</el-button>
          </div>
        </div>
        <template v-else>
          <div v-if="!draftRules.length" class="cn-empty">
            <span class="cn-empty-icon" aria-hidden="true">
              <svg viewBox="0 0 24 24" fill="none" stroke="currentColor" stroke-width="1.6" stroke-linecap="round" stroke-linejoin="round">
                <path d="M18 8A6 6 0 0 0 6 8c0 7-3 9-3 9h18s-3-2-3-9" />
                <path d="M13.73 21a2 2 0 0 1-3.46 0" />
              </svg>
            </span>
            <strong>还没有分类提醒规则</strong>
            <p>默认由现有审批 / 运营管理员接收；点击右上角「＋ 新增规则」可按分类指定接收人。</p>
          </div>

          <el-table v-else :data="draftRules" class="cn-table">
            <el-table-column label="资产分类" width="216">
              <template #default="{ row }">
                <div class="cn-category-list">
                  <span
                    v-for="(name, index) in row.categoryNames"
                    :key="`${row.categoryIds[index]}-${index}`"
                    class="cn-category-chip"
                    :class="{ 'is-wide': name.length > 5 }"
                    :title="categoryPath(row, index)"
                  >{{ name }}</span>
                </div>
              </template>
            </el-table-column>
            <el-table-column label="接收人" min-width="170">
              <template #default="{ row }">
                <div class="cn-person-list" :title="recipientNames(row)">
                  <span v-for="person in row.recipients.slice(0, 3)" :key="person.subject" class="cn-person">{{ person.name }}</span>
                  <span v-if="row.recipients.length > 3" class="cn-person cn-person-more">+{{ row.recipients.length - 3 }}</span>
                </div>
              </template>
            </el-table-column>
            <el-table-column label="提醒范围" width="118">
              <template #default="{ row }">
                <span class="cn-scope" :class="{ 'is-all': isAllNotifyTypes(row) }" :title="scopeTitle(row)">{{ scopeLabel(row) }}</span>
              </template>
            </el-table-column>
            <el-table-column label="子分类继承" width="96" align="center">
              <template #default="{ row }">
                <span class="cn-inherit" :class="{ 'is-on': row.inheritChildren }">{{ row.inheritChildren ? '继承' : '不继承' }}</span>
              </template>
            </el-table-column>
            <el-table-column label="操作" width="90" align="center">
              <template #default="{ $index }">
                <div class="cn-row-actions">
                  <button class="link" type="button" :disabled="!canEdit" @click="startEdit($index)">编辑</button>
                  <span class="action-separator">|</span>
                  <button class="link danger" type="button" :disabled="!canEdit" @click="removeRule($index)">删除</button>
                </div>
              </template>
            </el-table-column>
          </el-table>

          <div v-if="draftRules.length" class="cn-rule-cards">
            <article v-for="(row, index) in draftRules" :key="`rule-card-${index}`" class="cn-rule-card">
              <div class="cn-category-list">
                <span
                  v-for="(name, nameIndex) in row.categoryNames"
                  :key="`${row.categoryIds[nameIndex]}-card-${nameIndex}`"
                  class="cn-category-chip"
                  :class="{ 'is-wide': name.length > 5 }"
                  :title="categoryPath(row, nameIndex)"
                >{{ name }}</span>
              </div>
              <div class="cn-rule-card-fields">
                <div class="cn-rule-card-field">
                  <span class="cn-rule-card-label">接收人</span>
                  <div class="cn-person-list">
                    <span v-for="person in row.recipients" :key="person.subject" class="cn-person">{{ person.name }}</span>
                  </div>
                </div>
                <div class="cn-rule-card-field">
                  <span class="cn-rule-card-label">提醒范围</span>
                  <span class="cn-scope" :class="{ 'is-all': isAllNotifyTypes(row) }" :title="scopeTitle(row)">{{ scopeLabel(row) }}</span>
                </div>
                <div class="cn-rule-card-field">
                  <span class="cn-rule-card-label">子分类继承</span>
                  <span class="cn-inherit" :class="{ 'is-on': row.inheritChildren }">{{ row.inheritChildren ? '继承' : '不继承' }}</span>
                </div>
              </div>
              <div class="cn-row-actions cn-rule-card-actions">
                <button class="link" type="button" :disabled="!canEdit" @click="startEdit(index)">编辑</button>
                <span class="action-separator">|</span>
                <button class="link danger" type="button" :disabled="!canEdit" @click="removeRule(index)">删除</button>
              </div>
            </article>
          </div>
        </template>
      </div>

      <p class="cn-note">混合分类的提醒会按接收人拆分，每个人只会看到自己负责分类下的资产明细。</p>
    </div>

    <template #footer>
      <div class="cn-footer">
        <span>未配置分类继续由现有审批 / 运营管理员接收</span>
        <div>
          <el-button @click="close">取消</el-button>
          <el-button type="primary" :disabled="!canEdit" :loading="saving" @click="submit">保存配置</el-button>
        </div>
      </div>
    </template>

  </el-drawer>
</template>

<style scoped>
.category-notify-drawer :deep(.el-drawer) { border-radius: 16px 0 0 16px; box-shadow: -12px 0 40px rgba(15, 60, 95, .12); background: #fff; }
.category-notify-drawer :deep(.el-drawer__header) { margin: 0; padding: 22px 26px 16px; border-bottom: 1px solid #f0f2f5; background: #fff; }
.category-notify-drawer :deep(.el-drawer__body) { padding: 18px 26px 0; background: #fff; }
.category-notify-drawer :deep(.el-drawer__footer) { padding: 14px 26px 18px; border-top: 1px solid #f0f2f5; background: #fff; }

.cn-head { display: flex; align-items: center; justify-content: space-between; gap: 12px; width: 100%; }
.cn-head-text h2 { margin: 0; color: #1f2937; font-size: 18px; font-weight: 600; letter-spacing: .2px; }
.cn-head-text p { margin: 5px 0 0; color: #8a94a6; font-size: 12px; }

.cn-body { color: #344054; }
.cn-stats { display: grid; grid-template-columns: repeat(3, minmax(0, 1fr)); gap: 14px; margin-bottom: 14px; }
.cn-stat { display: flex; flex-direction: column; gap: 7px; padding: 11px 15px; border: 1px solid #e9eef6; border-radius: 8px; background: #fff; }
.cn-stat span { color: #7c8798; font-size: 12px; line-height: 1.4; }
.cn-stat strong { color: #1f2937; font-size: 18px; font-weight: 600; line-height: 1.2; }

.cn-hint { display: flex; align-items: flex-start; gap: 8px; margin: 0 0 16px; padding: 9px 12px; border: 1px solid #d9edfb; border-radius: 8px; background: #f2f9ff; color: #5b7286; font-size: 12px; line-height: 1.65; }
.cn-hint svg { flex: 0 0 14px; width: 14px; height: 14px; margin-top: 2px; color: #2f8fc4; }
.cn-hint em { color: #2b7ca8; font-style: normal; }

.cn-section-head { display: flex; align-items: center; justify-content: space-between; gap: 12px; margin-bottom: 10px; }
.cn-section-head strong { color: #1f2937; font-size: 14px; font-weight: 600; }
.cn-section-head strong span { margin-left: 6px; color: #8a94a6; font-size: 12px; font-weight: 400; }
.cn-section-head :deep(.el-button) { height: 30px; padding: 0 12px; border-radius: 4px; font-size: 12.5px; }

.cn-note { margin: 10px 0 0; padding: 8px 12px; border-radius: 6px; background: #f7f8fa; color: #7d8a99; font-size: 12px; line-height: 1.6; }

.cn-empty { display: flex; flex-direction: column; align-items: center; justify-content: center; min-height: 200px; padding: 28px 20px; border: 1px dashed #dfe8f2; border-radius: 12px; background: #fbfdff; text-align: center; }
.cn-empty-icon { display: flex; align-items: center; justify-content: center; width: 44px; height: 44px; margin-bottom: 12px; border-radius: 13px; background: #eef7ff; color: #4d9fce; }
.cn-empty-icon svg { width: 21px; height: 21px; }
.cn-empty strong { color: #344054; font-size: 13.5px; font-weight: 600; }
.cn-empty p { max-width: 540px; margin: 6px 0 16px; color: #98a2b3; font-size: 12px; line-height: 1.65; }
.cn-empty :deep(.el-button) { height: 30px; padding: 0 12px; border-radius: 7px; font-size: 12.5px; }

.cn-table { border: 1px solid #e9eef5; border-radius: 8px; overflow: hidden; background: #fff; }
.cn-table :deep(.el-table) { --el-table-border-color: #f1f4f9; }
.cn-table :deep(.el-table__header),
.cn-table :deep(.el-table__body) { min-width: 0; }
.cn-table :deep(.el-table__header th) { height: 38px; padding: 0; background: #f7f9fc; color: #6b7684; font-size: 12px; font-weight: 500; letter-spacing: .2px; }
.cn-table :deep(.el-table__row td) { padding: 8px 0; border-bottom-color: #f2f5fa; }
.cn-table :deep(.el-table__row:hover > td) { background: #f8fbff; }
.cn-table :deep(.el-table__inner-wrapper::before) { display: none; }
.cn-table :deep(.cell) { padding-left: 12px; padding-right: 12px; }
.cn-category-list { display: grid; grid-template-columns: repeat(2, minmax(0, 1fr)); gap: 6px 8px; align-items: center; }
.cn-category-chip { display: block; box-sizing: border-box; height: 24px; padding: 0 9px; border: 1px solid #d8ecfb; border-radius: 6px; background: #eff8ff; color: #17608a; font-size: 12px; font-weight: 600; line-height: 22px; text-align: center; white-space: nowrap; }
.cn-category-chip.is-wide { grid-column: span 2; }
.cn-rule-cards { display: none; }
.cn-rule-card { padding: 12px; border: 1px solid #e9eef5; border-radius: 9px; background: #fff; }
.cn-rule-card .cn-category-list { margin-bottom: 10px; }
.cn-rule-card-fields { display: flex; flex-wrap: wrap; gap: 8px 18px; }
.cn-rule-card-field { display: flex; align-items: center; gap: 6px; font-size: 12px; }
.cn-rule-card-label { color: #8a95a5; font-size: 11.5px; }
.cn-rule-card-actions { justify-content: flex-end; margin-top: 10px; padding-top: 9px; border-top: 1px solid #f1f4f9; }
.cn-rule-card-actions .link { padding: 0; border: none; background: transparent; color: #17608a; font-size: 12px; cursor: pointer; }
.cn-rule-card-actions .link.danger { color: #d14343; }
.cn-rule-card-actions .link:disabled { color: #b8c2cf; cursor: not-allowed; }
.cn-person-list { display: flex; flex-wrap: wrap; gap: 4px 5px; }
.cn-person { display: inline-flex; align-items: center; height: 21px; padding: 0 7px; border-radius: 11px; background: #f4f7fa; color: #44576b; font-size: 11.5px; white-space: nowrap; }
.cn-person::before { content: ''; width: 4px; height: 4px; margin-right: 4px; border-radius: 50%; background: #1296db; }
.cn-person-more { background: #f7f9fc; color: #8a95a5; }
.cn-scope { display: inline-flex; align-items: center; height: 22px; padding: 0 8px; border-radius: 6px; background: #f3f5f9; color: #516274; font-size: 11.5px; white-space: nowrap; }
.cn-scope.is-all { background: #eef8fd; color: #0f6f96; font-weight: 600; }
.cn-inherit { display: inline-flex; align-items: center; height: 22px; padding: 0 8px; border-radius: 11px; background: #f3f5f9; color: #8b95a5; font-size: 11.5px; white-space: nowrap; }
.cn-inherit.is-on { background: #edf9f2; color: #18794e; }
.cn-row-actions { display: flex; align-items: center; justify-content: center; white-space: nowrap; }
.cn-row-actions .link { font-size: 12px; }
.cn-row-actions .link.danger { color: #d14343; }
.cn-row-actions .link:disabled { color: #b8c2cf; cursor: not-allowed; }
.cn-row-actions .action-separator { margin: 0 4px; color: #dde3ec; }

.cn-footer { display: flex; align-items: center; justify-content: space-between; width: 100%; gap: 16px; }
.cn-footer > span { color: #98a2b3; font-size: 11.5px; line-height: 1.6; }
.cn-footer > div { display: flex; align-items: center; gap: 4px; }
.cn-footer :deep(.el-button) { height: 32px; border-radius: 7px; font-size: 13px; }

.cn-editor { padding: 16px 18px 14px; border: 1px solid #d8e7f5; border-radius: 10px; background: #fbfdff; }
.cn-editor-head { display: flex; align-items: flex-start; justify-content: space-between; gap: 12px; margin-bottom: 14px; }
.cn-editor-title strong { display: block; color: #1f2937; font-size: 14px; font-weight: 600; }
.cn-editor-title span { display: block; margin-top: 3px; color: #8a95a5; font-size: 11.5px; line-height: 1.5; }
.cn-editor-close { flex: 0 0 auto; display: flex; align-items: center; justify-content: center; width: 24px; height: 24px; padding: 0; border: none; border-radius: 6px; background: transparent; color: #9aa5b4; cursor: pointer; }
.cn-editor-close:hover { background: #eef4fa; color: #516274; }
.cn-editor-close svg { width: 14px; height: 14px; fill: currentColor; }
.cn-editor-actions { display: flex; align-items: center; justify-content: flex-end; gap: 8px; margin-top: 2px; padding-top: 12px; border-top: 1px solid #eef3f9; }
.cn-editor-actions :deep(.el-button) { height: 32px; border-radius: 7px; font-size: 13px; }
.cn-form-grid { display: grid; grid-template-columns: repeat(2, minmax(0, 1fr)); gap: 16px; margin-bottom: 16px; }
.cn-form-grid :deep(.el-form-item) { min-width: 0; margin-bottom: 0; }
.cn-form-grid :deep(.el-form-item__content) { min-width: 0; }
.cn-form-grid :deep(.el-select),
.cn-form-grid :deep(.el-tree-select) { width: 100%; min-width: 0; }
.cn-form :deep(.el-form-item__label) { padding-bottom: 6px; color: #344054; font-size: 12.5px; font-weight: 600; line-height: 1.3; }
.cn-form :deep(.el-form-item) { margin-bottom: 16px; }
.cn-form-grid :deep(.el-form-item) { margin-bottom: 0; }
.cn-form :deep(.el-input__wrapper),
.cn-form :deep(.el-select__wrapper) { min-height: 32px; border-radius: 7px; box-shadow: 0 0 0 1px #e2e8f1 inset; }
.cn-form :deep(.el-input__wrapper.is-focus),
.cn-form :deep(.el-select__wrapper.is-focused) { box-shadow: 0 0 0 1px #7cc7ea inset; }
.cn-full { width: 100%; }
.cn-types { width: 100%; }
.cn-types :deep(.el-checkbox-group) { display: flex; flex-wrap: wrap; gap: 8px; }
.cn-types :deep(.el-checkbox) { flex: 0 0 auto; height: 32px; margin: 0; padding: 0 12px; border: 1px solid #e4eaf2; border-radius: 7px; background: #fff; transition: border-color .2s, background .2s; }
.cn-types :deep(.el-checkbox__label) { color: #405066; font-size: 12px; white-space: nowrap; }
.cn-types :deep(.el-checkbox.is-checked) { border-color: #8ed0ee; background: #f3faff; }
.cn-types :deep(.el-checkbox.is-checked .el-checkbox__label) { color: #0f6f96; font-weight: 600; }
.cn-switch-row { display: flex; align-items: center; justify-content: space-between; gap: 16px; margin: 0; padding: 11px 12px; border: 1px solid #edf1f7; border-radius: 9px; background: #fafbfd; }
.cn-switch-row strong { display: block; color: #344054; font-size: 12.5px; }
.cn-switch-row span { display: block; margin-top: 2px; color: #98a2b3; font-size: 11.5px; line-height: 1.4; }

@media (max-width: 680px) {
  .cn-stats { grid-template-columns: 1fr; gap: 8px; }
  .cn-section-head { align-items: flex-start; }
  .cn-form-grid { grid-template-columns: 1fr; gap: 16px; }
  .cn-footer { align-items: flex-start; flex-direction: column; }
  .cn-footer > span { line-height: 1.5; }
  .cn-footer > div { width: 100%; justify-content: flex-end; }
}

@media (max-width: 800px) {
  .cn-table { display: none !important; }
  .cn-rule-cards { display: grid; gap: 10px; }
}

@media (max-width: 520px) {
  .cn-section-head { flex-wrap: wrap; }
}
</style>
