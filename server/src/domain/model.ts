// Entities. Stored as they are (JSON) by the persistence adapter.
export type UserStatus = 'pending' | 'active' | 'disabled';

export interface User {
  id: string;
  name: string;
  nameKey: string;
  signPub: string;          // SPKI DER P-256 in b64u
  dhPub: string;
  status: UserStatus;
  createdAt: number;
  approvedAt?: number;
  lastSeenAt?: number;
  recoveryOf?: string;      // recovery request for this account (phone change)
}

export interface Invite { id: string; inviterId: string; createdAt: number; expiresAt: number }

export interface Couple {
  id: string;
  inviteId: string;
  inviterId: string;
  inviteeId: string;
  inviterTag?: string;      // confirmation HMAC (the server cannot check it, it only carries it)
  inviteeTag?: string;
  createdAt: number;
  activeAt?: number;
}

export type GiftState = 'pending' | 'downloaded';
export interface Gift {
  id: string;
  coupleId: string;
  fromId: string;
  toId: string;
  size: number;
  state: GiftState;
  createdAt: number;
  admin?: boolean;          // test gift from the admin panel (signed, not end-to-end encrypted)
}

export interface QueuedEvent { seq: number; type: string; at: number; data: unknown }

export type ReleaseKind = 'firmware' | 'app';
export interface Release {
  kind: ReleaseKind;
  version: string;
  versionCode: number;
  file: string;
  size: number;
  sha256: string;
  manifest: string;          // signed text
  signature: string;
  publishedAt: number;
}

export interface Session { hash: string; userId: string; createdAt: number; expiresAt: number }

export interface AdminSession {
  id: string;
  hash: string;
  csrf: string;
  ip: string;
  createdAt: number;
  lastUsedAt: number;
  expiresAt: number;
}

export interface AuditEntry { at: number; actor: string; action: string; target?: string; detail?: string }
