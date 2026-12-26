export type Rank = "PLAYER" | "MOD" | "ADMIN" | "OWNER";

export const RANK_LABEL: Record<Rank, string> = {
  PLAYER: "Player",
  MOD: "Moderator",
  ADMIN: "Administrator",
  OWNER: "Owner",
};

const RANK_LEVEL: Record<Rank, number> = { PLAYER: 0, MOD: 1, ADMIN: 2, OWNER: 3 };

export function rankAtLeast(rank: Rank, minimum: Rank): boolean {
  return RANK_LEVEL[rank] >= RANK_LEVEL[minimum];
}

/** Mirrors Central's AdminPolicy: acting on an account needs a strictly higher rank, except for owners. */
export function canActOn(actor: Rank, target: Rank): boolean {
  return actor === "OWNER" || RANK_LEVEL[actor] > RANK_LEVEL[target];
}

export class ApiError extends Error {
  constructor(
    readonly status: number,
    message: string,
  ) {
    super(message);
  }
}

let onUnauthorized: () => void = () => {};

export function setUnauthorizedHandler(handler: () => void) {
  onUnauthorized = handler;
}

export async function api<T>(method: string, path: string, body?: unknown): Promise<T> {
  const write = method !== "GET";
  const res = await fetch(`/api/admin${path}`, {
    method,
    credentials: "same-origin",
    headers: write ? { "Content-Type": "application/json", "X-OpenRune-Admin": "1" } : undefined,
    body: write ? JSON.stringify(body ?? {}) : undefined,
  });
  const text = await res.text();
  const data = text ? JSON.parse(text) : null;
  if (!res.ok) {
    if (res.status === 401 && path !== "/login" && path !== "/setup") {
      onUnauthorized();
    }
    throw new ApiError(res.status, data?.error ?? `HTTP ${res.status}`);
  }
  return data as T;
}

export function errorText(e: unknown): string {
  return e instanceof Error ? e.message : String(e);
}

export type Me = { accountId: number; username: string; rank: Rank };
export type Page<T> = { items: T[]; total: number; page: number; pageSize: number };

export type AccountSummary = {
  id: number;
  username: string;
  rank: Rank;
  createdAt: string | null;
  lastLogin: string | null;
  online: boolean;
  forumManaged: boolean;
};
export type CharacterInfo = {
  id: number;
  displayName: string | null;
  plane: number;
  worldId: number | null;
  lastLogin: string | null;
  onlineWorldId: number | null;
};
export type SessionInfo = { id: number; worldId: number | null; createdAt: string | null; lastSeenAt: string | null };
export type PunishmentInfo = {
  id: number;
  scope: "account" | "character";
  characterId: number | null;
  kind: string;
  issuedAt: string | null;
  expiresAt: string | null;
  reason: string;
  issuedBy: string;
  status: string;
};
export type AccountDetail = {
  account: AccountSummary;
  characters: CharacterInfo[];
  sessions: SessionInfo[];
  punishments: PunishmentInfo[];
};
export type PunishRequest = {
  scope: "account" | "character";
  characterId?: number | null;
  kind: string;
  expiresAt?: number | null;
  reason: string;
  publicNotes?: string;
  privateNotes?: string;
};
export type StatRow = { statId: number; level: number; baseLevel: number; xp: number };
export type SlotRow = { slot: number; obj: string; count: number };
export type SaveView = {
  hasSave: boolean;
  x: number;
  z: number;
  plane: number;
  runEnergy: number;
  stats: StatRow[];
  inventories: Record<string, SlotRow[]>;
  realmId: number | null;
  realms: { realmId: number; name: string }[];
};

export type SlotValue = { obj: string; count: number };
export type SlotEdit = { inv: string; slot: number | null; expected: SlotValue | null; value: SlotValue | null };
export type XpEdit = { statId: number; expectedXp: number; xp: number };
export type CatalogObj = { name: string; label: string; stackable: boolean };
export type CatalogInv = { name: string; size: number; stackAll: boolean };
export type CatalogMeta = { loaded: boolean; invs: CatalogInv[]; stats: { id: number; name: string }[] };

