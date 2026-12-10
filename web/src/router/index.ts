import { createRouter, createWebHistory } from 'vue-router'
import { useAuthStore } from '@/stores/auth'
import WorkbenchLayout from '@/layouts/WorkbenchLayout.vue'

const router = createRouter({
  history: createWebHistory(),
  routes: [
    {
      path: '/login',
      name: 'login',
      component: () => import('@/views/LoginView.vue'),
      meta: { public: true },
    },
    {
      path: '/',
      component: WorkbenchLayout,
      redirect: '/tickets',
      children: [
        {
          path: 'tickets',
          name: 'tickets',
          component: () => import('@/views/TicketHallView.vue'),
        },
        {
          path: 'tickets/:id',
          name: 'ticket-detail',
          component: () => import('@/views/TicketDetailView.vue'),
        },
        {
          path: 'approvals',
          name: 'approvals',
          component: () => import('@/views/ApprovalCenterView.vue'),
          meta: { staffOnly: true },
        },
        {
          path: 'knowledge/drafts',
          name: 'knowledge-drafts',
          component: () => import('@/views/KnowledgeDraftsView.vue'),
          meta: { staffOnly: true },
        },
        {
          path: 'knowledge',
          name: 'knowledge',
          component: () => import('@/views/KnowledgeBaseView.vue'),
          meta: { staffOnly: true },
        },
        {
          path: 'analytics',
          name: 'analytics',
          component: () => import('@/views/ServiceAnalyticsView.vue'),
          meta: { staffOnly: true },
        },
        {
          path: 'team',
          name: 'team',
          component: () => import('@/views/TeamManagementView.vue'),
          meta: { staffOnly: true, adminOnly: true },
        },
        // 兼容旧路径重定向
        { path: 'review', redirect: '/approvals' },
        { path: 'ops', redirect: '/analytics' },
      ],
    },
  ],
})

router.beforeEach((to) => {
  const auth = useAuthStore()
  if (!to.meta.public && !auth.isAuthenticated) {
    return '/login'
  }
  if (to.path === '/login' && auth.isAuthenticated) {
    return '/tickets'
  }
  if (to.meta.staffOnly && !auth.isStaff) {
    return '/tickets'
  }
  if (to.meta.adminOnly && !auth.isAdmin) {
    return '/tickets'
  }
  return true
})

export default router
