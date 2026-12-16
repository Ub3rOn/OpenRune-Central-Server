import { useCallback, useEffect, useState } from "react";
import { adminApi, errorText, formatDate, rankAtLeast, type Me, type RealmRow, type RebootRow, type WorldInput, type WorldRow } from "@/adminApi";
import { Button } from "@/components/ui/button";
import { Card, CardContent, CardHeader, CardTitle } from "@/components/ui/card";
import { Input } from "@/components/ui/input";
import { Table, TableBody, TableCell, TableHead, TableHeader, TableRow } from "@/components/ui/table";
import { Textarea } from "@/components/ui/textarea";
import { CheckboxRow, FieldRow, NativeSelect, Notice } from "./ui";
import { flagsSetToOrderedCsv, parseFlagsCsvToSet, WORLD_FLAG_CATALOG } from "./worldFlagsCatalog";
import { WORLD_LOCATION_OPTIONS, worldLocationLabel } from "./worldLocationCatalog";

const RIGHTS_OPTIONS = [
  { value: "modlevel.player", label: "Player mod" },
  { value: "modlevel.moderator", label: "Moderator" },
  { value: "modlevel.admin", label: "Administrator" },
];

function emptyWorld(realmId: number): WorldInput {
  return {
    worldId: 1,
    flags: "",
    host: "",
    activity: "",
    location: 0,
    sortOrder: 0,
    enabled: true,
    maxPlayers: 2000,
    realmId,
    loginGateMinLevelEnabled: false,
    loginMinTotalLevel: 0,
    loginGateRightsEnabled: false,
    loginMinRightsToken: "modlevel.admin",
    loginGateWhitelistEnabled: false,
    whitelist: [],
  };
}

function toInput(w: WorldRow, whitelist: string[]): WorldInput {
  return {
    worldId: w.worldId,
    flags: w.flags,
    host: w.host,
    activity: w.activity,
    location: w.location,
    sortOrder: w.sortOrder,
    enabled: w.enabled,
    maxPlayers: w.maxPlayers,
    realmId: w.realmId,
    loginGateMinLevelEnabled: w.loginGateMinLevelEnabled,
    loginMinTotalLevel: w.loginMinTotalLevel,
    loginGateRightsEnabled: w.loginGateRightsEnabled,
    loginMinRightsToken: w.loginMinRightsToken ?? "modlevel.admin",
    loginGateWhitelistEnabled: w.loginGateWhitelistEnabled,
    whitelist,
  };
}

