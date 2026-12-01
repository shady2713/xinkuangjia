import { createPinia, setActivePinia } from 'pinia';
import { afterEach, beforeEach, describe, expect, it, vi } from 'vitest';

import { useAppStore } from '@/stores/app';
import {
  clearTokens,
  getLockToken,
  getSessionId,
  isSessionLocked,
  lockSession,
  setLoginTokens,
  setTokens,
  unlockSession,
} from '@/utils/token';

const SESSION_KEY = 'bf_session';
const lockKey = (id: string) => `bf_lock:${id}`;
const lockTokenPattern = (id: string) => new RegExp(`^${id}:[0-9a-f]{24}$`);

/** Writes storage the way another tab would and delivers the resulting StorageEvent here. */
function peerWrite(key: string, value: string | null): void {
  if (value === null) localStorage.removeItem(key);
  else localStorage.setItem(key, value);
  window.dispatchEvent(new StorageEvent('storage', { key, newValue: value, storageArea: localStorage }));
}

function lockKeys(): string[] {
  const keys: string[] = [];
  for (let i = 0; i < localStorage.length; i += 1) {
    const k = localStorage.key(i);
    if (k !== null && k.startsWith('bf_lock:')) keys.push(k);
  }
  return keys.sort();
}

function signIn(access = 'a1', refresh = 'r1'): string {
  expect(setLoginTokens(access, refresh, false, undefined, 'business')).toBe(true);
  const id = getSessionId();
  expect(id).toMatch(/^[0-9a-f]{32}$/);
  return id as string;
}

