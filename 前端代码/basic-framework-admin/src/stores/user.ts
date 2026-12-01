/**
 * 用户认证状态、角色权限码与后端菜单树存储。
 */
import { CanceledError } from 'axios';
import { defineStore } from 'pinia';
import { ref, watch } from 'vue';

import {
  type CurrentUserInfo,
  getPermissionInfoApi,
  loginApi,
  type LoginReq,
  logoutApi,
  type MenuRouteItem,
  smsLoginApi,
  type SmsLoginReq,
  verifyPasswordLoginApi,
} from '@/api/auth';
import { handleBusinessErrorCode, runWithTokenLock } from '@/api/request';
import { updateUserPasswordApi } from '@/api/system/profile';
import { encryptPassword } from '@/utils/sm2';
import {
  canUnlockSession,
  clearTokens,
  getAccessToken,
  getLockToken,
  getSessionId,
  type LoginPlatform,
  loginSession,
  passwordChangeRequiredFlag,
  platformFromUserType,
  sessionId,
  sessionLocked,
  setLoginTokens,
  setLogoutPending,
  setPasswordChangeRequired,
  setTokens,
  unlockSession,
} from '@/utils/token';

/** Identity of the locked login, captured from already loaded state; holds no credential. */
export interface LockIdentity {
  owner: string;
  username: string;
  userId: string;
  platform: LoginPlatform;
}

/** Best-effort server-side revocation of a token pair this tab will not keep. */
function revokeQuietly(accessToken: string | undefined): void {
  if (!accessToken) return;
  void logoutApi(accessToken).catch(() => {
    // The token expires on its own if revocation fails.
  });
}

