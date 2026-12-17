import { useEffect, useState } from "react";
import { adminApi, type CatalogObj } from "@/adminApi";
import { Input } from "@/components/ui/input";

export function ItemPicker({ value, onPick }: { value: string; onPick: (obj: CatalogObj) => void }) {
  const [query, setQuery] = useState(value.replace(/^obj\./, ""));
  const [results, setResults] = useState<CatalogObj[]>([]);
  const [open, setOpen] = useState(false);

  useEffect(() => {
    if (!open || query.trim().length < 2) {
      setResults([]);
      return;
    }
    const timer = setTimeout(() => {
      adminApi.searchObjs(query).then(setResults, () => setResults([]));
    }, 250);
    return () => clearTimeout(timer);
  }, [query, open]);

  return (
    <div className="relative">
      <Input
        placeholder="Search item…"
        value={query}
        onFocus={() => setOpen(true)}
        onChange={(e) => {
          setQuery(e.target.value);
          setOpen(true);
        }}
      />
      {open && results.length > 0 && (
        <ul className="absolute z-10 mt-1 max-h-64 w-full overflow-auto rounded-md border border-border bg-background text-sm shadow">
          {results.map((r) => (
            <li key={r.name}>
              <button
                type="button"
                className="w-full px-3 py-1 text-left hover:bg-muted"
                onClick={() => {
                  setQuery(r.name.replace(/^obj\./, ""));
                  setOpen(false);
                  onPick(r);
                }}
              >
                {r.label} <span className="text-xs text-muted-foreground">({r.name}{r.stackable ? ", stackable" : ""})</span>
              </button>
            </li>
          ))}
        </ul>
      )}
    </div>
  );
}
