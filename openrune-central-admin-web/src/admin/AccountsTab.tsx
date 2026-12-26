import { useCallback, useEffect, useState } from "react";
import {
  adminApi,
  canActOn,
  errorText,
  formatDate,
  rankAtLeast,
  RANK_LABEL,
  type AccountDetail,
  type AccountSummary,
  type Me,
  type Page,
  type PunishRequest,
  type Rank,
} from "@/adminApi";
import { Button } from "@/components/ui/button";
import { Card, CardContent, CardHeader, CardTitle } from "@/components/ui/card";
import { Input } from "@/components/ui/input";
import { Table, TableBody, TableCell, TableHead, TableHeader, TableRow } from "@/components/ui/table";
import { Textarea } from "@/components/ui/textarea";
import { SaveBlock } from "./SaveBlock";
import { FieldRow, NativeSelect, Notice } from "./ui";

const POLL_MS = 5000;

const KINDS: { value: string; label: string }[] = [
  { value: "mute", label: "Mute" },
  { value: "temp_mute", label: "Temporary mute" },
  { value: "kick", label: "Kick" },
  { value: "ban", label: "Ban" },
  { value: "temp_ban", label: "Temporary ban" },
  { value: "locked", label: "Lock" },
];

function rankOptions(actor: Rank): Rank[] {
  return actor === "OWNER" ? ["PLAYER", "MOD", "ADMIN", "OWNER"] : ["PLAYER", "MOD"];
}

export function AccountsTab({ me }: { me: Me }) {
  const [query, setQuery] = useState("");
  const [page, setPage] = useState(1);
  const [list, setList] = useState<Page<AccountSummary> | null>(null);
  const [selected, setSelected] = useState<number | null>(null);
  const [error, setError] = useState<string | null>(null);

  const search = useCallback(
    (q: string, p: number) => {
      setError(null);
      adminApi.accounts(q, p).then(setList, (e) => setError(errorText(e)));
    },
    [],
  );

  useEffect(() => search("", 1), [search]);

  const pages = list ? Math.max(1, Math.ceil(list.total / list.pageSize)) : 1;
  return (
    <div className="space-y-4">
      <form
        className="flex items-end gap-2"
        onSubmit={(e) => {
          e.preventDefault();
          setPage(1);
          search(query, 1);
        }}
      >
        <FieldRow label="Search by account name" htmlFor="acct-search">
          <Input id="acct-search" value={query} onChange={(e) => setQuery(e.target.value)} className="w-64" />
        </FieldRow>
        <Button type="submit">Search</Button>
      </form>
      <Notice error={error} />
      <Table>
        <TableHeader>
          <TableRow>
            <TableHead className="w-20">Id</TableHead>
            <TableHead>Name</TableHead>
            <TableHead>Rank</TableHead>
            <TableHead>Created</TableHead>
            <TableHead>Last login</TableHead>
            <TableHead>Online</TableHead>
          </TableRow>
        </TableHeader>
        <TableBody>
          {list?.items.map((a) => (
            <TableRow key={a.id} className={a.id === selected ? "bg-muted" : "cursor-pointer"} onClick={() => setSelected(a.id)}>
              <TableCell>{a.id}</TableCell>
              <TableCell>{a.username}</TableCell>
              <TableCell>
                {RANK_LABEL[a.rank]}
                {a.forumManaged && <span className="ml-2 text-xs text-muted-foreground">Managed on the forum</span>}
              </TableCell>
              <TableCell className="text-xs">{formatDate(a.createdAt)}</TableCell>
              <TableCell className="text-xs">{formatDate(a.lastLogin)}</TableCell>
              <TableCell>{a.online ? "yes" : ""}</TableCell>
            </TableRow>
          ))}
        </TableBody>
      </Table>
      <div className="flex items-center gap-2 text-sm">
        <Button variant="outline" size="sm" disabled={page <= 1} onClick={() => { setPage(page - 1); search(query, page - 1); }}>
          Previous
        </Button>
        <span>
          Page {page} of {pages} ({list?.total ?? 0} accounts)
        </span>
        <Button variant="outline" size="sm" disabled={page >= pages} onClick={() => { setPage(page + 1); search(query, page + 1); }}>
          Next
        </Button>
      </div>
      {selected != null && <AccountDetailPanel key={selected} me={me} accountId={selected} onChanged={() => search(query, page)} />}
    </div>
  );
}

