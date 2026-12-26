import type { ReactNode, SelectHTMLAttributes } from "react";
import { Label } from "@/components/ui/label";
import { cn } from "@/lib/utils";

export function NativeSelect({ className, ...props }: SelectHTMLAttributes<HTMLSelectElement>) {
  return (
    <select
      className={cn(
        "flex h-9 w-full rounded-md border border-input bg-background px-3 py-1 text-sm shadow-sm focus-visible:outline-none focus-visible:ring-1 focus-visible:ring-ring disabled:opacity-50",
        className,
      )}
      {...props}
    />
  );
}

export function FieldRow({ label, htmlFor, children }: { label: string; htmlFor?: string; children: ReactNode }) {
  return (
    <div className="space-y-1">
      <Label htmlFor={htmlFor} className="text-xs text-muted-foreground">
        {label}
      </Label>
      {children}
    </div>
  );
}

export function Notice({ error, info }: { error?: string | null; info?: string | null }) {
  if (error) {
    return <p className="rounded-md border border-destructive/40 bg-destructive/10 px-3 py-2 text-sm text-destructive">{error}</p>;
  }
  if (info) {
    return <p className="rounded-md border border-border bg-muted px-3 py-2 text-sm">{info}</p>;
  }
  return null;
}

export function StatusBadge({ status }: { status: string }) {
  const active = status === "open" || status === "published";
  return (
    <span
      className={cn(
        "inline-block rounded-md border px-1.5 py-0.5 text-xs font-medium",
        active ? "border-primary bg-primary text-primary-foreground" : "border-border bg-muted text-muted-foreground",
      )}
    >
      {status}
    </span>
  );
}

export function CheckboxRow({ label, checked, onChange, disabled }: { label: string; checked: boolean; onChange: (v: boolean) => void; disabled?: boolean }) {
  return (
    <label className="flex cursor-pointer items-center gap-2 text-sm">
      <input type="checkbox" className="h-4 w-4" checked={checked} disabled={disabled} onChange={(e) => onChange(e.target.checked)} />
      {label}
    </label>
  );
}
