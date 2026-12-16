import { useEffect, useState } from "react";
import { adminApi, errorText, formatDate, type AuditEntry, type Page } from "@/adminApi";
import { Button } from "@/components/ui/button";
import { Table, TableBody, TableCell, TableHead, TableHeader, TableRow } from "@/components/ui/table";
import { Notice } from "./ui";

export function AuditTab() {
  const [page, setPage] = useState(1);
  const [data, setData] = useState<Page<AuditEntry> | null>(null);
  const [error, setError] = useState<string | null>(null);

  useEffect(() => {
    adminApi.audit(page).then(setData, (e) => setError(errorText(e)));
  }, [page]);

  const pages = data ? Math.max(1, Math.ceil(data.total / data.pageSize)) : 1;
  return (
    <div className="space-y-3">
      <h2 className="text-lg font-semibold">Logboek</h2>
      <Notice error={error} />
      <Table>
        <TableHeader>
          <TableRow>
            <TableHead>Tijd</TableHead>
            <TableHead>Door</TableHead>
            <TableHead>Actie</TableHead>
            <TableHead>Account</TableHead>
            <TableHead>Details</TableHead>
          </TableRow>
        </TableHeader>
        <TableBody>
          {data?.items.map((e) => (
            <TableRow key={e.id}>
              <TableCell className="whitespace-nowrap text-xs">{formatDate(e.at)}</TableCell>
              <TableCell>{e.actorName}</TableCell>
              <TableCell className="font-mono text-xs">{e.action}</TableCell>
              <TableCell>{e.targetAccountId ?? ""}</TableCell>
              <TableCell className="max-w-[420px] truncate font-mono text-xs">{JSON.stringify(e.details)}</TableCell>
            </TableRow>
          ))}
        </TableBody>
      </Table>
      <div className="flex items-center gap-2 text-sm">
        <Button variant="outline" size="sm" disabled={page <= 1} onClick={() => setPage(page - 1)}>
          Vorige
        </Button>
        <span>
          Pagina {page} van {pages}
        </span>
        <Button variant="outline" size="sm" disabled={page >= pages} onClick={() => setPage(page + 1)}>
          Volgende
        </Button>
      </div>
    </div>
  );
}
