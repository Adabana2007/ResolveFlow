<script setup lang="ts">
import { useToastStore } from '@/stores/auth'

const toast = useToastStore()
</script>

<template>
  <router-view />
  <Teleport to="body">
    <div class="toast-stack" aria-live="polite">
      <div v-for="item in toast.items" :key="item.id" class="toast-item" :class="`toast-${item.kind}`">
        <span class="toast-dot" />
        <span>{{ item.message }}</span>
      </div>
    </div>
  </Teleport>
</template>

<style scoped>
.toast-stack {
  position: fixed;
  top: 20px;
  right: 22px;
  display: flex;
  flex-direction: column;
  gap: 8px;
  z-index: 3000;
  pointer-events: none;
}

.toast-item {
  pointer-events: auto;
  display: flex;
  align-items: center;
  gap: 9px;
  padding: 11px 16px;
  border-radius: 10px;
  font-size: 13px;
  font-weight: 500;
  line-height: 1.45;
  background: #ffffff;
  color: #0f172a;
  border: 1px solid #e2e8f0;
  border-left-width: 4px;
  box-shadow: 0 12px 28px rgba(15, 23, 42, 0.14), 0 2px 6px rgba(15, 23, 42, 0.06);
  max-width: 400px;
}

.toast-dot {
  width: 8px;
  height: 8px;
  border-radius: 50%;
  flex-shrink: 0;
  background: var(--accent-primary);
}

.toast-info {
  border-left-color: var(--accent-primary);
}

.toast-ok {
  border-left-color: var(--signal-ok);
}

.toast-ok .toast-dot {
  background: var(--signal-ok);
}

.toast-warn {
  border-left-color: var(--signal-warn);
}

.toast-warn .toast-dot {
  background: var(--signal-warn);
}

.toast-danger {
  border-left-color: var(--signal-danger);
}

.toast-danger .toast-dot {
  background: var(--signal-danger);
}
</style>