export function WorldsTab({ me }: { me: Me }) {
  const canEdit = rankAtLeast(me.rank, "ADMIN");
  const [worlds, setWorlds] = useState<WorldRow[]>([]);
  const [realms, setRealms] = useState<RealmRow[]>([]);
  const [reboots, setReboots] = useState<RebootRow[]>([]);
  const [editing, setEditing] = useState<{ originalId: number | null; form: WorldInput } | null>(null);
  const [newKey, setNewKey] = useState<string | null>(null);
  const [error, setError] = useState<string | null>(null);
  const [info, setInfo] = useState<string | null>(null);
  const [busy, setBusy] = useState(false);

  const load = useCallback(() => {
    Promise.all([adminApi.worlds(), adminApi.realms(), adminApi.reboots()]).then(
      ([w, r, rb]) => {
        setWorlds(w);
        setRealms(r);
        setReboots(rb);
      },
      (e) => setError(errorText(e)),
    );
  }, []);

  useEffect(load, [load]);

  const run = async (action: () => Promise<unknown>, done: string) => {
    setBusy(true);
    setError(null);
    setInfo(null);
    try {
      await action();
      setInfo(done);
      load();
      return true;
    } catch (e) {
      setError(errorText(e));
      return false;
    } finally {
      setBusy(false);
    }
  };

  const openEdit = async (w: WorldRow) => {
    setNewKey(null);
    try {
      setEditing({ originalId: w.worldId, form: toInput(w, await adminApi.whitelist(w.worldId)) });
    } catch (e) {
      setError(errorText(e));
    }
  };

  return (
    <div className="space-y-4">
      <div className="flex items-center justify-between">
        <h2 className="text-lg font-semibold">Worlds</h2>
        {canEdit && (
          <Button onClick={() => { setNewKey(null); setEditing({ originalId: null, form: emptyWorld(realms[0]?.realmId ?? 1) }); }}>
            Nieuwe world
          </Button>
        )}
      </div>
      <Notice error={error} info={info} />
      <Table>
        <TableHeader>
          <TableRow>
            <TableHead>Id</TableHead>
            <TableHead>Activity</TableHead>
            <TableHead>Host</TableHead>
            <TableHead>Locatie</TableHead>
            <TableHead>Realm</TableHead>
            <TableHead>Online</TableHead>
            <TableHead>Aan</TableHead>
            <TableHead>Key</TableHead>
            <TableHead>Login-eisen</TableHead>
          </TableRow>
        </TableHeader>
        <TableBody>
          {worlds.map((w) => (
            <TableRow key={w.worldId} className="cursor-pointer" onClick={() => void openEdit(w)}>
              <TableCell>{w.worldId}</TableCell>
              <TableCell>{w.activity}</TableCell>
              <TableCell className="font-mono text-xs">{w.host}</TableCell>
              <TableCell>{worldLocationLabel(w.location)}</TableCell>
              <TableCell>{w.realmName}</TableCell>
              <TableCell>
                {w.onlineCount}
                {w.maxPlayers != null ? ` / ${w.maxPlayers}` : ""}
              </TableCell>
              <TableCell>{w.enabled ? "ja" : "nee"}</TableCell>
              <TableCell>{w.hasKey ? "ja" : "nee"}</TableCell>
              <TableCell>{w.loginRestrictionsEnabled ? "ja" : ""}</TableCell>
            </TableRow>
          ))}
        </TableBody>
      </Table>

      {editing && (
        <WorldForm
          key={editing.originalId ?? "new"}
          canEdit={canEdit}
          busy={busy}
          originalId={editing.originalId}
          initial={editing.form}
          realms={realms}
          newKey={newKey}
          onCancel={() => setEditing(null)}
          onSave={async (form) => {
            const ok =
              editing.originalId == null
                ? await run(() => adminApi.createWorld(form), `World ${form.worldId} aangemaakt.`)
                : await run(() => adminApi.updateWorld(editing.originalId!, form), `World ${form.worldId} opgeslagen.`);
            if (ok) {
              setEditing({ originalId: form.worldId, form });
            }
          }}
          onDelete={async () => {
            if (editing.originalId != null && window.confirm(`World ${editing.originalId} verwijderen?`)) {
              if (await run(() => adminApi.deleteWorld(editing.originalId!), `World ${editing.originalId} verwijderd.`)) {
                setEditing(null);
              }
            }
          }}
          onGenerateKey={async () => {
            if (editing.originalId == null) return;
            await run(async () => setNewKey((await adminApi.generateWorldKey(editing.originalId!)).worldKey), "Nieuwe world key gemaakt. Zet hem in game.yml van deze world; hij wordt maar één keer getoond.");
          }}
          onClearKey={async () => {
            if (editing.originalId != null) await run(() => adminApi.clearWorldKey(editing.originalId!), "World key gewist.");
          }}
        />
      )}

      <RebootsCard canEdit={canEdit} busy={busy} worlds={worlds} reboots={reboots} run={run} />
      {canEdit && <BroadcastCard busy={busy} worlds={worlds} run={run} />}
    </div>
  );
}

