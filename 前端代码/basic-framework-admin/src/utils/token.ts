/**
 * 访问令牌与刷新令牌持久化管理。
 */
import { computed, shallowRef } from 'vue';

const SESSION_KEY = 'bf_session';
/**
 * Screen-lock markers are scoped per login: `bf_lock:<sessionId>` holds only that same opaque ID
 * (never a credential); any other value is ignored. Each login only ever writes or removes its own
 * key, so an old tab dropping its marker cannot race a new login's marker on a shared key.
 */
const LOCK_KEY_PREFIX = 'bf_lock:';
const LOGOUT_KEY_PREFIX = 'bf_logout:';
const LEGACY_ACCESS_KEY = 'bf_access_token';
const LEGACY_REFRESH_KEY = 'bf_refresh_token';
const LEGACY_PASSWORD_CHANGE_KEY = 'bf_password_change_required';
const LEGACY_KEYS = [LEGACY_ACCESS_KEY, LEGACY_REFRESH_KEY, LEGACY_PASSWORD_CHANGE_KEY];

export type LoginPlatform = 'super' | 'business';

interface SessionSnapshot {
  accessToken: string;
  refreshToken: string;
  passwordChangeRequired: boolean;
  /** Opaque login ID; null when signed out. */
  sessionId: string | null;
  loginPlatform?: LoginPlatform;
}

const EMPTY_SESSION: Readonly<SessionSnapshot> = {
  accessToken: '',
  refreshToken: '',
  passwordChangeRequired: false,
  sessionId: null,
};

function newSessionId(): string {
  const bytes = crypto.getRandomValues(new Uint8Array(16));
  return Array.from(bytes, (b) => b.toString(16).padStart(2, '0')).join('');
}

/** Tab-local ID for ID-less records, reused while the token pair is unchanged. */
let legacyId: { accessToken: string; refreshToken: string; id: string } | null = null;

function legacySessionId(accessToken: string, refreshToken: string): string | null {
  if (!accessToken && !refreshToken) {
    legacyId = null;
    return null;
  }
  const cached = legacyId;
  if (cached && cached.accessToken === accessToken && cached.refreshToken === refreshToken) {
    return cached.id;
  }
  const id = newSessionId();
  legacyId = { accessToken, refreshToken, id };
  return id;
}

/** Parses the stored record; a malformed record is treated as signed out. */
function parseSnapshot(raw: string): SessionSnapshot {
  try {
    const value: unknown = JSON.parse(raw);
    if (value && typeof value === 'object') {
      const record = value as Record<string, unknown>;
      if (
        typeof record.accessToken === 'string' &&
        typeof record.refreshToken === 'string' &&
        typeof record.passwordChangeRequired === 'boolean'
      ) {
        const storedId = record.sessionId;
        if (typeof storedId === 'string' && storedId) {
          legacyId = null;
        }
        return {
          accessToken: record.accessToken,
          refreshToken: record.refreshToken,
          passwordChangeRequired: record.passwordChangeRequired,
          loginPlatform: record.loginPlatform === 'business' || record.loginPlatform === 'super'
            ? record.loginPlatform : undefined,
          sessionId:
            typeof storedId === 'string' && storedId
              ? storedId
              : legacySessionId(record.accessToken, record.refreshToken),
        };
      }
    }
  } catch {
    // fall through to a signed-out snapshot
  }
  return { ...EMPTY_SESSION };
}

/** Reads the atomic record, falling back to legacy per-field keys when it is absent. */
function readStoredSession(): SessionSnapshot {
  const raw = localStorage.getItem(SESSION_KEY);
  if (raw !== null) {
    return parseSnapshot(raw);
  }
  const accessToken = localStorage.getItem(LEGACY_ACCESS_KEY) || '';
  const refreshToken = localStorage.getItem(LEGACY_REFRESH_KEY) || '';
  return {
    accessToken,
    refreshToken,
    passwordChangeRequired: localStorage.getItem(LEGACY_PASSWORD_CHANGE_KEY) === 'true',
    sessionId: legacySessionId(accessToken, refreshToken),
  };
}

function removeLegacyKeys(): void {
  LEGACY_KEYS.forEach((key) => localStorage.removeItem(key));
}

/** Single in-memory session state; every getter reads from here. */
const session = shallowRef<SessionSnapshot>(readStoredSession());

/** Whether the last installed snapshot came from a storage read rather than a same-tab write. */
let sessionFromStorage = false;

