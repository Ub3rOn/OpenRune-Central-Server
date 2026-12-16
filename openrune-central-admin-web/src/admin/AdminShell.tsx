import { useState } from "react";
import { rankAtLeast, RANK_LABEL, type Me } from "@/adminApi";
import { AccountsTab } from "./AccountsTab";
import { AuditTab } from "./AuditTab";
import { RealmsTab } from "./RealmsTab";
import { WorldsTab } from "./WorldsTab";
import { Button } from "@/components/ui/button";
import { Card, CardContent, CardHeader, CardTitle } from "@/components/ui/card";
import { cn } from "@/lib/utils";

export type AdminSectionId = "accounts" | "worlds" | "realms" | "audit";

export function AdminShell({ me, onLogout }: { me: Me; onLogout: () => void }) {
  const [section, setSection] = useState<AdminSectionId>("accounts");
  const nav: { id: AdminSectionId; label: string; show: boolean }[] = [
    { id: "accounts", label: "Accounts", show: true },
    { id: "worlds", label: "Worlds", show: true },
    { id: "realms", label: "Realms", show: true },
    { id: "audit", label: "Logboek", show: rankAtLeast(me.rank, "ADMIN") },
  ];

  return (
    <Card className="min-h-[calc(100vh-3rem)]">
      <CardHeader className="flex flex-row items-center justify-between pb-2">
        <CardTitle className="text-xl">Beheer</CardTitle>
        <div className="flex items-center gap-3 text-sm">
          <span>
            {me.username} <span className="text-muted-foreground">({RANK_LABEL[me.rank]})</span>
          </span>
          <Button type="button" variant="outline" size="sm" onClick={onLogout}>
            Uitloggen
          </Button>
        </div>
      </CardHeader>
      <CardContent>
        <div className="flex flex-col gap-6 md:flex-row md:items-start">
          <nav className="flex w-full flex-col gap-1 border-b border-border pb-4 md:w-44 md:shrink-0 md:border-b-0 md:border-r md:pb-0 md:pr-4">
            {nav
              .filter((item) => item.show)
              .map((item) => (
                <Button
                  key={item.id}
                  type="button"
                  variant={section === item.id ? "secondary" : "ghost"}
                  className={cn("justify-start font-normal", section === item.id && "font-medium")}
                  onClick={() => setSection(item.id)}
                >
                  {item.label}
                </Button>
              ))}
          </nav>
          <div className="min-w-0 flex-1">
            {section === "accounts" && <AccountsTab me={me} />}
            {section === "worlds" && <WorldsTab me={me} />}
            {section === "realms" && <RealmsTab me={me} />}
            {section === "audit" && <AuditTab />}
          </div>
        </div>
      </CardContent>
    </Card>
  );
}
