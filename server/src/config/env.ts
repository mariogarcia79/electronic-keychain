// Configuration from environment variables (ojos.env on the VPS). Defaults are safe.
export interface Config {
  publicHost: string;
  port: number;
  bindAddress: string;
  dataDir?: string;
  trustProxy: boolean;
  adminPasswordHash: string;
  adminTotpSecret: string;
  adminAllowedIps: string[];
  releasePublicKey: string;
  androidPackage: string;
  androidCertSha256: string[];
  sessionTtlMs: number;
  challengeTtlMs: number;
  inviteTtlMs: number;
  giftMaxBytes: number;
  giftMaxPending: number;
  giftTtlMs: number;
  releaseMaxBytes: number;
  storageMaxBytes: number;
  maxPendingUsers: number;
  eventTtlMs: number;
  rate: { challenges: number; registrations: number; sessions: number; gifts: number; api: number };
}

type Env = Record<string, string | undefined>;

function int(env: Env, key: string, def: number, min = 0): number {
  const raw = env[key];
  if (raw === undefined || raw === '') return def;
  const n = Number(raw);
  if (!Number.isSafeInteger(n) || n < min) throw new Error(`${key} is not a valid integer`);
  return n;
}

const list = (v?: string) => (v ?? '').split(',').map((s) => s.trim()).filter(Boolean);
const HOUR = 3600_000, DAY = 24 * HOUR;

export function loadConfig(env: Env = process.env): Config {
  const publicHost = env.PUBLIC_HOST ?? 'cdn.stealthdebug.org';
  if (!/^[a-z0-9.-]+$/.test(publicHost)) throw new Error('invalid PUBLIC_HOST');
  return {
    publicHost,
    port: int(env, 'PORT', 4001, 1),
    bindAddress: env.BIND_ADDRESS ?? '127.0.0.1',
    dataDir: env.DATA_DIR || undefined,
    trustProxy: env.TRUST_PROXY === 'true',
    adminPasswordHash: env.ADMIN_PASSWORD_HASH ?? '',
    adminTotpSecret: env.ADMIN_TOTP_SECRET ?? '',
    adminAllowedIps: list(env.ADMIN_ALLOWED_IPS),
    releasePublicKey: env.RELEASE_PUBLIC_KEY ?? '',
    androidPackage: env.ANDROID_PACKAGE ?? 'io.github.mariogarcia79.oledlink',
    androidCertSha256: list(env.ANDROID_CERT_SHA256),
    sessionTtlMs: int(env, 'SESSION_TTL_HOURS', 24, 1) * HOUR,
    challengeTtlMs: 2 * 60_000,
    inviteTtlMs: DAY,
    giftMaxBytes: int(env, 'GIFT_MAX_BYTES', 256 * 1024, 1),
    giftMaxPending: int(env, 'GIFT_MAX_PENDING', 20, 1),
    giftTtlMs: int(env, 'GIFT_TTL_DAYS', 30, 1) * DAY,
    releaseMaxBytes: int(env, 'RELEASE_MAX_BYTES', 64 * 1024 * 1024, 1),
    storageMaxBytes: int(env, 'STORAGE_MAX_BYTES', 2 * 1024 * 1024 * 1024, 1),
    maxPendingUsers: int(env, 'MAX_PENDING_USERS', 20, 1),
    eventTtlMs: 60 * DAY,
    rate: {
      challenges: int(env, 'RATE_CHALLENGES', 60, 1),        // per IP every 10 min
      registrations: int(env, 'RATE_REGISTRATIONS', 5, 1),   // per IP every hour
      sessions: int(env, 'RATE_SESSIONS', 30, 1),            // per IP every 10 min
      gifts: int(env, 'RATE_GIFTS', 60, 1),                  // per person every hour
      api: int(env, 'RATE_API', 600, 1),                     // per person every 10 min
    },
  };
}