/** Replaces the reactive snapshot only when a field differs, avoiding redundant notifications. */
function applySession(next: SessionSnapshot, fromStorage = false): void {
  const current = session.value;
  if (
    current.accessToken !== next.accessToken ||
    current.refreshToken !== next.refreshToken ||
    current.passwordChangeRequired !== next.passwordChangeRequired ||
    current.sessionId !== next.sessionId ||
    current.loginPlatform !== next.loginPlatform
  ) {
    sessionFromStorage = fromStorage;
    const idChanged = current.sessionId !== next.sessionId;
    session.value = next;
    // The lock state is per login: re-read the marker of whichever login is now current.
    if (idChanged) syncLockMarker();
  }
}

/** Synchronously re-reads storage into memory; read-only, never writes. */
function syncSession(): void {
  const next = readStoredSession();
  if (!next.sessionId) {
    legacyId = null;
  }
  applySession(next, true);
}

/** Writes the whole snapshot at once, then drops legacy keys it supersedes. */
function persistSession(next: SessionSnapshot): void {
  localStorage.setItem(SESSION_KEY, JSON.stringify(next));
  removeLegacyKeys();
  legacyId = null;
  applySession(next);
}

function lockKeyFor(id: string): string {
  return LOCK_KEY_PREFIX + id;
}

function newLockNonce(): string {
  const bytes = new Uint8Array(12);
  crypto.getRandomValues(bytes);
  return Array.from(bytes, (b) => b.toString(16).padStart(2, '0')).join('');
}

function isLockTokenFor(value: string | null, id: string): value is string {
  if (!value) return false;
  return value === id || (value.startsWith(`${id}:`) && value.length > id.length + 1);
}

/** Returns the lock token only while that login's own marker is present and well-formed. */
function readLockMarker(id: string | null): string | null {
  if (!id) return null;
  try {
    const raw = localStorage.getItem(lockKeyFor(id));
    return isLockTokenFor(raw, id) ? raw : null;
  } catch {
    return null;
  }
}

/** Current login's active lock token (unique per lock round); null when unlocked. */
const lockMarker = shallowRef<string | null>(readLockMarker(session.value.sessionId));

function syncLockMarker(): void {
  const next = readLockMarker(session.value.sessionId);
  if (lockMarker.value !== next) {
    lockMarker.value = next;
  }
}

/** Drops only the given login's own key; no read-then-delete on a key shared with other logins. */
function removeLockMarkerFor(id: string | null): void {
  if (id) {
    localStorage.removeItem(lockKeyFor(id));
  }
  syncLockMarker();
}

/**
 * Read-only sync from other tabs; never writes storage. key=null means storage was cleared.
 * Session and lock marker are re-read independently, so event ordering does not matter:
 * the lock state is always derived from the current login's own marker.
 */
window.addEventListener('storage', (event: StorageEvent) => {
  if (event.storageArea !== null && event.storageArea !== localStorage) {
    return;
  }
  if (event.key === null || event.key.startsWith(LOCK_KEY_PREFIX)) {
    syncLockMarker();
  }
  if (event.key === null || event.key === SESSION_KEY || LEGACY_KEYS.includes(event.key)) {
    syncSession();
  }
});

/** Single in-memory source of the flag, exposed read-only. */
export const passwordChangeRequiredFlag = computed(() => session.value.passwordChangeRequired);

/** Route consumers receive the login identifier and its platform from the same snapshot. */
export const loginSession = computed(() => ({
  id: session.value.sessionId,
  platform: session.value.loginPlatform,
}));

export const sessionId = computed(() => loginSession.value.id);

/** 仅业务登录需要在地址中明确标识平台。 */
export function loginPlatformQuery(platform: LoginPlatform | undefined): { platform?: 'business' } {
  return platform === 'business' ? { platform } : {};
}

/** Legacy records lack loginPlatform; map the account's userType like the backend (blank = business). */
export function platformFromUserType(userType: string | null | undefined): LoginPlatform | undefined {
  if (userType === 'super_admin') return 'super';
  if (!userType || userType === 'business_admin') return 'business';
  return undefined;
}

/** True only while the stored lock marker names the current login; stale markers are ignored. */
export const sessionLocked = computed(() => {
  const id = session.value.sessionId;
  return id !== null && isLockTokenFor(lockMarker.value, id);
});

/** Lock state re-read from storage first, so a queued StorageEvent cannot race. */
export function isSessionLocked(): boolean {
  syncSession();
  syncLockMarker();
  return sessionLocked.value;
}

/** Visible synchronously to unlocks in every tab while the logout request is pending. */
export function setLogoutPending(owner: string, pending: boolean): void {
  const key = LOGOUT_KEY_PREFIX + owner;
  if (pending) localStorage.setItem(key, owner);
  else localStorage.removeItem(key);
}

/** Returns the active per-lock token only when `owner` is current, locked, and not logging out. */
export function getLockToken(owner: string): string | null {
  if (!isSessionLocked() || session.value.sessionId !== owner) return null;
  if (localStorage.getItem(LOGOUT_KEY_PREFIX + owner) !== null) return null;
  return lockMarker.value;
}