export const useUserStore = defineStore('user', () => {
  const userInfo = ref<CurrentUserInfo | null>(null);
  const roles = ref<string[]>([]);
  const permissions = ref<string[]>([]);
  const menus = ref<MenuRouteItem[]>([]);
  const routesLoaded = ref(false);
  const passwordChangeRequired = passwordChangeRequiredFlag;
  // A response from a completed unlock cannot open a subsequently re-locked screen.
  let completedLocks = 0;
  watch(sessionLocked, (locked) => {
    if (!locked) completedLocks += 1;
  }, { flush: 'sync' });

  function clearUserState() {
    userInfo.value = null;
    roles.value = [];
    permissions.value = [];
    menus.value = [];
    routesLoaded.value = false;
  }

  watch(sessionId, clearUserState, { flush: 'sync' });

  /** Rejects results that belong to a login replaced while the request was in flight. */
  function assertSession(startId: string | null) {
    if (getSessionId() !== startId) {
      throw new CanceledError('登录会话已切换');
    }
  }

  async function loginByPassword(params: LoginReq, platform: LoginPlatform = 'super') {
    const startId = getSessionId();
    const res = await loginApi(params, platform);
    if (!setLoginTokens(res.accessToken, res.refreshToken, res.passwordChangeRequired, startId, platform)) {
      throw new CanceledError('登录会话已切换');
    }
    return res;
  }

  async function loginBySms(params: SmsLoginReq) {
    const startId = getSessionId();
    const res = await smsLoginApi(params);
    if (!setLoginTokens(res.accessToken, res.refreshToken, res.passwordChangeRequired, startId, 'business')) {
      throw new CanceledError('登录会话已切换');
    }
    return res;
  }

  async function fetchPermissionInfo() {
    const startId = getSessionId();
    const info = await getPermissionInfoApi();
    assertSession(startId);
    userInfo.value = info.user ?? null;
    if (typeof info.user?.passwordChangeRequired === 'boolean') {
      setPasswordChangeRequired(info.user.passwordChangeRequired, startId);
    }
    roles.value = info.roles ?? [];
    permissions.value = info.permissions ?? [];
    menus.value = info.menus ?? [];
    return info;
  }

  /** Refreshes only the displayed identity; roles, permissions and menus stay aligned with registered routes. */
  async function refreshUserInfo() {
    const startId = getSessionId();
    const info = await getPermissionInfoApi();
    assertSession(startId);
    if (info.user) {
      userInfo.value = info.user;
      if (typeof info.user.passwordChangeRequired === 'boolean') {
        setPasswordChangeRequired(info.user.passwordChangeRequired, startId);
      }
    }
  }

  /** Self-service password change bound to owner; signs that login out locally on success, false if no longer current. */
  async function changeOwnPassword(
    owner: string | null,
    oldPlain: string,
    newPlain: string,
  ): Promise<boolean> {
    if (!owner || getSessionId() !== owner) return false;
    const oldPassword = await encryptPassword(oldPlain);
    if (getSessionId() !== owner) return false;
    const newPassword = await encryptPassword(newPlain);
    if (getSessionId() !== owner) return false;
    await updateUserPasswordApi({ oldPassword, newPassword });
    // The committed change invalidates this login's server sessions; clear only the same login locally.
    return resetState(owner);
  }

  /** Current login's identity for re-verification; null when it cannot be established. */
  function lockIdentity(): LockIdentity | null {
    const owner = getSessionId();
    const user = userInfo.value;
    if (!owner || !user?.username) return null;
    if (user.id === undefined || user.id === null || String(user.id) === '') return null;
    const platform = loginSession.value.platform ?? platformFromUserType(user.userType);
    if (!platform) return null;
    return { owner, username: user.username, userId: String(user.id), platform };
  }

  /**
   * Unlocks by a regular password login of the same account on the same platform.
   * The plaintext is only a parameter here and is encrypted immediately. New tokens are
   * installed (keeping the login ID) and the old pair revoked only while `identity.owner` is
   * still locked with the exact same per-lock nonce. Logout invalidates every pending attempt.
   */
  async function unlockByPassword(
    identity: LockIdentity,
    plainPassword: string,
    captchaVerification?: string,
  ): Promise<void> {
    const completedAtStart = completedLocks;
    const lockTokenAtStart = getLockToken(identity.owner);
    if (!lockTokenAtStart) {
      throw new CanceledError('锁屏会话已变化');
    }
    const expectedLockToken: string = lockTokenAtStart;
    function assertLockedOwner() {
      if (
        !canUnlockSession(identity.owner)
        || getLockToken(identity.owner) !== expectedLockToken
        || completedLocks !== completedAtStart
      ) {
        throw new CanceledError('锁屏会话已变化');
      }
    }
    assertLockedOwner();
    const password = await encryptPassword(plainPassword);
    assertLockedOwner();
    const resp = await verifyPasswordLoginApi(
      { username: identity.username, password, captchaVerification },
      identity.platform,
    );
    const body = resp.data;
    const issued = body?.code === 0 ? body.data : undefined;
    if (!issued?.accessToken) {
      if (typeof body?.code === 'number') handleBusinessErrorCode(body.code);
      throw new Error(body?.msg || '密码校验失败，请重试');
    }
    try {
      if (String(issued.userId) !== identity.userId) {
        throw new Error('身份校验失败，请输入当前账号的登录密码');
      }
      const previousAccess = await runWithTokenLock(identity.owner, () => {
        assertLockedOwner();
        const previous = getAccessToken();
        if (!setTokens(issued.accessToken, issued.refreshToken, issued.passwordChangeRequired, identity.owner)) {
          return null;
        }
        if (!unlockSession(identity.owner, expectedLockToken)) {
          return null;
        }
        return previous;
      });
      if (previousAccess === null) throw new CanceledError('锁屏会话已变化');
      if (previousAccess !== issued.accessToken) revokeQuietly(previousAccess);
    } catch (error) {
      revokeQuietly(issued.accessToken);
      throw error;
    }
  }

  function markRoutesLoaded(loaded: boolean) {
    routesLoaded.value = loaded;
  }

  /** Clears only the login identified by expectedId; returns false if another login is current. */
  function resetState(expectedId: string | null = getSessionId()): boolean {
    if (!clearTokens(expectedId)) return false;
    clearUserState();
    return true;
  }

  async function logout(): Promise<boolean> {
    const startId = getSessionId();
    if (!startId) return resetState(null);
    const token = getAccessToken();
    setLogoutPending(startId, true);
    try {
      if (token) {
        await logoutApi(token).catch(() => undefined);
      }
      // A refresh that started before logout may have retired the bearer we just sent.
      const clearOwner = () => {
        if (getSessionId() !== startId) return null;
        const current = getAccessToken();
        return resetState(startId) ? current : null;
      };
      const lastAccess = await runWithTokenLock(startId, clearOwner).catch(clearOwner);
      if (lastAccess && lastAccess !== token) revokeQuietly(lastAccess);
      return lastAccess !== null;
    } finally {
      setLogoutPending(startId, false);
    }
  }

  return {
    userInfo,
    roles,
    permissions,
    menus,
    routesLoaded,
    passwordChangeRequired,
    loginByPassword,
    loginBySms,
    fetchPermissionInfo,
    refreshUserInfo,
    changeOwnPassword,
    lockIdentity,
    unlockByPassword,
    markRoutesLoaded,
    resetState,
    logout,
  };
});
