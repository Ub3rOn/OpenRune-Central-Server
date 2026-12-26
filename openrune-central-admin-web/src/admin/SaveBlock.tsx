import { useCallback, useEffect, useRef, useState } from "react";
import { adminApi, errorText, type CatalogMeta, type SaveView, type SlotRow, type SlotValue } from "@/adminApi";
import { Button } from "@/components/ui/button";
import { Input } from "@/components/ui/input";
import { Table, TableBody, TableCell, TableHead, TableHeader, TableRow } from "@/components/ui/table";
import { ItemPicker } from "./ItemPicker";
import { FieldRow, NativeSelect, Notice } from "./ui";

const STAT_NAMES = [
  "Attack", "Defence", "Strength", "Hitpoints", "Ranged", "Prayer", "Magic", "Cooking", "Woodcutting",
  "Fletching", "Fishing", "Firemaking", "Crafting", "Smithing", "Mining", "Herblore", "Agility", "Thieving",
  "Slayer", "Farming", "Runecrafting", "Hunter", "Construction", "Sailing",
];

const INV_LABEL: Record<string, string> = { "inv.inv": "Inventory", "inv.worn": "Equipment", "inv.bank": "Bank" };

const invLabel = (inv: string) => INV_LABEL[inv] ?? inv.replace(/^inv\./, "").replace(/_/g, " ");

type Editing = { inv: string; slot: number | null; expected: SlotValue | null; obj: string; count: string };

