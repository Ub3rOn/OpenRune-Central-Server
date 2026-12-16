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

const KINDS: { value: string; label: string }[] = [
  { value: "mute", label: "Mute" },
  { value: "temp_mute", label: "Tijdelijke mute" },
  { value: "kick", label: "Kick" },
  { value: "ban", label: "Ban" },
  { value: "temp_ban", label: "Tijdelijke ban" },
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
        <FieldRow label="Zoeken op accountnaam" htmlFor="acct-search">
          <Input id="acct-search" value={query} onChange={(e) => setQuery(e.target.value)} className="w-64" />
        </FieldRow>
        <Button type="submit">Zoeken</Button>
      </form>
      <Notice error={error} />
      <Table>
        <TableHeader>
          <TableRow>
            <TableHead className="w-20">Id</TableHead>
            <TableHead>Naam</TableHead>
            <TableHead>Rang</TableHead>
            <TableHead>Aangemaakt</TableHead>
            <TableHead>Laatst ingelogd</TableHead>
            <TableHead>Online</TableHead>
          </TableRow>
        </TableHeader>
        <TableBody>
          {list?.items.map((a) => (
            <TableRow key={a.id} className={a.id === selected ? "bg-muted" : "cursor-pointer"} onClick={() => setSelected(a.id)}>
              <TableCell>{a.id}</TableCell>
              <TableCell>{a.username}</TableCell>
              <TableCell>{RANK_LABEL[a.rank]}</TableCell>
              <TableCell className="text-xs">{formatDate(a.createdAt)}</TableCell>
              <TableCell className="text-xs">{formatDate(a.lastLogin)}</TableCell>
              <TableCell>{a.online ? "ja" : ""}</TableCell>
            </TableRow>
          ))}
        </TableBody>
      </Table>
      <div className="flex items-center gap-2 text-sm">
        <Button variant="outline" size="sm" disabled={page <= 1} onClick={() => { setPage(page - 1); search(query, page - 1); }}>
          Vorige
        </Button>
        <span>
          Pagina {page} van {pages} ({list?.total ?? 0} accounts)
        </span>
        <Button variant="outline" size="sm" disabled={page >= pages} onClick={() => { setPage(page + 1); search(query, page + 1); }}>
          Volgende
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
    return <Notice error={error} info={error ? null : "Account laden…"} />;
  }
  const target = detail.account.rank;
  const mayAct = canActOn(me.rank, target);
  const isAdmin = rankAtLeast(me.rank, "ADMIN");
  const charName = (id: number | null) => detail.characters.find((c) => c.id === id)?.displayName ?? `#${id}`;

  return (
    <Card>
      <CardHeader>
        <CardTitle className="text-lg">
          {detail.account.username} <span className="text-sm font-normal text-muted-foreground">#{detail.account.id} · {RANK_LABEL[target]}</span>
        </CardTitle>
      </CardHeader>
      <CardContent className="space-y-6">
        <Notice error={error} info={info} />

        {isAdmin && mayAct && (
          <div className="grid gap-4 md:grid-cols-2">
            <div className="flex items-end gap-2">
              <FieldRow label="Rang" htmlFor="acct-rank">
                <NativeSelect id="acct-rank" value={rank} onChange={(e) => setRank(e.target.value as Rank)}>
                  {[...new Set<Rank>([target, ...rankOptions(me.rank)])].map((r) => (
                    <option key={r} value={r} disabled={!rankOptions(me.rank).includes(r)}>
                      {RANK_LABEL[r]}
                    </option>
                  ))}
                </NativeSelect>
              </FieldRow>
              <Button disabled={busy || rank === target} onClick={() => run(() => adminApi.setRank(accountId, rank), `Rang gewijzigd naar ${RANK_LABEL[rank]}.`)}>
                Opslaan
              </Button>
            </div>
            <div className="flex items-end gap-2">
              <FieldRow label="Nieuw wachtwoord" htmlFor="acct-pass">
                <Input id="acct-pass" type="password" autoComplete="new-password" value={password} onChange={(e) => setPassword(e.target.value)} />
              </FieldRow>
              <Button
                disabled={busy || password.length < 6}
                onClick={() => run(() => adminApi.resetPassword(accountId, password).then(() => setPassword("")), "Wachtwoord gewijzigd; open beheersessies van dit account zijn beëindigd.")}
              >
                Wachtwoord zetten
              </Button>
            </div>
          </div>
        )}
        {!mayAct && <p className="text-sm text-muted-foreground">Dit account heeft een gelijke of hogere rang dan jij; je kunt het alleen bekijken.</p>}

        <section className="space-y-2">
          <h3 className="font-medium">Characters</h3>
          <Table>
            <TableHeader>
              <TableRow>
                <TableHead>Id</TableHead>
                <TableHead>Display name</TableHead>
                <TableHead>Laatst ingelogd</TableHead>
                <TableHead>Online op</TableHead>
              </TableRow>
            </TableHeader>
            <TableBody>
              {detail.characters.map((c) => (
                <TableRow key={c.id} className={c.id === saveChar ? "bg-muted" : "cursor-pointer"} onClick={() => setSaveChar(c.id)}>
                  <TableCell>{c.id}</TableCell>
                  <TableCell>{c.displayName ?? "—"}</TableCell>
                  <TableCell className="text-xs">{formatDate(c.lastLogin)}</TableCell>
                  <TableCell>{c.onlineWorldId ?? ""}</TableCell>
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
              <FieldRow label="Nieuwe display name" htmlFor="name-new">
                <Input id="name-new" value={newName} onChange={(e) => setNewName(e.target.value)} />
              </FieldRow>
              <Button
                disabled={busy || nameChar == null || !newName.trim()}
                onClick={() => run(() => adminApi.setDisplayName(accountId, nameChar!, newName).then(() => setNewName("")), `Display name van ${charName(nameChar)} gewijzigd.`)}
              >
                Wijzigen
              </Button>
            </div>
          )}
        </section>

        {saveChar != null && (
          <section className="space-y-2">
            <h3 className="font-medium">Save van {charName(saveChar)}</h3>
            <SaveBlock accountId={accountId} characterId={saveChar} />
          </section>
        )}

        <section className="space-y-2">
          <h3 className="font-medium">Straffen</h3>
          <Table>
            <TableHeader>
              <TableRow>
                <TableHead>Id</TableHead>
                <TableHead>Soort</TableHead>
                <TableHead>Op</TableHead>
                <TableHead>Gegeven</TableHead>
                <TableHead>Tot</TableHead>
                <TableHead>Door</TableHead>
                <TableHead>Reden</TableHead>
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
                    {mayAct ? (
                      <NativeSelect
                        value={p.status}
                        disabled={busy}
                        className="h-7 w-28"
                        onChange={(e) => run(() => adminApi.setPunishmentStatus(p.id, e.target.value), `Straf ${p.id} is nu ${e.target.value}.`)}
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
          {mayAct && (
            <div className="grid gap-3 rounded-md border p-3 md:grid-cols-3">
              <FieldRow label="Soort" htmlFor="pun-kind">
                <NativeSelect id="pun-kind" value={pun.kind} onChange={(e) => setPun({ ...pun, kind: e.target.value })}>
                  {KINDS.map((k) => (
                    <option key={k.value} value={k.value}>
                      {k.label}
                    </option>
                  ))}
                </NativeSelect>
              </FieldRow>
              <FieldRow label="Geldt voor" htmlFor="pun-scope">
                <NativeSelect
                  id="pun-scope"
                  value={pun.scope === "account" ? "account" : String(pun.characterId)}
                  onChange={(e) =>
                    setPun(e.target.value === "account" ? { ...pun, scope: "account", characterId: null } : { ...pun, scope: "character", characterId: Number(e.target.value) })
                  }
                >
                  <option value="account">Hele account</option>
                  {detail.characters.map((c) => (
                    <option key={c.id} value={c.id}>
                      Character {c.displayName ?? `#${c.id}`}
                    </option>
                  ))}
                </NativeSelect>
              </FieldRow>
              <FieldRow label="Tot (alleen tijdelijk)" htmlFor="pun-exp">
                <Input
                  id="pun-exp"
                  type="datetime-local"
                  disabled={!pun.kind.startsWith("temp_")}
                  value={pun.expiresLocal}
                  onChange={(e) => setPun({ ...pun, expiresLocal: e.target.value })}
                />
              </FieldRow>
              <div className="md:col-span-3">
                <FieldRow label="Reden" htmlFor="pun-reason">
                  <Input id="pun-reason" value={pun.reason} onChange={(e) => setPun({ ...pun, reason: e.target.value })} />
                </FieldRow>
              </div>
              <FieldRow label="Publieke notitie" htmlFor="pun-pub">
                <Textarea id="pun-pub" rows={2} value={pun.publicNotes} onChange={(e) => setPun({ ...pun, publicNotes: e.target.value })} />
              </FieldRow>
              <FieldRow label="Interne notitie" htmlFor="pun-priv">
                <Textarea id="pun-priv" rows={2} value={pun.privateNotes} onChange={(e) => setPun({ ...pun, privateNotes: e.target.value })} />
              </FieldRow>
              <div className="flex items-end">
                <Button
                  variant="destructive"
                  disabled={busy || !pun.reason.trim()}
                  onClick={() => {
                    const { expiresLocal, ...request } = pun;
                    const expiresAt = pun.kind.startsWith("temp_") && expiresLocal ? new Date(expiresLocal).getTime() : null;
                    void run(() => adminApi.punish(accountId, { ...request, expiresAt }), "Straf gegeven.");
                  }}
                >
                  Straf geven
                </Button>
              </div>
            </div>
          )}
        </section>

        <section className="space-y-2">
          <h3 className="font-medium">Gamesessies</h3>
          {detail.sessions.length === 0 ? (
            <p className="text-sm text-muted-foreground">Geen.</p>
          ) : (
            <ul className="text-sm">
              {detail.sessions.map((s) => (
                <li key={s.id}>
                  World {s.worldId ?? "?"} · sinds {formatDate(s.createdAt)} · laatst gezien {formatDate(s.lastSeenAt)}
                </li>
              ))}
            </ul>
          )}
        </section>
      </CardContent>
    </Card>
  );
}