export type WorldInput = {
  worldId: number;
  flags: string;
  host: string;
  activity: string;
  location: number;
  sortOrder: number;
  enabled: boolean;
  maxPlayers: number | null;
  realmId: number;
  loginGateMinLevelEnabled: boolean;
  loginMinTotalLevel: number;
  loginGateRightsEnabled: boolean;
  loginMinRightsToken: string | null;
  loginGateWhitelistEnabled: boolean;
  whitelist: string[];
};
export type WorldRow = Omit<WorldInput, "whitelist"> & {
  realmName: string;
  loginRestrictionsEnabled: boolean;
  hasKey: boolean;
  onlineCount: number;
};
export type RebootRow = { id: number; worldId: number | null; rebootAt: string; message: string; createdBy: string };
export type RealmRow = {
  realmId: number;
  name: string;
  description: string | null;
  loginMessage: string | null;
  loginBroadcast: string | null;
  spawnCoord: string;
  respawnCoord: string;
  devMode: boolean;
  requireRegistration: boolean;
  autoAssignDisplayNames: boolean;
  playerXpRateInHundreds: number;
  globalXpRateInHundreds: number;
  savePrefix?: string | null;
};
export type AuditEntry = {
  id: number;
  at: string;
  actorAccountId: number | null;
  actorName: string;
  action: string;
  targetAccountId: number | null;
  details: Record<string, unknown>;
};

export type NewsPost = {
  id: number;
  title: string;
  body: string;
  status: "draft" | "published";
  publishedAt: string | null;
  createdAt: string;
  updatedAt: string;
};
export type NewsList = { posts: NewsPost[]; latest: NewsPost | null };
export type NewsInput = { title: string; body: string };

export type PollStatus = "draft" | "open" | "closed";
export type PollSummary = {
  id: number;
  title: string;
  description: string;
  status: PollStatus;
  effectiveStatus: PollStatus;
  closesAt: string | null;
  openedAt: string | null;
  closedAt: string | null;
  createdAt: string;
  votes: number;
};
export type PollOption = { id: number; position: number; text: string; votes: number };
export type PollQuestion = { id: number; position: number; text: string; options: PollOption[] };
export type PollVote = { voterName: string; world: number | null; votedAt: string };
export type PollDetail = PollSummary & { questions: PollQuestion[]; recentVotes: PollVote[] };
export type PollInput = {
  title: string;
  description: string;
  closesAt: string | null;
  questions: { text: string; options: string[] }[];
};

type Ok = { ok: boolean };

const realmQuery = (realmId: number | null) => (realmId == null ? "" : `?realmId=${realmId}`);