export function canUnlockSession(owner: string): boolean {
  return getLockToken(owner) !== null;
}

/**
 * Locks the given login in every tab sharing it with a fresh per-lock nonce. A legacy record whose ID
 * is tab-local is first persisted with that ID, so the marker survives reload and binds same-session tabs.
 */
export function lockSession(expectedSessionId: string): boolean {
  const currentId = getSessionId();
  if (!currentId || currentId !== expectedSessionId) return false;
  let persistedId: unknown;
  try {
    const raw = localStorage.getItem(SESSION_KEY);
    persistedId = raw === null ? undefined : (JSON.parse(raw) as Record<string, unknown> | null)?.sessionId;
  } catch {
    persistedId = undefined;
  }
  if (persistedId !== currentId) {
    persistSession({ ...session.value });
  }
  localStorage.setItem(lockKeyFor(currentId), `${currentId}:${newLockNonce()}`);
  syncLockMarker();
  return true;
}

/** Clears the lock only for the given login (and matching lock round when provided). */
export function unlockSession(expectedSessionId: string, expectedLockToken?: string): boolean {
  if (getSessionId() !== expectedSessionId) return false;
  if (expectedLockToken !== undefined && readLockMarker(expectedSessionId) !== expectedLockToken) {
    return false;
  }
  removeLockMarkerFor(expectedSessionId);
  return true;
}

/** Current login ID, synchronized with storage first so a queued StorageEvent cannot race. */
export function getSessionId(): string | null {
  syncSession();
  return session.value.sessionId;
}

/** True when the last session change was read from localStorage (another tab or an early sync). */
export function isSessionFromStorage(): boolean {
  return sessionFromStorage;
}

export function getAccessToken(): string {
  return session.value.accessToken;
}

export function getRefreshToken(): string {
  return session.value.refreshToken;
}

/** Rotation keeps the login ID; an omitted (non-boolean) flag keeps the current value. */
export function setTokens(
  accessToken: string,
  refreshToken: string,
  passwordChangeRequired?: boolean | null,
  expectedSessionId?: string,
): boolean {
  const currentId = getSessionId();
  if (expectedSessionId !== undefined && currentId !== expectedSessionId) return false;
  const current = session.value;
  persistSession({
    accessToken,
    refreshToken,
    passwordChangeRequired:
      typeof passwordChangeRequired === 'boolean'
        ? passwordChangeRequired
        : current.passwordChangeRequired,
    sessionId: current.sessionId ?? newSessionId(),
    loginPlatform: current.loginPlatform,
  });
  return true;
}

/** Explicit sign-in: always starts a new login ID; an omitted flag means false. */
export function setLoginTokens(
  accessToken: string,
  refreshToken: string,
  passwordChangeRequired?: boolean | null,
  expectedSessionId?: string | null,
  platform?: LoginPlatform,
): boolean {
  const previousId = getSessionId();
  if (expectedSessionId !== undefined && previousId !== expectedSessionId) return false;
  persistSession({
    accessToken,
    refreshToken,
    passwordChangeRequired: passwordChangeRequired === true,
    sessionId: newSessionId(),
    loginPlatform: platform,
  });
  // The replaced login's lock is meaningless now; a marker naming any other login is kept.
  removeLockMarkerFor(previousId);
  if (previousId) setLogoutPending(previousId, false);
  return true;
}

export function isPasswordChangeRequired(): boolean {
  return session.value.passwordChangeRequired;
}

/** Synchronizes the forced-password-change flag for the bound login session without rotating tokens. */
export function setPasswordChangeRequired(
  required: boolean,
  expectedSessionId?: string | null,
): boolean {
  const currentId = getSessionId();
  if (!currentId) return false;
  if (expectedSessionId !== undefined && currentId !== expectedSessionId) return false;
  const current = session.value;
  if (current.passwordChangeRequired === required) return true;
  persistSession({
    ...current,
    passwordChangeRequired: required,
  });
  return true;
}

/** Logout: legacy keys go first so other tabs never re-read stale values. */
export function clearTokens(expectedSessionId?: string | null): boolean {
  const clearedId = getSessionId();
  if (expectedSessionId !== undefined && clearedId !== expectedSessionId) return false;
  removeLegacyKeys();
  localStorage.removeItem(SESSION_KEY);
  legacyId = null;
  applySession(EMPTY_SESSION);
  // Only the signed-out login's own marker is dropped, after the session itself is gone.
  removeLockMarkerFor(clearedId);
  if (clearedId) setLogoutPending(clearedId, false);
  return true;
}
