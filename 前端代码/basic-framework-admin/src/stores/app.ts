/**
 * 应用界面局部状态（侧边栏折叠、悬停展开开关、会话级锁屏状态）。
 */
import { defineStore } from 'pinia';
import { ref } from 'vue';

import { getSessionId, lockSession, sessionLocked } from '@/utils/token';

export const useAppStore = defineStore('app', () => {
  const sidebarCollapsed = ref(false);
  /** 折叠态下是否允许鼠标悬停自动临时展开（对齐原版 Vben 5 sidebar.expandOnHover） */
  const sidebarExpandOnHover = ref(true);
  /**
   * 会话级锁屏状态：由存储中仅含登录会话 ID 的标记派生，与当前会话不一致的标记一律忽略；
   * 不保存任何口令，解锁通过当前账号的正常密码登录完成（见 userStore.unlockByPassword）。
   */
  const isLockScreen = sessionLocked;

  function toggleSidebar() {
    sidebarCollapsed.value = !sidebarCollapsed.value;
  }

  function toggleSidebarExpandOnHover() {
    sidebarExpandOnHover.value = !sidebarExpandOnHover.value;
  }

  /** Locks the current login in all of its tabs; false when signed out or replaced. */
  function lockScreen(): boolean {
    const owner = getSessionId();
    return owner !== null && lockSession(owner);
  }

  return {
    sidebarCollapsed,
    sidebarExpandOnHover,
    isLockScreen,
    toggleSidebar,
    toggleSidebarExpandOnHover,
    lockScreen,
  };
});