describe('session-scoped screen lock', () => {
  beforeEach(() => {
    setActivePinia(createPinia());
    localStorage.clear();
    clearTokens();
  });

  afterEach(() => {
    vi.unstubAllGlobals();
    clearTokens();
    localStorage.clear();
  });

  it('locks only under the current session key with a per-lock nonce token', () => {
    const id = signIn();
    const app = useAppStore();
    expect(app.isLockScreen).toBe(false);

    expect(app.lockScreen()).toBe(true);
    expect(app.isLockScreen).toBe(true);
    expect(isSessionLocked()).toBe(true);
    expect(lockKeys()).toEqual([lockKey(id)]);
    expect(localStorage.getItem(lockKey(id))).toMatch(lockTokenPattern(id));
    // Auth record shape is unchanged by locking.
    expect(Object.keys(JSON.parse(localStorage.getItem(SESSION_KEY) as string)).sort()).toEqual(
      ['accessToken', 'loginPlatform', 'passwordChangeRequired', 'refreshToken', 'sessionId'],
    );
  });

  it('stays locked across token refresh of the same session', () => {
    const id = signIn();
    const app = useAppStore();
    app.lockScreen();
    const lockToken = localStorage.getItem(lockKey(id));
    expect(lockToken).toMatch(lockTokenPattern(id));

    expect(setTokens('a2', 'r1', undefined, id)).toBe(true);
    expect(getSessionId()).toBe(id);
    expect(app.isLockScreen).toBe(true);
    expect(localStorage.getItem(lockKey(id))).toBe(lockToken);

    // A peer tab's refresh of the same session (storage event) keeps it locked too.
    const rec = JSON.parse(localStorage.getItem(SESSION_KEY) as string);
    peerWrite(SESSION_KEY, JSON.stringify({ ...rec, accessToken: 'a3' }));
    expect(getSessionId()).toBe(id);
    expect(app.isLockScreen).toBe(true);
  });

  it('follows same-session peer lock and unlock through storage events', () => {
    const id = signIn();
    const app = useAppStore();

    peerWrite(lockKey(id), id);
    expect(app.isLockScreen).toBe(true);

    peerWrite(lockKey(id), null);
    expect(app.isLockScreen).toBe(false);

    app.lockScreen();
    expect(unlockSession(id)).toBe(true);
    expect(app.isLockScreen).toBe(false);
    expect(lockKeys()).toEqual([]);
  });

  it('rejects unlock with a stale lock token after another tab unlocks and re-locks without storage events', () => {
    const id = signIn();
    expect(lockSession(id)).toBe(true);
    const firstLockToken = getLockToken(id);
    expect(firstLockToken).toMatch(lockTokenPattern(id));

    // Simulate another tab unlocking and immediately re-locking before this tab sees any storage event.
    localStorage.removeItem(lockKey(id));
    localStorage.setItem(lockKey(id), `${id}:aaaaaaaaaaaaaaaaaaaaaaaa`);

    expect(unlockSession(id, firstLockToken!)).toBe(false);
    expect(isSessionLocked()).toBe(true);
    expect(localStorage.getItem(lockKey(id))).toBe(`${id}:aaaaaaaaaaaaaaaaaaaaaaaa`);
  });

  it('ignores stale, foreign and malformed markers', () => {
    const id = signIn();
    const app = useAppStore();

    peerWrite(lockKey('0'.repeat(32)), '0'.repeat(32));
    peerWrite(lockKey(id), 'not-the-id');
    expect(app.isLockScreen).toBe(false);
    expect(isSessionLocked()).toBe(false);
    expect(unlockSession('f'.repeat(32))).toBe(false);
  });

  it('peer replacement shows the new session unlocked and only drops the old session key', () => {
    const oldId = signIn();
    const app = useAppStore();
    app.lockScreen();
    const oldLockToken = localStorage.getItem(lockKey(oldId));
    expect(oldLockToken).toMatch(lockTokenPattern(oldId));
    const foreign = 'e'.repeat(32);
    localStorage.setItem(lockKey(foreign), foreign);

    // Another tab signs in: a new session record arrives via storage event.
    const newId = 'd'.repeat(32);
    peerWrite(SESSION_KEY, JSON.stringify({
      accessToken: 'b1', refreshToken: 'rb', passwordChangeRequired: false, sessionId: newId, loginPlatform: 'business',
    }));
    expect(getSessionId()).toBe(newId);
    expect(app.isLockScreen).toBe(false);
    // The replaced tab cannot unlock or lock on behalf of the stale session.
    expect(unlockSession(oldId)).toBe(false);
    expect(localStorage.getItem(lockKey(oldId))).toBe(oldLockToken);

    // The new session locking is seen here, then this tab's own replacement drops only newId's key.
    peerWrite(lockKey(newId), newId);
    expect(app.isLockScreen).toBe(true);
    expect(setLoginTokens('c1', 'rc', false, newId, 'business')).toBe(true);
    expect(localStorage.getItem(lockKey(newId))).toBeNull();
    expect(localStorage.getItem(lockKey(oldId))).toBe(oldLockToken);
    expect(localStorage.getItem(lockKey(foreign))).toBe(foreign);
    expect(app.isLockScreen).toBe(false);
  });

  it('logout clears only its own key even if a peer writes another marker mid-removal', () => {
    const id = signIn();
    useAppStore().lockScreen();
    const peerId = 'c'.repeat(32);
    const real = window.localStorage;
    let injected = false;
    vi.stubGlobal('localStorage', {
      getItem: (k: string) => real.getItem(k),
      setItem: (k: string, v: string) => real.setItem(k, v),
      removeItem: (k: string) => {
        // Interleave: a peer locks its own session right before this tab's lock-marker delete runs.
        if (!injected && k.startsWith('bf_lock')) {
          injected = true;
          real.setItem(lockKey(peerId), peerId);
        }
        real.removeItem(k);
      },
      key: (i: number) => real.key(i),
      clear: () => real.clear(),
      get length() {
        return real.length;
      },
    });

    expect(clearTokens(id)).toBe(true);
    vi.unstubAllGlobals();
    expect(injected).toBe(true);
    expect(localStorage.getItem(lockKey(id))).toBeNull();
    expect(localStorage.getItem(lockKey(peerId))).toBe(peerId);
    expect(localStorage.getItem(SESSION_KEY)).toBeNull();
  });

  it('a mismatched logout or replacement leaves the current session locked', () => {
    const id = signIn();
    const app = useAppStore();
    app.lockScreen();
    const lockToken = localStorage.getItem(lockKey(id));
    expect(clearTokens('f'.repeat(32))).toBe(false);
    expect(setLoginTokens('x', 'y', false, 'f'.repeat(32))).toBe(false);
    expect(app.isLockScreen).toBe(true);
    expect(localStorage.getItem(lockKey(id))).toBe(lockToken);
  });

  it('locking a deployed ID-less auth snapshot first persists its tab-local ID unchanged otherwise', () => {
    const legacy = { accessToken: 'la', refreshToken: 'lr', passwordChangeRequired: false };
    peerWrite(SESSION_KEY, JSON.stringify(legacy));
    const id = getSessionId();
    expect(id).toMatch(/^[0-9a-f]{32}$/);

    expect(useAppStore().lockScreen()).toBe(true);
    expect(JSON.parse(localStorage.getItem(SESSION_KEY) as string)).toEqual({ ...legacy, sessionId: id });
    expect(getSessionId()).toBe(id);
    expect(lockKeys()).toEqual([lockKey(id as string)]);
    expect(isSessionLocked()).toBe(true);
  });
});
