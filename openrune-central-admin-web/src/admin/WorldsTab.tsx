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
  const [shownKey, setShownKey] = useState<string | null>(null);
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
    setShownKey(null);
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
          <Button onClick={() => { setShownKey(null); setEditing({ originalId: null, form: emptyWorld(realms[0]?.realmId ?? 1) }); }}>
            New world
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
            <TableHead>Location</TableHead>
            <TableHead>Realm</TableHead>
            <TableHead>Online</TableHead>
            <TableHead>Enabled</TableHead>
            <TableHead>Key</TableHead>
            <TableHead>Login gates</TableHead>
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
              <TableCell>{w.enabled ? "yes" : "no"}</TableCell>
              <TableCell>{w.hasKey ? "yes" : "no"}</TableCell>
              <TableCell>{w.loginRestrictionsEnabled ? "yes" : ""}</TableCell>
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
          shownKey={shownKey}
          isOwner={me.rank === "OWNER"}
          hasKey={worlds.find((w) => w.worldId === editing.originalId)?.hasKey ?? false}
          onCancel={() => setEditing(null)}
          onSave={async (form) => {
            const ok =
              editing.originalId == null
                ? await run(() => adminApi.createWorld(form), `World ${form.worldId} created.`)
                : await run(() => adminApi.updateWorld(editing.originalId!, form), `World ${form.worldId} saved.`);
            if (ok) {
              setEditing({ originalId: form.worldId, form });
            }
          }}
          onDelete={async () => {
            if (editing.originalId != null && window.confirm(`Delete world ${editing.originalId}?`)) {
              if (await run(() => adminApi.deleteWorld(editing.originalId!), `World ${editing.originalId} deleted.`)) {
                setEditing(null);
              }
            }
          }}
          onShowKey={async () => {
            if (editing.originalId == null) return;
            const id = editing.originalId;
            setError(null);
            setInfo(null);
            try {
              const view = await adminApi.worldKey(id);
              setShownKey(view.worldKey);
              if (!view.hasKey) setInfo(`World ${id} has no key.`);
              else if (view.worldKey == null) setInfo("This key was set before Central kept keys readable. Generate a new key to see it.");
            } catch (e) {
              setError(errorText(e));
            }
          }}
          onGenerateKey={async () => {
            if (editing.originalId == null) return;
            const id = editing.originalId;
            if (!window.confirm(`Generate a new key for world ${id}? The game server of this world cannot connect until game.yml has the new key.`)) return;
            await run(async () => setShownKey((await adminApi.generateWorldKey(id)).worldKey), `New key for world ${id}. Put it in game.yml (central.world-key) of this world and restart it.`);
          }}
          onClearKey={async () => {
            if (editing.originalId == null) return;
            const id = editing.originalId;
            if (!window.confirm(`Clear the key of world ${id}? Central then refuses its game server until a new key is set.`)) return;
            if (await run(() => adminApi.clearWorldKey(id), "World key cleared.")) setShownKey(null);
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
  shownKey: string | null;
  isOwner: boolean;
  hasKey: boolean;
  onCancel: () => void;
  onSave: (form: WorldInput) => void;
  onDelete: () => void;
  onShowKey: () => void;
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
        <CardTitle className="text-base">{props.originalId == null ? "New world" : `World ${props.originalId}`}</CardTitle>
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
          <FieldRow label="Location" htmlFor="w-loc">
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
          <FieldRow label="Sort order" htmlFor="w-sort">
            <Input id="w-sort" type="number" value={form.sortOrder} onChange={(e) => set({ sortOrder: Number(e.target.value) })} />
          </FieldRow>
          <FieldRow label="Max players (empty = no limit)" htmlFor="w-max">
            <Input id="w-max" type="number" value={form.maxPlayers ?? ""} onChange={(e) => set({ maxPlayers: e.target.value === "" ? null : Number(e.target.value) })} />
          </FieldRow>
          <div className="flex items-end">
            <CheckboxRow label="World enabled" checked={form.enabled} onChange={(v) => set({ enabled: v })} disabled={disabled} />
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
            <CheckboxRow label="Minimum rank" checked={form.loginGateRightsEnabled} disabled={disabled} onChange={(v) => set({ loginGateRightsEnabled: v })} />
            <NativeSelect disabled={disabled || !form.loginGateRightsEnabled} value={form.loginMinRightsToken ?? "modlevel.admin"} onChange={(e) => set({ loginMinRightsToken: e.target.value })}>
              {RIGHTS_OPTIONS.map((o) => (
                <option key={o.value} value={o.value}>
                  {o.label}
                </option>
              ))}
            </NativeSelect>
          </div>
          <div className="space-y-2">
            <CheckboxRow label="Whitelist only" checked={form.loginGateWhitelistEnabled} disabled={disabled} onChange={(v) => set({ loginGateWhitelistEnabled: v })} />
            <Textarea
              rows={3}
              disabled={disabled}
              placeholder="One account name per line"
              value={form.whitelist.join("\n")}
              onChange={(e) => set({ whitelist: e.target.value.split(/\r?\n/) })}
            />
          </div>
        </div>

        {props.shownKey && (
          <div className="rounded-md border border-amber-500/50 bg-amber-500/10 p-3 text-sm">
            World key: <code className="select-all break-all font-mono">{props.shownKey}</code>
            <p className="mt-1 text-xs text-muted-foreground">Keep it secret: anyone with this key can run a game server as this world.</p>
          </div>
        )}

        <div className="flex flex-wrap gap-2">
          {props.canEdit && (
            <Button disabled={props.busy} onClick={() => props.onSave({ ...form, whitelist: form.whitelist.map((s) => s.trim()).filter(Boolean) })}>
              Save
            </Button>
          )}
          {props.canEdit && props.originalId != null && (
            <>
              {props.isOwner && props.hasKey && (
                <Button variant="outline" disabled={props.busy} onClick={props.onShowKey}>
                  Show key
                </Button>
              )}
              <Button variant="outline" disabled={props.busy} onClick={props.onGenerateKey}>
                {props.hasKey ? "Generate new key" : "Generate key"}
              </Button>
              {props.hasKey && (
                <Button variant="outline" disabled={props.busy} onClick={props.onClearKey}>
                  Clear key
                </Button>
              )}
              <Button variant="destructive" disabled={props.busy} onClick={props.onDelete}>
                Delete
              </Button>
            </>
          )}
          <Button variant="ghost" onClick={props.onCancel}>
            Close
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
      <CheckboxRow label="All worlds" checked={all} onChange={setAll} />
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
        <CardTitle className="text-base">Scheduled reboots</CardTitle>
      </CardHeader>
      <CardContent className="space-y-3">
        {reboots.length === 0 ? (
          <p className="text-sm text-muted-foreground">None.</p>
        ) : (
          <ul className="space-y-1 text-sm">
            {reboots.map((r) => (
              <li key={r.id} className="flex items-center gap-2">
                {r.worldId == null ? "All worlds" : `World ${r.worldId}`} at {formatDate(r.rebootAt)} — {r.message} ({r.createdBy})
                {canEdit && (
                  <Button size="sm" variant="outline" disabled={busy} onClick={() => run(() => adminApi.cancelReboot(r.id), `Reboot ${r.id} cancelled.`)}>
                    Cancel
                  </Button>
                )}
              </li>
            ))}
          </ul>
        )}
        {canEdit && (
          <div className="grid gap-3 border-t pt-3 md:grid-cols-3">
            <WorldPicker worlds={worlds} all={all} setAll={setAll} selected={selected} setSelected={setSelected} />
            <FieldRow label="In (minutes)" htmlFor="rb-min">
              <Input id="rb-min" type="number" min={1} value={minutes} onChange={(e) => setMinutes(e.target.value)} />
            </FieldRow>
            <FieldRow label="Message" htmlFor="rb-msg">
              <Input id="rb-msg" value={message} onChange={(e) => setMessage(e.target.value)} placeholder="Scheduled reboot." />
            </FieldRow>
            <div>
              <Button
                disabled={busy || !(Number(minutes) > 0)}
                onClick={() => run(() => adminApi.scheduleReboot(all ? null : [...selected], Math.round(Number(minutes) * 60), message), "Reboot scheduled.")}
              >
                Schedule reboot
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
          <FieldRow label="Message" htmlFor="bc-msg">
            <Input id="bc-msg" value={message} onChange={(e) => setMessage(e.target.value)} />
          </FieldRow>
          <div className="grid gap-2 sm:grid-cols-2">
            <FieldRow label="Link (optional)" htmlFor="bc-url">
              <Input id="bc-url" value={url} onChange={(e) => setUrl(e.target.value)} />
            </FieldRow>
            <FieldRow label="Icon (optional)" htmlFor="bc-icon">
              <Input id="bc-icon" value={icon} onChange={(e) => setIcon(e.target.value)} />
            </FieldRow>
          </div>
        </div>
        <div>
          <Button
            disabled={busy || !message.trim()}
            onClick={async () => {
              if (await run(() => adminApi.broadcast(all ? null : [...selected], message, url, icon), "Broadcast sent.")) setMessage("");
            }}
          >
            Send
          </Button>
        </div>
      </CardContent>
    </Card>
  );
}
