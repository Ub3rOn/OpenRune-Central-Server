import { useCallback, useEffect, useState } from "react";
import { adminApi, errorText, rankAtLeast, type Me, type RealmRow } from "@/adminApi";
import { Button } from "@/components/ui/button";
import { Card, CardContent, CardHeader, CardTitle } from "@/components/ui/card";
import { Input } from "@/components/ui/input";
import { Table, TableBody, TableCell, TableHead, TableHeader, TableRow } from "@/components/ui/table";
import { CheckboxRow, FieldRow, Notice } from "./ui";

const EMPTY: RealmRow = {
  realmId: 1,
  name: "",
  description: "",
  loginMessage: "",
  loginBroadcast: "",
  spawnCoord: "0_50_50_21_18",
  respawnCoord: "0_50_50_21_18",
  devMode: false,
  requireRegistration: false,
  autoAssignDisplayNames: false,
  playerXpRateInHundreds: 100,
  globalXpRateInHundreds: 100,
};

export function RealmsTab({ me }: { me: Me }) {
  const canEdit = rankAtLeast(me.rank, "ADMIN");
  const [realms, setRealms] = useState<RealmRow[]>([]);
  const [editing, setEditing] = useState<{ originalId: number | null; form: RealmRow } | null>(null);
  const [error, setError] = useState<string | null>(null);
  const [info, setInfo] = useState<string | null>(null);
  const [busy, setBusy] = useState(false);

  const load = useCallback(() => {
    adminApi.realms().then(setRealms, (e) => setError(errorText(e)));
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

  const form = editing?.form;
  const set = (patch: Partial<RealmRow>) => editing && setEditing({ ...editing, form: { ...editing.form, ...patch } });

  return (
    <div className="space-y-4">
      <div className="flex items-center justify-between">
        <h2 className="text-lg font-semibold">Realms</h2>
        {canEdit && <Button onClick={() => setEditing({ originalId: null, form: EMPTY })}>Nieuwe realm</Button>}
      </div>
      <p className="text-sm text-muted-foreground">Wijzigingen aan een realm gelden pas na een herstart van de gameserver.</p>
      <Notice error={error} info={info} />
      <Table>
        <TableHeader>
          <TableRow>
            <TableHead>Id</TableHead>
            <TableHead>Naam</TableHead>
            <TableHead>Spawn</TableHead>
            <TableHead>XP-rate</TableHead>
            <TableHead>Dev</TableHead>
            <TableHead>Registratie verplicht</TableHead>
          </TableRow>
        </TableHeader>
        <TableBody>
          {realms.map((r) => (
            <TableRow key={r.realmId} className="cursor-pointer" onClick={() => setEditing({ originalId: r.realmId, form: r })}>
              <TableCell>{r.realmId}</TableCell>
              <TableCell>{r.name}</TableCell>
              <TableCell className="font-mono text-xs">{r.spawnCoord}</TableCell>
              <TableCell>{r.playerXpRateInHundreds / 100}x</TableCell>
              <TableCell>{r.devMode ? "ja" : ""}</TableCell>
              <TableCell>{r.requireRegistration ? "ja" : "nee"}</TableCell>
            </TableRow>
          ))}
        </TableBody>
      </Table>

      {editing && form && (
        <Card>
          <CardHeader>
            <CardTitle className="text-base">{editing.originalId == null ? "Nieuwe realm" : `Realm ${editing.originalId}`}</CardTitle>
          </CardHeader>
          <CardContent className="space-y-4">
            <fieldset disabled={!canEdit || busy} className="grid gap-3 md:grid-cols-3">
              <FieldRow label="Realm id" htmlFor="r-id">
                <Input id="r-id" type="number" value={form.realmId} onChange={(e) => set({ realmId: Number(e.target.value) })} />
              </FieldRow>
              <FieldRow label="Naam" htmlFor="r-name">
                <Input id="r-name" value={form.name} onChange={(e) => set({ name: e.target.value })} />
              </FieldRow>
              <FieldRow label="Omschrijving" htmlFor="r-desc">
                <Input id="r-desc" value={form.description ?? ""} onChange={(e) => set({ description: e.target.value })} />
              </FieldRow>
              <FieldRow label="Loginbericht" htmlFor="r-msg">
                <Input id="r-msg" value={form.loginMessage ?? ""} onChange={(e) => set({ loginMessage: e.target.value })} />
              </FieldRow>
              <FieldRow label="Login-broadcast" htmlFor="r-bc">
                <Input id="r-bc" value={form.loginBroadcast ?? ""} onChange={(e) => set({ loginBroadcast: e.target.value })} />
              </FieldRow>
              <div />
              <FieldRow label="Spawn (plane_mx_mz_lx_lz)" htmlFor="r-spawn">
                <Input id="r-spawn" value={form.spawnCoord} onChange={(e) => set({ spawnCoord: e.target.value })} />
              </FieldRow>
              <FieldRow label="Respawn" htmlFor="r-respawn">
                <Input id="r-respawn" value={form.respawnCoord} onChange={(e) => set({ respawnCoord: e.target.value })} />
              </FieldRow>
              <div />
              <FieldRow label="Speler-XP-rate (100 = 1x)" htmlFor="r-pxp">
                <Input id="r-pxp" type="number" value={form.playerXpRateInHundreds} onChange={(e) => set({ playerXpRateInHundreds: Number(e.target.value) })} />
              </FieldRow>
              <FieldRow label="Globale XP-rate (100 = 1x)" htmlFor="r-gxp">
                <Input id="r-gxp" type="number" value={form.globalXpRateInHundreds} onChange={(e) => set({ globalXpRateInHundreds: Number(e.target.value) })} />
              </FieldRow>
            </fieldset>
            <div className="flex flex-wrap gap-4">
              <CheckboxRow label="Dev-modus (iedereen admin in het spel)" disabled={!canEdit} checked={form.devMode} onChange={(v) => set({ devMode: v })} />
              <CheckboxRow label="Registratie verplicht" disabled={!canEdit} checked={form.requireRegistration} onChange={(v) => set({ requireRegistration: v })} />
              <CheckboxRow label="Display names automatisch" disabled={!canEdit} checked={form.autoAssignDisplayNames} onChange={(v) => set({ autoAssignDisplayNames: v })} />
            </div>
            <div className="flex gap-2">
              {canEdit && (
                <Button
                  disabled={busy}
                  onClick={async () => {
                    const ok =
                      editing.originalId == null
                        ? await run(() => adminApi.createRealm(form), `Realm ${form.realmId} aangemaakt.`)
                        : await run(() => adminApi.updateRealm(editing.originalId!, form), `Realm ${form.realmId} opgeslagen.`);
                    if (ok) setEditing({ originalId: form.realmId, form });
                  }}
                >
                  Opslaan
                </Button>
              )}
              {canEdit && editing.originalId != null && (
                <Button
                  variant="destructive"
                  disabled={busy}
                  onClick={async () => {
                    if (window.confirm(`Realm ${editing.originalId} verwijderen?`) && (await run(() => adminApi.deleteRealm(editing.originalId!), `Realm ${editing.originalId} verwijderd.`))) {
                      setEditing(null);
                    }
                  }}
                >
                  Verwijderen
                </Button>
              )}
              <Button variant="ghost" onClick={() => setEditing(null)}>
                Sluiten
              </Button>
            </div>
          </CardContent>
        </Card>
      )}
    </div>
  );
}