export function SaveBlock({
  accountId,
  characterId,
  onlineWorldId,
  isOwner,
}: {
  accountId: number;
  characterId: number;
  onlineWorldId: number | null;
  isOwner: boolean;
}) {
  const [save, setSave] = useState<SaveView | null>(null);
  const [meta, setMeta] = useState<CatalogMeta | null>(null);
  const [error, setError] = useState<string | null>(null);
  const [info, setInfo] = useState<string | null>(null);
  const [busy, setBusy] = useState(false);
  const [editing, setEditing] = useState<Editing | null>(null);
  const [xpDraft, setXpDraft] = useState<Record<number, string>>({});
  const [addInv, setAddInv] = useState("");
  const [realmId, setRealmId] = useState<number | null>(null);
  const online = onlineWorldId != null;

  const latest = useRef(0);

  const load = useCallback(() => {
    const request = ++latest.current;
    adminApi.save(accountId, characterId, realmId).then(
      (s) => {
        if (request !== latest.current) return;
        setSave(s);
        setXpDraft({});
      },
      (e) => request === latest.current && setError(errorText(e)),
    );
  }, [accountId, characterId, realmId]);

  useEffect(() => {
    setSave(null);
    setError(null);
    setInfo(null);
    setEditing(null);
    load();
  }, [load, online]);

  useEffect(() => {
    if (isOwner) adminApi.catalogMeta().then(setMeta, () => setMeta(null));
  }, [isOwner]);

  const run = async (action: () => Promise<unknown>, done: string) => {
    setBusy(true);
    setError(null);
    setInfo(null);
    try {
      await action();
      setInfo(done);
      setEditing(null);
    } catch (e) {
      setError(errorText(e));
    } finally {
      setBusy(false);
      load();
    }
  };

  if (!save) {
    return error ? <Notice error={error} /> : <p className="text-sm text-muted-foreground">Loading save…</p>;
  }
  const realmPicker = save.realms.length > 1 && (
    <FieldRow label="Realm" htmlFor="save-realm">
      <NativeSelect id="save-realm" className="w-56" value={save.realmId ?? ""} disabled={busy} onChange={(e) => setRealmId(Number(e.target.value))}>
        {save.realms.map((r) => (
          <option key={r.realmId} value={r.realmId}>
            {r.name} (#{r.realmId})
          </option>
        ))}
      </NativeSelect>
    </FieldRow>
  );
  if (!save.hasSave) {
    return (
      <div className="space-y-3">
        {realmPicker}
        <p className="text-sm text-muted-foreground">This character has no save in this realm yet.</p>
      </div>
    );
  }

  const catalogLoaded = meta?.loaded === true;
  const editable = isOwner && catalogLoaded && !online;
  const statName = (id: number) => meta?.stats.find((s) => s.id === id)?.name ?? STAT_NAMES[id] ?? `Stat ${id}`;
  const stats = save.stats.filter((s) => s.statId < STAT_NAMES.length);
  const total = stats.reduce((sum, s) => sum + s.baseLevel, 0);
  const invNames = [...new Set([...Object.keys(save.inventories), ...(editable && editing?.slot === null ? [editing.inv] : [])])];

  const submitSlot = (edit: Editing) => {
    const count = Number(edit.count);
    if (!edit.obj || !Number.isInteger(count) || count < 1) {
      setError("Pick an item and an amount of at least 1.");
      return;
    }
    run(
      () => adminApi.editSlot(accountId, characterId, save.realmId, { inv: edit.inv, slot: edit.slot, expected: edit.expected, value: { obj: edit.obj, count } }),
      edit.slot === null ? `Item added to ${invLabel(edit.inv)}.` : `Slot ${edit.slot} of ${invLabel(edit.inv)} changed.`,
    );
  };

  const slotEditor = (edit: Editing) => (
    <div className="my-1 flex flex-wrap items-center gap-2 rounded-md border border-border p-2">
      <div className="min-w-64 flex-1">
        <ItemPicker value={edit.obj} onPick={(o) => setEditing({ ...edit, obj: o.name })} />
      </div>
      <Input className="w-32" type="number" min={1} value={edit.count} onChange={(e) => setEditing({ ...edit, count: e.target.value })} />
      <Button size="sm" disabled={busy} onClick={() => submitSlot(edit)}>
        Save
      </Button>
      <Button size="sm" variant="ghost" disabled={busy} onClick={() => setEditing(null)}>
        Cancel
      </Button>
    </div>
  );

  const slotLine = (inv: string, s: SlotRow) => {
    if (editing && editing.inv === inv && editing.slot === s.slot) return <li key={s.slot}>{slotEditor(editing)}</li>;
    return (
      <li key={s.slot} className="flex items-center gap-2">
        <span>
          {s.slot}: {s.obj.replace(/^obj\./, "")} {s.count > 1 ? `× ${s.count.toLocaleString("en-GB")}` : ""}
        </span>
        {editable && (
          <>
            <button
              type="button"
              className="text-xs text-primary underline"
              onClick={() => setEditing({ inv, slot: s.slot, expected: { obj: s.obj, count: s.count }, obj: s.obj, count: String(s.count) })}
            >
              Edit
            </button>
            <button
              type="button"
              className="text-xs text-destructive underline"
              onClick={() =>
                window.confirm(`Remove ${s.obj.replace(/^obj\./, "")} from slot ${s.slot}?`) &&
                run(
                  () => adminApi.editSlot(accountId, characterId, save.realmId, { inv, slot: s.slot, expected: { obj: s.obj, count: s.count }, value: null }),
                  `Slot ${s.slot} of ${invLabel(inv)} cleared.`,
                )
              }
            >
              Clear
            </button>
          </>
        )}
      </li>
    );
  };

  return (
    <div className="space-y-3">
      {realmPicker}
      <p className="text-sm">
        Position {save.x}, {save.z} (plane {save.plane}) · run energy {Math.round(save.runEnergy / 100)}% · total level {total}
      </p>
      {online && (
        <Notice info={`Player is online on world ${onlineWorldId}. Editing is possible after logout.`} />
      )}
      {isOwner && !online && meta != null && !catalogLoaded && <Notice info="Item catalog not loaded; editing is off." />}
      <Notice error={error} info={info} />
      <div className="grid gap-4 lg:grid-cols-2">
        <Table>
          <TableHeader>
            <TableRow>
              <TableHead>Skill</TableHead>
              <TableHead className="text-right">Level</TableHead>
              <TableHead className="text-right">XP</TableHead>
            </TableRow>
          </TableHeader>
          <TableBody>
            {stats.map((s) => (
              <TableRow key={s.statId}>
                <TableCell className="py-1">{statName(s.statId)}</TableCell>
                <TableCell className="py-1 text-right">{s.level === s.baseLevel ? s.baseLevel : `${s.level}/${s.baseLevel}`}</TableCell>
                <TableCell className="py-1 text-right font-mono text-xs">
                  {editable ? (
                    <span className="inline-flex items-center gap-1">
                      <Input
                        className="h-7 w-32 text-right font-mono text-xs"
                        type="number"
                        min={0}
                        max={200000000}
                        value={xpDraft[s.statId] ?? String(s.xp)}
                        onChange={(e) => setXpDraft({ ...xpDraft, [s.statId]: e.target.value })}
                      />
                      <Button
                        size="sm"
                        variant="outline"
                        className="h-7"
                        disabled={busy || xpDraft[s.statId] === undefined || Number(xpDraft[s.statId]) === s.xp}
                        onClick={() =>
                          run(
                            () => adminApi.setXp(accountId, characterId, save.realmId, { statId: s.statId, expectedXp: s.xp, xp: Number(xpDraft[s.statId]) }),
                            `${statName(s.statId)} XP set.`,
                          )
                        }
                      >
                        Set
                      </Button>
                    </span>
                  ) : (
                    s.xp.toLocaleString("en-GB")
                  )}
                </TableCell>
              </TableRow>
            ))}
          </TableBody>
        </Table>
        <div className="space-y-3">
          {invNames.map((inv) => {
            const slots = save.inventories[inv] ?? [];
            return (
              <div key={inv}>
                <div className="flex items-center gap-2">
                  <p className="text-xs font-medium uppercase text-muted-foreground">{invLabel(inv)}</p>
                  {editable && !(editing?.inv === inv && editing.slot === null) && (
                    <button
                      type="button"
                      className="text-xs text-primary underline"
                      onClick={() => setEditing({ inv, slot: null, expected: null, obj: "", count: "1" })}
                    >
                      Add item
                    </button>
                  )}
                </div>
                {editing?.inv === inv && editing.slot === null && slotEditor(editing)}
                <ul className="mt-1 max-h-48 overflow-auto font-mono text-xs">{slots.map((s) => slotLine(inv, s))}</ul>
              </div>
            );
          })}
          {editable && meta && (
            <div className="flex items-center gap-2">
              <NativeSelect className="w-56" value={addInv} onChange={(e) => setAddInv(e.target.value)}>
                <option value="">Add to another inventory…</option>
                {meta.invs
                  .filter((i) => !(i.name in save.inventories))
                  .map((i) => (
                    <option key={i.name} value={i.name}>
                      {invLabel(i.name)}
                    </option>
                  ))}
              </NativeSelect>
              <Button
                size="sm"
                variant="outline"
                disabled={!addInv}
                onClick={() => {
                  setEditing({ inv: addInv, slot: null, expected: null, obj: "", count: "1" });
                  setAddInv("");
                }}
              >
                Add item
              </Button>
            </div>
          )}
        </div>
      </div>
    </div>
  );
}
