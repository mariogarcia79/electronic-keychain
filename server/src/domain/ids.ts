// Random base64url identifiers: always validated before use (also as file names).
export const ID_RE = /^[A-Za-z0-9_-]{22}$/;
export const CHALLENGE_RE = /^[A-Za-z0-9_-]{43}$/;
export const TOKEN_RE = CHALLENGE_RE;
export const TAG_RE = CHALLENGE_RE;

export const isId = (v: unknown): v is string => typeof v === 'string' && ID_RE.test(v);
export const isChallenge = (v: unknown): v is string => typeof v === 'string' && CHALLENGE_RE.test(v);