export const adminApi = {
  setupStatus: () => api<{ needsOwner: boolean }>("GET", "/setup"),
  setup: (setupCode: string, username: string, password: string) =>
    api<Me>("POST", "/setup", { setupCode, username, password }),
  login: (username: string, password: string) => api<Me>("POST", "/login", { username, password }),
  logout: () => api<Ok>("POST", "/logout"),
  me: () => api<Me>("GET", "/me"),

  accounts: (query: string, page: number, pageSize = 25) =>
    api<Page<AccountSummary>>(
      "GET",
      `/accounts?${new URLSearchParams({ query, page: String(page), pageSize: String(pageSize) })}`,
    ),
  account: (id: number) => api<AccountDetail>("GET", `/accounts/${id}`),
  save: (id: number, characterId: number, realmId: number | null) =>
    api<SaveView>("GET", `/accounts/${id}/characters/${characterId}/save${realmQuery(realmId)}`),
  editSlot: (id: number, characterId: number, realmId: number | null, edit: SlotEdit) =>
    api<Ok>("PUT", `/accounts/${id}/characters/${characterId}/save/slot${realmQuery(realmId)}`, edit),
  setXp: (id: number, characterId: number, realmId: number | null, edit: XpEdit) =>
    api<Ok>("PUT", `/accounts/${id}/characters/${characterId}/save/xp${realmQuery(realmId)}`, edit),
  kick: (id: number, characterId: number) => api<Ok>("POST", `/accounts/${id}/characters/${characterId}/kick`),
  catalogMeta: () => api<CatalogMeta>("GET", "/save-catalog/meta"),
  searchObjs: (q: string) => api<CatalogObj[]>("GET", `/save-catalog/objs?${new URLSearchParams({ q })}`),
  setRank: (id: number, rank: Rank) => api<AccountSummary>("PUT", `/accounts/${id}/rank`, { rank }),
  resetPassword: (id: number, newPassword: string) => api<Ok>("POST", `/accounts/${id}/password`, { newPassword }),
  setDisplayName: (id: number, characterId: number, displayName: string) =>
    api<CharacterInfo>("PUT", `/accounts/${id}/characters/${characterId}/display-name`, { displayName }),
  punish: (id: number, request: PunishRequest) => api<PunishmentInfo>("POST", `/accounts/${id}/punishments`, request),
  setPunishmentStatus: (punishmentId: number, status: string) =>
    api<Ok>("PUT", `/punishments/${punishmentId}/status`, { status }),

  worlds: () => api<WorldRow[]>("GET", "/worlds"),
  whitelist: (worldId: number) => api<string[]>("GET", `/worlds/${worldId}/whitelist`),
  createWorld: (input: WorldInput) => api<Ok>("POST", "/worlds", input),
  updateWorld: (worldId: number, input: WorldInput) => api<Ok>("PUT", `/worlds/${worldId}`, input),
  deleteWorld: (worldId: number) => api<Ok>("DELETE", `/worlds/${worldId}`),
  worldKey: (worldId: number) => api<{ hasKey: boolean; worldKey: string | null }>("GET", `/worlds/${worldId}/key`),
  generateWorldKey: (worldId: number) => api<{ worldKey: string }>("POST", `/worlds/${worldId}/key`),
  clearWorldKey: (worldId: number) => api<Ok>("DELETE", `/worlds/${worldId}/key`),
  reboots: () => api<RebootRow[]>("GET", "/reboots"),
  scheduleReboot: (worldIds: number[] | null, delaySeconds: number, message: string) =>
    api<Ok>("POST", "/reboots", { worldIds, delaySeconds, message }),
  cancelReboot: (id: number) => api<Ok>("DELETE", `/reboots/${id}`),
  broadcast: (worldIds: number[] | null, message: string, url: string, icon: string) =>
    api<Ok>("POST", "/broadcasts", { worldIds, message, url, icon }),

  realms: () => api<RealmRow[]>("GET", "/realms"),
  createRealm: (input: RealmRow) => api<Ok>("POST", "/realms", input),
  updateRealm: (realmId: number, input: RealmRow) => api<Ok>("PUT", `/realms/${realmId}`, input),
  deleteRealm: (realmId: number) => api<Ok>("DELETE", `/realms/${realmId}`),

  news: () => api<NewsList>("GET", "/news"),
  createNews: (input: NewsInput) => api<NewsPost>("POST", "/news", input),
  updateNews: (id: number, input: NewsInput) => api<NewsPost>("PUT", `/news/${id}`, input),
  publishNews: (id: number, publishedAt: string | null) =>
    api<NewsPost>("POST", `/news/${id}/publish`, publishedAt ? { publishedAt } : {}),
  unpublishNews: (id: number) => api<NewsPost>("POST", `/news/${id}/unpublish`),
  deleteNews: (id: number) => api<Ok>("DELETE", `/news/${id}`),

  polls: () => api<PollSummary[]>("GET", "/polls"),
  poll: (id: number) => api<PollDetail>("GET", `/polls/${id}`),
  createPoll: (input: PollInput) => api<{ id: number }>("POST", "/polls", input),
  updatePoll: (id: number, input: PollInput) => api<PollDetail>("PUT", `/polls/${id}`, input),
  setPollStatus: (id: number, status: PollStatus) => api<PollDetail>("POST", `/polls/${id}/status`, { status }),
  deletePoll: (id: number) => api<Ok>("DELETE", `/polls/${id}`),
  clearPollVotes: (id: number) => api<{ removed: number }>("DELETE", `/polls/${id}/votes`),
  testVote: (id: number, voterName: string, answers: number[]) =>
    api<PollDetail>("POST", `/polls/${id}/test-vote`, { voterName, answers }),

  audit: (page: number) => api<Page<AuditEntry>>("GET", `/audit?page=${page}&pageSize=50`),
};

export function formatDate(iso: string | null | undefined): string {
  if (!iso) {
    return "—";
  }
  const d = new Date(iso);
  return Number.isNaN(d.getTime()) ? iso : d.toLocaleString("en-GB");
}

/** Value for a datetime-local input, in the browser's time zone. */
export function toLocalInput(iso: string | null | undefined): string {
  if (!iso) {
    return "";
  }
  const d = new Date(iso);
  return new Date(d.getTime() - d.getTimezoneOffset() * 60_000).toISOString().slice(0, 16);
}

export function fromLocalInput(local: string): string | null {
  return local ? new Date(local).toISOString() : null;
}