function WorldForm(props: {
  canEdit: boolean;
  busy: boolean;
  originalId: number | null;
  initial: WorldInput;
  realms: RealmRow[];
  newKey: string | null;
  onCancel: () => void;
  onSave: (form: WorldInput) => void;
  onDelete: () => void;
  onGenerateKey: () => void;
  onClearKey: () => void;
}) {
  const [form, setForm] = useState<WorldInput>(props.initial);
  const flags = parseFlagsCsvToSet(form.flags);
  const set = (patch: Partial<WorldInput>) => setForm({ ...form, ...patch });
  const disabled = !props.canEdit || props.busy;

  return (
    <Card>
      <CardHeader>
        <CardTitle className="text-base">{props.originalId == null ? "Nieuwe world" : `World ${props.originalId}`}</CardTitle>
      </CardHeader>
      <CardContent className="space-y-4">
        <fieldset disabled={disabled} className="grid gap-3 md:grid-cols-3">
          <FieldRow label="World id" htmlFor="w-id">
            <Input id="w-id" type="number" value={form.worldId} onChange={(e) => set({ worldId: Number(e.target.value) })} />
          </FieldRow>
          <FieldRow label="Host" htmlFor="w-host">
            <Input id="w-host" value={form.host} onChange={(e) => set({ host: e.target.value })} />
          </FieldRow>
          <FieldRow label="Activity" htmlFor="w-act">
            <Input id="w-act" value={form.activity} onChange={(e) => set({ activity: e.target.value })} />
          </FieldRow>
          <FieldRow label="Locatie" htmlFor="w-loc">
            <NativeSelect id="w-loc" value={String(form.location)} onChange={(e) => set({ location: Number(e.target.value) })}>
              {WORLD_LOCATION_OPTIONS.map((o) => (
                <option key={o.value} value={o.value}>
                  {o.label}
                </option>
              ))}
            </NativeSelect>
          </FieldRow>
          <FieldRow label="Realm" htmlFor="w-realm">
            <NativeSelect id="w-realm" value={form.realmId} onChange={(e) => set({ realmId: Number(e.target.value) })}>
              {props.realms.map((r) => (
                <option key={r.realmId} value={r.realmId}>
                  {r.realmId} · {r.name}
                </option>
              ))}
            </NativeSelect>
          </FieldRow>
          <FieldRow label="Volgorde" htmlFor="w-sort">
            <Input id="w-sort" type="number" value={form.sortOrder} onChange={(e) => set({ sortOrder: Number(e.target.value) })} />
          </FieldRow>
          <FieldRow label="Max spelers (leeg = geen limiet)" htmlFor="w-max">
            <Input id="w-max" type="number" value={form.maxPlayers ?? ""} onChange={(e) => set({ maxPlayers: e.target.value === "" ? null : Number(e.target.value) })} />
          </FieldRow>
          <div className="flex items-end">
            <CheckboxRow label="World staat aan" checked={form.enabled} onChange={(v) => set({ enabled: v })} disabled={disabled} />
          </div>
        </fieldset>

        <details>
          <summary className="cursor-pointer text-sm font-medium">Flags ({flags.size})</summary>
          <div className="mt-2 grid gap-1 sm:grid-cols-2 lg:grid-cols-3">
            {WORLD_FLAG_CATALOG.map((f) => (
              <CheckboxRow
                key={f.name}
                label={f.name}
                disabled={disabled}
                checked={flags.has(f.name)}
                onChange={(v) => {
                  const next = new Set(flags);
                  if (v) next.add(f.name);
                  else next.delete(f.name);
                  set({ flags: flagsSetToOrderedCsv(next) });
                }}
              />
            ))}
          </div>
        </details>

        <div className="grid gap-3 md:grid-cols-3">
          <div className="space-y-2">
            <CheckboxRow label="Minimum total level" checked={form.loginGateMinLevelEnabled} disabled={disabled} onChange={(v) => set({ loginGateMinLevelEnabled: v })} />
            <Input type="number" disabled={disabled || !form.loginGateMinLevelEnabled} value={form.loginMinTotalLevel} onChange={(e) => set({ loginMinTotalLevel: Number(e.target.value) })} />
          </div>
          <div className="space-y-2">
            <CheckboxRow label="Minimum rang" checked={form.loginGateRightsEnabled} disabled={disabled} onChange={(v) => set({ loginGateRightsEnabled: v })} />
            <NativeSelect disabled={disabled || !form.loginGateRightsEnabled} value={form.loginMinRightsToken ?? "modlevel.admin"} onChange={(e) => set({ loginMinRightsToken: e.target.value })}>
              {RIGHTS_OPTIONS.map((o) => (
                <option key={o.value} value={o.value}>
                  {o.label}
                </option>
              ))}
            </NativeSelect>
          </div>
          <div className="space-y-2">
            <CheckboxRow label="Alleen whitelist" checked={form.loginGateWhitelistEnabled} disabled={disabled} onChange={(v) => set({ loginGateWhitelistEnabled: v })} />
            <Textarea
              rows={3}
              disabled={disabled}
              placeholder="Eén accountnaam per regel"
              value={form.whitelist.join("\n")}
              onChange={(e) => set({ whitelist: e.target.value.split(/\r?\n/) })}
            />
          </div>
        </div>

        {props.newKey && (
          <div className="rounded-md border border-amber-500/50 bg-amber-500/10 p-3 text-sm">
            Nieuwe world key (wordt niet opnieuw getoond): <code className="select-all font-mono">{props.newKey}</code>
          </div>
        )}

        <div className="flex flex-wrap gap-2">
          {props.canEdit && (
            <Button disabled={props.busy} onClick={() => props.onSave({ ...form, whitelist: form.whitelist.map((s) => s.trim()).filter(Boolean) })}>
              Opslaan
            </Button>
          )}
          {props.canEdit && props.originalId != null && (
            <>
              <Button variant="outline" disabled={props.busy} onClick={props.onGenerateKey}>
                Nieuwe world key
              </Button>
              <Button variant="outline" disabled={props.busy} onClick={props.onClearKey}>
                Key wissen
              </Button>
              <Button variant="destructive" disabled={props.busy} onClick={props.onDelete}>
                Verwijderen
              </Button>
            </>
          )}
          <Button variant="ghost" onClick={props.onCancel}>
            Sluiten
          </Button>
        </div>
      </CardContent>
    </Card>
  );
}