function AccountDetailPanel({ me, accountId, onChanged }: { me: Me; accountId: number; onChanged: () => void }) {
  const [detail, setDetail] = useState<AccountDetail | null>(null);
  const [error, setError] = useState<string | null>(null);
  const [info, setInfo] = useState<string | null>(null);
  const [busy, setBusy] = useState(false);
  const [rank, setRank] = useState<Rank>("PLAYER");
  const [password, setPassword] = useState("");
  const [saveChar, setSaveChar] = useState<number | null>(null);
  const [nameChar, setNameChar] = useState<number | null>(null);
  const [newName, setNewName] = useState("");
  const [pun, setPun] = useState<PunishRequest & { expiresLocal: string }>({
    scope: "account",
    characterId: null,
    kind: "mute",
    reason: "",
    publicNotes: "",
    privateNotes: "",
    expiresLocal: "",
  });

  const load = useCallback(() => {
    adminApi.account(accountId).then(
      (d) => {
        setDetail(d);
        setRank(d.account.rank);
        const first = d.characters[0]?.id ?? null;
        setSaveChar((c) => c ?? first);
        setNameChar((c) => c ?? first);
      },
      (e) => setError(errorText(e)),
    );
  }, [accountId]);

  useEffect(load, [load]);

  useEffect(() => {
    const timer = setInterval(() => {
      adminApi.account(accountId).then(setDetail, () => {});
    }, POLL_MS);
    return () => clearInterval(timer);
  }, [accountId]);

  const run = async (action: () => Promise<unknown>, done: string) => {
    setBusy(true);
    setError(null);
    setInfo(null);
    try {
      await action();
      setInfo(done);
      load();
      onChanged();
    } catch (e) {
      setError(errorText(e));
    } finally {
      setBusy(false);
    }
  };

  if (!detail) {
    return <Notice error={error} info={error ? null : "Loading account…"} />;
  }
  const target = detail.account.rank;
  const mayAct = canActOn(me.rank, target);
  const mayPunish = mayAct && target !== "OWNER";
  const isAdmin = rankAtLeast(me.rank, "ADMIN");
  const isOwner = me.rank === "OWNER";
  // A forum account's rank only changes here to or from owner.
  const rankAllowed = (r: Rank) =>
    rankOptions(me.rank).includes(r) && (!detail.account.forumManaged || target === "OWNER" || r === "OWNER");
  const kick = (id: number) => {
    if (!window.confirm(`Kick ${charName(id)} from the game? The game server saves and logs the player out.`)) return;
    run(() => adminApi.kick(accountId, id), `Kick sent for ${charName(id)}; editing turns on once the save is written.`);
  };
  const charName = (id: number | null) => detail.characters.find((c) => c.id === id)?.displayName ?? `#${id}`;

  return (
    <Card>
      <CardHeader>
        <CardTitle className="text-lg">
          {detail.account.username} <span className="text-sm font-normal text-muted-foreground">#{detail.account.id} · {RANK_LABEL[target]}{detail.account.forumManaged && " · Managed on the forum"}</span>
        </CardTitle>
      </CardHeader>
      <CardContent className="space-y-6">
        <Notice error={error} info={info} />

        {isAdmin && mayAct && (
          <div className="grid gap-4 md:grid-cols-2">
            <div className="flex items-end gap-2">
              <FieldRow label="Rank" htmlFor="acct-rank">
                <NativeSelect id="acct-rank" value={rank} onChange={(e) => setRank(e.target.value as Rank)}>
                  {[...new Set<Rank>([target, ...rankOptions(me.rank)])].map((r) => (
                    <option key={r} value={r} disabled={!rankAllowed(r)}>
                      {RANK_LABEL[r]}
                    </option>
                  ))}
                </NativeSelect>
              </FieldRow>
              <Button disabled={busy || rank === target} onClick={() => run(() => adminApi.setRank(accountId, rank), `Rank changed to ${RANK_LABEL[rank]}.`)}>
                Save
              </Button>
            </div>
            <div className="flex items-end gap-2">
              <FieldRow label="New password" htmlFor="acct-pass">
                <Input id="acct-pass" type="password" autoComplete="new-password" value={password} onChange={(e) => setPassword(e.target.value)} />
              </FieldRow>
              <Button
                disabled={busy || password.length < 6}
                onClick={() => run(() => adminApi.resetPassword(accountId, password).then(() => setPassword("")), "Password changed; open panel sessions of this account were ended.")}
              >
                Set password
              </Button>
            </div>
          </div>
        )}
        {!mayAct && <p className="text-sm text-muted-foreground">This account has an equal or higher rank than you; you can only view it.</p>}

        <section className="space-y-2">
          <h3 className="font-medium">Characters</h3>
          <Table>
            <TableHeader>
              <TableRow>
                <TableHead>Id</TableHead>
                <TableHead>Display name</TableHead>
                <TableHead>Last login</TableHead>
                <TableHead>Status</TableHead>
              </TableRow>
            </TableHeader>
            <TableBody>
              {detail.characters.map((c) => (
                <TableRow key={c.id} className={c.id === saveChar ? "bg-muted" : "cursor-pointer"} onClick={() => setSaveChar(c.id)}>
                  <TableCell>{c.id}</TableCell>
                  <TableCell>{c.displayName ?? "—"}</TableCell>
                  <TableCell className="text-xs">{formatDate(c.lastLogin)}</TableCell>
                  <TableCell>
                    {c.onlineWorldId != null ? (
                      <span className="inline-flex items-center gap-2">
                        <span className="h-2 w-2 rounded-full bg-green-500" />
                        Online on world {c.onlineWorldId}
                        {isOwner && (
                          <Button
                            size="sm"
                            variant="outline"
                            className="h-6"
                            disabled={busy}
                            onClick={(e) => {
                              e.stopPropagation();
                              kick(c.id);
                            }}
                          >
                            Kick from game
                          </Button>
                        )}
                      </span>
                    ) : (
                      <span className="inline-flex items-center gap-2 text-muted-foreground">
                        <span className="h-2 w-2 rounded-full bg-muted-foreground/40" />
                        Offline
                      </span>
                    )}
                  </TableCell>
                </TableRow>
              ))}
            </TableBody>
          </Table>
          {isAdmin && mayAct && detail.characters.length > 0 && (
            <div className="flex items-end gap-2">
              <FieldRow label="Character" htmlFor="name-char">
                <NativeSelect id="name-char" value={nameChar ?? ""} onChange={(e) => setNameChar(Number(e.target.value))}>
                  {detail.characters.map((c) => (
                    <option key={c.id} value={c.id}>
                      {c.displayName ?? `#${c.id}`}
                    </option>
                  ))}
                </NativeSelect>
              </FieldRow>
              <FieldRow label="New display name" htmlFor="name-new">
                <Input id="name-new" value={newName} onChange={(e) => setNewName(e.target.value)} />
              </FieldRow>
              <Button
                disabled={busy || nameChar == null || !newName.trim()}
                onClick={() => run(() => adminApi.setDisplayName(accountId, nameChar!, newName).then(() => setNewName("")), `Display name of ${charName(nameChar)} changed.`)}
              >
                Change
              </Button>
            </div>
          )}
        </section>

        {saveChar != null && (
          <section className="space-y-2">
            <h3 className="font-medium">Save of {charName(saveChar)}</h3>
            <SaveBlock
              accountId={accountId}
              characterId={saveChar}
              onlineWorldId={detail.characters.find((c) => c.id === saveChar)?.onlineWorldId ?? null}
              isOwner={isOwner}
            />
          </section>
        )}

        <section className="space-y-2">
          <h3 className="font-medium">Punishments</h3>
          <Table>
            <TableHeader>
              <TableRow>
                <TableHead>Id</TableHead>
                <TableHead>Type</TableHead>
                <TableHead>On</TableHead>
                <TableHead>Issued</TableHead>
                <TableHead>Until</TableHead>
                <TableHead>By</TableHead>
                <TableHead>Reason</TableHead>
                <TableHead>Status</TableHead>
              </TableRow>
            </TableHeader>
            <TableBody>
              {detail.punishments.map((p) => (
                <TableRow key={p.id}>
                  <TableCell>{p.id}</TableCell>
                  <TableCell>{KINDS.find((k) => k.value === p.kind)?.label ?? p.kind}</TableCell>
                  <TableCell>{p.scope === "account" ? "account" : charName(p.characterId)}</TableCell>
                  <TableCell className="text-xs">{formatDate(p.issuedAt)}</TableCell>
                  <TableCell className="text-xs">{formatDate(p.expiresAt)}</TableCell>
                  <TableCell>{p.issuedBy}</TableCell>
                  <TableCell className="max-w-[220px] truncate">{p.reason}</TableCell>
                  <TableCell>
                    {mayPunish ? (
                      <NativeSelect
                        value={p.status}
                        disabled={busy}
                        className="h-7 w-28"
                        onChange={(e) => run(() => adminApi.setPunishmentStatus(p.id, e.target.value), `Punishment ${p.id} is now ${e.target.value}.`)}
                      >
                        <option value="active">active</option>
                        <option value="inactive">inactive</option>
                        <option value="squashed">squashed</option>
                      </NativeSelect>
                    ) : (
                      p.status
                    )}
                  </TableCell>
                </TableRow>
              ))}
            </TableBody>
          </Table>
          {mayAct && !mayPunish && <p className="text-sm text-muted-foreground">Owners cannot be punished.</p>}
          {mayPunish && (
            <div className="grid gap-3 rounded-md border p-3 md:grid-cols-3">
              <FieldRow label="Type" htmlFor="pun-kind">
                <NativeSelect id="pun-kind" value={pun.kind} onChange={(e) => setPun({ ...pun, kind: e.target.value })}>
                  {KINDS.map((k) => (
                    <option key={k.value} value={k.value}>
                      {k.label}
                    </option>
                  ))}
                </NativeSelect>
              </FieldRow>
              <FieldRow label="Applies to" htmlFor="pun-scope">
                <NativeSelect
                  id="pun-scope"
                  value={pun.scope === "account" ? "account" : String(pun.characterId)}
                  onChange={(e) =>
                    setPun(e.target.value === "account" ? { ...pun, scope: "account", characterId: null } : { ...pun, scope: "character", characterId: Number(e.target.value) })
                  }
                >
                  <option value="account">Whole account</option>
                  {detail.characters.map((c) => (
                    <option key={c.id} value={c.id}>
                      Character {c.displayName ?? `#${c.id}`}
                    </option>
                  ))}
                </NativeSelect>
              </FieldRow>
              <FieldRow label="Until (temporary only)" htmlFor="pun-exp">
                <Input
                  id="pun-exp"
                  type="datetime-local"
                  disabled={!pun.kind.startsWith("temp_")}
                  value={pun.expiresLocal}
                  onChange={(e) => setPun({ ...pun, expiresLocal: e.target.value })}
                />
              </FieldRow>
              <div className="md:col-span-3">
                <FieldRow label="Reason" htmlFor="pun-reason">
                  <Input id="pun-reason" value={pun.reason} onChange={(e) => setPun({ ...pun, reason: e.target.value })} />
                </FieldRow>
              </div>
              <FieldRow label="Public note" htmlFor="pun-pub">
                <Textarea id="pun-pub" rows={2} value={pun.publicNotes} onChange={(e) => setPun({ ...pun, publicNotes: e.target.value })} />
              </FieldRow>
              <FieldRow label="Internal note" htmlFor="pun-priv">
                <Textarea id="pun-priv" rows={2} value={pun.privateNotes} onChange={(e) => setPun({ ...pun, privateNotes: e.target.value })} />
              </FieldRow>
              <div className="flex items-end">
                <Button
                  variant="destructive"
                  disabled={busy || !pun.reason.trim()}
                  onClick={() => {
                    const { expiresLocal, ...request } = pun;
                    const expiresAt = pun.kind.startsWith("temp_") && expiresLocal ? new Date(expiresLocal).getTime() : null;
                    void run(() => adminApi.punish(accountId, { ...request, expiresAt }), "Punishment issued.");
                  }}
                >
                  Punish
                </Button>
              </div>
            </div>
          )}
        </section>

        <section className="space-y-2">
          <h3 className="font-medium">Game sessions</h3>
          {detail.sessions.length === 0 ? (
            <p className="text-sm text-muted-foreground">None.</p>
          ) : (
            <ul className="text-sm">
              {detail.sessions.map((s) => (
                <li key={s.id}>
                  World {s.worldId ?? "?"} · since {formatDate(s.createdAt)} · last seen {formatDate(s.lastSeenAt)}
                </li>
              ))}
            </ul>
          )}
        </section>
      </CardContent>
    </Card>
  );
}
