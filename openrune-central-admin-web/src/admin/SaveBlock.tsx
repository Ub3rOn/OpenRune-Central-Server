import { useEffect, useState } from "react";
import { adminApi, errorText, type SaveView } from "@/adminApi";
import { Table, TableBody, TableCell, TableHead, TableHeader, TableRow } from "@/components/ui/table";
import { Notice } from "./ui";

const STAT_NAMES = [
  "Attack", "Defence", "Strength", "Hitpoints", "Ranged", "Prayer", "Magic", "Cooking", "Woodcutting",
  "Fletching", "Fishing", "Firemaking", "Crafting", "Smithing", "Mining", "Herblore", "Agility", "Thieving",
  "Slayer", "Farming", "Runecrafting", "Hunter", "Construction", "Sailing",
];

const INV_LABEL: Record<string, string> = { "inv.inv": "Inventory", "inv.worn": "Equipment", "inv.bank": "Bank" };

export function SaveBlock({ accountId, characterId }: { accountId: number; characterId: number }) {
  const [save, setSave] = useState<SaveView | null>(null);
  const [error, setError] = useState<string | null>(null);

  useEffect(() => {
    setSave(null);
    setError(null);
    adminApi.save(accountId, characterId).then(setSave, (e) => setError(errorText(e)));
  }, [accountId, characterId]);

  if (error) {
    return <Notice error={error} />;
  }
  if (!save) {
    return <p className="text-sm text-muted-foreground">Loading save…</p>;
  }
  if (!save.hasSave) {
    return <p className="text-sm text-muted-foreground">This character has no save yet.</p>;
  }
  const stats = save.stats.filter((s) => s.statId < STAT_NAMES.length);
  const total = stats.reduce((sum, s) => sum + s.baseLevel, 0);
  return (
    <div className="space-y-3">
      <p className="text-sm">
        Position {save.x}, {save.z} (plane {save.plane}) · run energy {Math.round(save.runEnergy / 100)}% · total level {total}
      </p>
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
                <TableCell className="py-1">{STAT_NAMES[s.statId]}</TableCell>
                <TableCell className="py-1 text-right">
                  {s.level === s.baseLevel ? s.baseLevel : `${s.level}/${s.baseLevel}`}
                </TableCell>
                <TableCell className="py-1 text-right font-mono text-xs">{s.xp.toLocaleString("en-GB")}</TableCell>
              </TableRow>
            ))}
          </TableBody>
        </Table>
        <div className="space-y-3">
          {Object.entries(save.inventories).map(([inv, slots]) => (
            <div key={inv}>
              <p className="text-xs font-medium uppercase text-muted-foreground">{INV_LABEL[inv] ?? inv}</p>
              <ul className="mt-1 max-h-48 overflow-auto font-mono text-xs">
                {slots.map((s) => (
                  <li key={s.slot}>
                    {s.slot}: {s.obj.replace(/^obj\./, "")} {s.count > 1 ? `× ${s.count.toLocaleString("en-GB")}` : ""}
                  </li>
                ))}
              </ul>
            </div>
          ))}
        </div>
      </div>
    </div>
  );
}