function WorldPicker({ worlds, all, setAll, selected, setSelected }: {
  worlds: WorldRow[];
  all: boolean;
  setAll: (v: boolean) => void;
  selected: Set<number>;
  setSelected: (s: Set<number>) => void;
}) {
  return (
    <div className="space-y-1">
      <CheckboxRow label="Alle worlds" checked={all} onChange={setAll} />
      {!all && (
        <div className="flex flex-wrap gap-3 pl-6">
          {worlds.map((w) => (
            <CheckboxRow
              key={w.worldId}
              label={String(w.worldId)}
              checked={selected.has(w.worldId)}
              onChange={(v) => {
                const next = new Set(selected);
                if (v) next.add(w.worldId);
                else next.delete(w.worldId);
                setSelected(next);
              }}
            />
          ))}
        </div>
      )}
    </div>
  );
}

type Run = (action: () => Promise<unknown>, done: string) => Promise<boolean>;

function RebootsCard({ canEdit, busy, worlds, reboots, run }: { canEdit: boolean; busy: boolean; worlds: WorldRow[]; reboots: RebootRow[]; run: Run }) {
  const [all, setAll] = useState(true);
  const [selected, setSelected] = useState<Set<number>>(new Set());
  const [minutes, setMinutes] = useState("5");
  const [message, setMessage] = useState("");
  return (
    <Card>
      <CardHeader>
        <CardTitle className="text-base">Geplande reboots</CardTitle>
      </CardHeader>
      <CardContent className="space-y-3">
        {reboots.length === 0 ? (
          <p className="text-sm text-muted-foreground">Geen.</p>
        ) : (
          <ul className="space-y-1 text-sm">
            {reboots.map((r) => (
              <li key={r.id} className="flex items-center gap-2">
                {r.worldId == null ? "Alle worlds" : `World ${r.worldId}`} om {formatDate(r.rebootAt)} — {r.message} ({r.createdBy})
                {canEdit && (
                  <Button size="sm" variant="outline" disabled={busy} onClick={() => run(() => adminApi.cancelReboot(r.id), `Reboot ${r.id} geannuleerd.`)}>
                    Annuleren
                  </Button>
                )}
              </li>
            ))}
          </ul>
        )}
        {canEdit && (
          <div className="grid gap-3 border-t pt-3 md:grid-cols-3">
            <WorldPicker worlds={worlds} all={all} setAll={setAll} selected={selected} setSelected={setSelected} />
            <FieldRow label="Over (minuten)" htmlFor="rb-min">
              <Input id="rb-min" type="number" min={1} value={minutes} onChange={(e) => setMinutes(e.target.value)} />
            </FieldRow>
            <FieldRow label="Bericht" htmlFor="rb-msg">
              <Input id="rb-msg" value={message} onChange={(e) => setMessage(e.target.value)} placeholder="Scheduled reboot." />
            </FieldRow>
            <div>
              <Button
                disabled={busy || !(Number(minutes) > 0)}
                onClick={() => run(() => adminApi.scheduleReboot(all ? null : [...selected], Math.round(Number(minutes) * 60), message), "Reboot gepland.")}
              >
                Reboot plannen
              </Button>
            </div>
          </div>
        )}
      </CardContent>
    </Card>
  );
}

function BroadcastCard({ busy, worlds, run }: { busy: boolean; worlds: WorldRow[]; run: Run }) {
  const [all, setAll] = useState(true);
  const [selected, setSelected] = useState<Set<number>>(new Set());
  const [message, setMessage] = useState("");
  const [url, setUrl] = useState("");
  const [icon, setIcon] = useState("");
  return (
    <Card>
      <CardHeader>
        <CardTitle className="text-base">Broadcast</CardTitle>
      </CardHeader>
      <CardContent className="grid gap-3 md:grid-cols-3">
        <WorldPicker worlds={worlds} all={all} setAll={setAll} selected={selected} setSelected={setSelected} />
        <div className="space-y-2 md:col-span-2">
          <FieldRow label="Bericht" htmlFor="bc-msg">
            <Input id="bc-msg" value={message} onChange={(e) => setMessage(e.target.value)} />
          </FieldRow>
          <div className="grid gap-2 sm:grid-cols-2">
            <FieldRow label="Link (optioneel)" htmlFor="bc-url">
              <Input id="bc-url" value={url} onChange={(e) => setUrl(e.target.value)} />
            </FieldRow>
            <FieldRow label="Icoon (optioneel)" htmlFor="bc-icon">
              <Input id="bc-icon" value={icon} onChange={(e) => setIcon(e.target.value)} />
            </FieldRow>
          </div>
        </div>
        <div>
          <Button
            disabled={busy || !message.trim()}
            onClick={async () => {
              if (await run(() => adminApi.broadcast(all ? null : [...selected], message, url, icon), "Broadcast verstuurd.")) setMessage("");
            }}
          >
            Versturen
          </Button>
        </div>
      </CardContent>
    </Card>
  );
}
