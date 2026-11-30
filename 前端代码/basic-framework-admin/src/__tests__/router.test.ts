import { createPinia, setActivePinia } from 'pinia';
import { beforeAll, beforeEach, describe, expect, it, vi } from 'vitest';

import type { MenuRouteItem, PermissionInfoResp } from '@/api/auth';
import { router, syncSessionRoutes } from '@/router';
import { useUserStore } from '@/stores/user';
import { clearTokens, getSessionId, setLoginTokens } from '@/utils/token';

const mocks = vi.hoisted(() => ({
  permissionInfo: vi.fn(),
  dictList: vi.fn(),
}));

vi.mock('@/api/auth', async (importOriginal) => ({
  ...(await importOriginal<typeof import('@/api/auth')>()),
  getPermissionInfoApi: mocks.permissionInfo,
}));
vi.mock('@/api/system/dict', async (importOriginal) => ({
  ...(await importOriginal<typeof import('@/api/system/dict')>()),
  getSimpleDictDataListApi: mocks.dictList,
}));
// Route components are only resolved, never rendered; keep the real views out of the module graph.
vi.mock('@/layout/AdminLayout.vue', () => ({ default: { render: () => null } }));
vi.mock('@/views/auth/LoginView.vue', () => ({ default: { render: () => null } }));
vi.mock('@/views/dashboard/DashboardView.vue', () => ({ default: { render: () => null } }));
vi.mock('@/views/profile/ChangePasswordView.vue', () => ({ default: { render: () => null } }));
vi.mock('@/views/error/NotFoundView.vue', () => ({ default: { render: () => null } }));
vi.mock('@/views/system/user/index.vue', () => ({ default: { render: () => null } }));

const SESSION_KEY = 'bf_session';
const DEEP_LINK = '/system/user?status=1&tab=roles#detail';

const MENUS: MenuRouteItem[] = [
  {
    id: 1, parentId: 0, name: '系统管理', path: '/system', keepAlive: true, visible: true,
    children: [{
      id: 2, parentId: 1, name: '用户管理', path: 'user', component: 'system/user/index',
      componentName: 'SystemUser', keepAlive: false, visible: true,
    }],
  },
];

function permissionInfo(passwordChangeRequired = false): PermissionInfoResp {
  return {
    user: {
      id: 1, username: 'biz', nickname: 'Biz', avatar: '', deptId: 1,
      userType: 'business_admin', passwordChangeRequired,
    },
    roles: [],
    permissions: [],
    menus: MENUS,
  };
}

/** Writes storage the way another tab would and delivers the resulting StorageEvent here. */
function peerWrite(key: string, value: string | null): void {
  if (value === null) localStorage.removeItem(key);
  else localStorage.setItem(key, value);
  window.dispatchEvent(new StorageEvent('storage', { key, newValue: value, storageArea: localStorage }));
}

function signIn(passwordChangeRequired = false): void {
  expect(setLoginTokens('access', 'refresh', passwordChangeRequired, undefined, 'business')).toBe(true);
}

describe('router dynamic menus and session guards', () => {
  beforeAll(() => {
    const pinia = createPinia();
    setActivePinia(pinia);
    syncSessionRoutes(pinia);
  });

  beforeEach(async () => {
    vi.clearAllMocks();
    mocks.permissionInfo.mockResolvedValue(permissionInfo());
    mocks.dictList.mockResolvedValue([]);
    clearTokens();
    localStorage.clear();
    await router.replace('/login');
  });

  it('sends a signed-out deep link to login carrying its full path including query and hash', async () => {
    await router.push(DEEP_LINK);
    const route = router.currentRoute.value;
    expect(route.path).toBe('/login');
    expect(route.query.redirect).toBe(DEEP_LINK);
    expect(mocks.permissionInfo).not.toHaveBeenCalled();
  });

  it('registers menu routes on first navigation and lands on the deep link with query and hash', async () => {
    signIn();
    expect(router.hasRoute('SystemUser')).toBe(false);

    await router.push(DEEP_LINK);
    const route = router.currentRoute.value;
    expect(route.name).toBe('SystemUser');
    expect(route.fullPath).toBe(DEEP_LINK);
    expect(route.query).toEqual({ status: '1', tab: 'roles' });
    expect(route.hash).toBe('#detail');
    expect(route.meta).toMatchObject({ title: '用户管理', keepAlive: false });
    expect(route.matched.map((r) => r.name)).toEqual(['RootLayout', 'SystemUser']);
    expect(mocks.permissionInfo).toHaveBeenCalledTimes(1);
    expect(useUserStore().routesLoaded).toBe(true);
    expect(mocks.dictList).toHaveBeenCalledTimes(1);

    // Registered once: later navigation does not refetch, and unknown paths fall through to 404.
    await router.push('/no/such/page');
    expect(router.currentRoute.value.path).toBe('/404');
    expect(mocks.permissionInfo).toHaveBeenCalledTimes(1);
  });

  it('forces the password change page when the server flags it, even for a deep link', async () => {
    mocks.permissionInfo.mockResolvedValue(permissionInfo(true));
    signIn();

    await router.push(DEEP_LINK);
    expect(router.currentRoute.value.path).toBe('/profile/change-password');
    expect(useUserStore().passwordChangeRequired).toBe(true);
    expect(router.hasRoute('SystemUser')).toBe(true);
    expect(mocks.dictList).not.toHaveBeenCalled();

    await router.push(DEEP_LINK);
    expect(router.currentRoute.value.path).toBe('/profile/change-password');
    expect(mocks.permissionInfo).toHaveBeenCalledTimes(1);
  });

  it('forces the password change page before loading menus when the login already requires it', async () => {
    mocks.permissionInfo.mockResolvedValue(permissionInfo(true));
    signIn(true);
    await router.push(DEEP_LINK);
    expect(router.currentRoute.value.path).toBe('/profile/change-password');
    expect(router.currentRoute.value.query).toEqual({});
    expect(mocks.dictList).not.toHaveBeenCalled();
  });

  it('a peer session replacement drops this login\'s routes and reloads them for the new login', async () => {
    signIn();
    await router.push(DEEP_LINK);
    const oldId = getSessionId();

    const newId = 'd'.repeat(32);
    peerWrite(SESSION_KEY, JSON.stringify({
      accessToken: 'peer-access', refreshToken: 'peer-refresh', passwordChangeRequired: false,
      sessionId: newId, loginPlatform: 'business',
    }));
    expect(getSessionId()).toBe(newId);
    expect(getSessionId()).not.toBe(oldId);
    expect(router.hasRoute('SystemUser')).toBe(false);
    expect(useUserStore().routesLoaded).toBe(false);

    await vi.waitFor(() => {
      expect(router.currentRoute.value.path).toBe('/dashboard');
      expect(useUserStore().routesLoaded).toBe(true);
    });
    expect(router.hasRoute('SystemUser')).toBe(true);
    expect(mocks.permissionInfo).toHaveBeenCalledTimes(2);
  });

  it('a peer sign-out returns to the business login entry', async () => {
    signIn();
    await router.push(DEEP_LINK);

    peerWrite(SESSION_KEY, null);
    expect(router.hasRoute('SystemUser')).toBe(false);
    await vi.waitFor(() => {
      expect(router.currentRoute.value.fullPath).toBe('/login?platform=business');
    });
  });
});
