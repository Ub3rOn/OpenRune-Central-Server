import { useCallback, useEffect, useState } from "react";
import {
  adminApi,
  errorText,
  formatDate,
  fromLocalInput,
  rankAtLeast,
  toLocalInput,
  type Me,
  type NewsInput,
  type NewsList,
  type NewsPost,
} from "@/adminApi";
import { Button } from "@/components/ui/button";
import { Card, CardContent, CardHeader, CardTitle } from "@/components/ui/card";
import { Input } from "@/components/ui/input";
import { Table, TableBody, TableCell, TableHead, TableHeader, TableRow } from "@/components/ui/table";
import { Textarea } from "@/components/ui/textarea";
import { FieldRow, Notice, StatusBadge } from "./ui";

const EMPTY: NewsInput = { title: "", body: "" };
const MAX_TITLE = 80;
const MAX_BODY = 20_000;
const EXCERPT = 200;

function excerpt(body: string): string {
  if (body.length <= EXCERPT) {
    return body;
  }
  const cut = body.slice(0, EXCERPT);
  const space = cut.lastIndexOf(" ");
  return `${(space > EXCERPT / 2 ? cut.slice(0, space) : cut).trimEnd()}…`;
}

function isScheduled(post: NewsPost): boolean {
  return post.status === "published" && post.publishedAt != null && new Date(post.publishedAt) > new Date();
}

export function NewsTab({ me }: { me: Me }) {
  const canEdit = rankAtLeast(me.rank, "ADMIN");
  const [data, setData] = useState<NewsList | null>(null);
  const [selected, setSelected] = useState<number | "new" | null>(null);
  const [error, setError] = useState<string | null>(null);
  const [info, setInfo] = useState<string | null>(null);
  const [busy, setBusy] = useState(false);

  const load = useCallback(() => {
    adminApi.news().then(setData, (e) => setError(errorText(e)));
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

  const select = (next: number | "new" | null) => {
    setError(null);
    setInfo(null);
    setSelected(next);
  };

  const post = data?.posts.find((p) => p.id === selected);

  return (
    <div className="space-y-4">
      <div className="flex items-center justify-between">
        <h2 className="text-lg font-semibold">News</h2>
        {canEdit && <Button onClick={() => select("new")}>New post</Button>}
      </div>
      <p className="text-sm text-muted-foreground">
        The latest published post shows on the in-game welcome screen as a short excerpt with "Read more". A post with a
        publish date in the future stays hidden until then.
        {data && (data.latest ? ` Now showing: #${data.latest.id} ${data.latest.title}.` : " Nothing is showing right now.")}
      </p>
      <Notice error={error} info={info} />
      {data && data.posts.length === 0 && <p className="text-sm text-muted-foreground">No news posts yet.</p>}
      {data && data.posts.length > 0 && (
        <Table>
          <TableHeader>
            <TableRow>
              <TableHead>Id</TableHead>
              <TableHead>Status</TableHead>
              <TableHead>Title</TableHead>
              <TableHead>Publish date</TableHead>
            </TableRow>
          </TableHeader>
          <TableBody>
            {data.posts.map((p) => (
              <TableRow key={p.id} className="cursor-pointer" onClick={() => select(p.id)}>
                <TableCell>{p.id}</TableCell>
                <TableCell>
                  <StatusBadge status={isScheduled(p) ? "scheduled" : p.status} />
                </TableCell>
                <TableCell>
                  {p.title}
                  {data.latest?.id === p.id && <span className="text-muted-foreground"> · on welcome screen</span>}
                </TableCell>
                <TableCell>{formatDate(p.publishedAt)}</TableCell>
              </TableRow>
            ))}
          </TableBody>
        </Table>
      )}

      {canEdit && selected === "new" && (
        <NewsEditor
          key="new"
          title="New news post"
          initial={EMPTY}
          busy={busy}
          onCancel={() => select(null)}
          onSave={async (input) => {
            await run(async () => setSelected((await adminApi.createNews(input)).id), "Draft created.");
          }}
        />
      )}
      {post && (
        <NewsDetail
          key={post.id}
          post={post}
          canEdit={canEdit}
          busy={busy}
          onScreen={data?.latest?.id === post.id}
          run={run}
          onClose={() => select(null)}
        />
      )}
    </div>
  );
}

function NewsDetail({
  post,
  canEdit,
  busy,
  onScreen,
  run,
  onClose,
}: {
  post: NewsPost;
  canEdit: boolean;
  busy: boolean;
  onScreen: boolean;
  run: (action: () => Promise<unknown>, done: string) => Promise<boolean>;
  onClose: () => void;
}) {
  const [editing, setEditing] = useState(false);
  const [publishAt, setPublishAt] = useState(toLocalInput(post.publishedAt));
  const published = post.status === "published";
  const future = publishAt !== "" && new Date(publishAt) > new Date();

  if (editing && canEdit) {
    return (
      <NewsEditor
        title={`Edit news #${post.id}`}
        initial={{ title: post.title, body: post.body }}
        busy={busy}
        onCancel={() => setEditing(false)}
        onSave={async (input) => {
          if (await run(() => adminApi.updateNews(post.id, input), `Post #${post.id} saved.`)) {
            setEditing(false);
          }
        }}
      />
    );
  }

  const publish = () =>
    run(
      () => adminApi.publishNews(post.id, fromLocalInput(publishAt)),
      future ? `Post #${post.id} scheduled.` : `Post #${post.id} published.`,
    );

  return (
    <Card>
      <CardHeader>
        <CardTitle className="flex items-center gap-2 text-base">
          #{post.id} {post.title} <StatusBadge status={isScheduled(post) ? "scheduled" : post.status} />
        </CardTitle>
      </CardHeader>
      <CardContent className="space-y-4">
        <p className="text-sm text-muted-foreground">
          Created {formatDate(post.createdAt)}
          {post.publishedAt && ` · ${isScheduled(post) ? "goes live" : "publish date"} ${formatDate(post.publishedAt)}`}
          {onScreen && " · on the welcome screen now"}
        </p>
        <div className="space-y-1">
          <h3 className="text-sm font-medium">Welcome screen excerpt</h3>
          <p className="whitespace-pre-wrap break-words rounded-md border border-border bg-muted px-3 py-2 text-sm">
            {excerpt(post.body)}
            {post.body.length > EXCERPT && <span className="text-muted-foreground"> Read more</span>}
          </p>
        </div>
        <div className="space-y-1">
          <h3 className="text-sm font-medium">Full post</h3>
          <p className="whitespace-pre-wrap break-words text-sm">
            {post.body || <span className="text-muted-foreground">(empty)</span>}
          </p>
        </div>
        {canEdit && (
          <div className="max-w-xs">
            <FieldRow label="Publish date (local time; empty publishes now)" htmlFor="n-date">
              <Input id="n-date" type="datetime-local" value={publishAt} onChange={(e) => setPublishAt(e.target.value)} />
            </FieldRow>
          </div>
        )}
        <div className="flex flex-wrap gap-2">
          {canEdit && (
            <>
              {!published && (
                <Button disabled={busy} onClick={() => void publish()}>
                  {future ? "Schedule" : "Publish"}
                </Button>
              )}
              {published && (
                <>
                  <Button disabled={busy || publishAt === ""} onClick={() => void publish()}>
                    Change date
                  </Button>
                  <Button
                    variant="outline"
                    disabled={busy}
                    onClick={() => void run(() => adminApi.unpublishNews(post.id), `Post #${post.id} unpublished.`)}
                  >
                    Unpublish
                  </Button>
                </>
              )}
              <Button variant="outline" disabled={busy} onClick={() => setEditing(true)}>
                Edit
              </Button>
              <Button
                variant="destructive"
                disabled={busy}
                onClick={async () => {
                  if (
                    window.confirm(`Delete news post "${post.title}"? Links to #${post.id} stop working.`) &&
                    (await run(() => adminApi.deleteNews(post.id), `Post #${post.id} deleted.`))
                  ) {
                    onClose();
                  }
                }}
              >
                Delete
              </Button>
            </>
          )}
          <Button variant="ghost" onClick={onClose}>
            Close
          </Button>
        </div>
      </CardContent>
    </Card>
  );
}

function NewsEditor({
  title,
  initial,
  busy,
  onSave,
  onCancel,
}: {
  title: string;
  initial: NewsInput;
  busy: boolean;
  onSave: (input: NewsInput) => Promise<void>;
  onCancel: () => void;
}) {
  const [form, setForm] = useState(initial);

  return (
    <Card>
      <CardHeader>
        <CardTitle className="text-base">{title}</CardTitle>
      </CardHeader>
      <CardContent>
        <form
          className="space-y-4"
          onSubmit={(e) => {
            e.preventDefault();
            void onSave(form);
          }}
        >
          <FieldRow label={`Title (${form.title.length}/${MAX_TITLE})`} htmlFor="n-title">
            <Input
              id="n-title"
              value={form.title}
              maxLength={MAX_TITLE}
              required
              onChange={(e) => setForm({ ...form, title: e.target.value })}
            />
          </FieldRow>
          <FieldRow label="Text (plain text; line breaks are kept)" htmlFor="n-body">
            <Textarea
              id="n-body"
              rows={12}
              maxLength={MAX_BODY}
              value={form.body}
              onChange={(e) => setForm({ ...form, body: e.target.value })}
            />
          </FieldRow>
          <div className="flex gap-2">
            <Button type="submit" disabled={busy}>
              Save
            </Button>
            <Button type="button" variant="ghost" onClick={onCancel}>
              Cancel
            </Button>
          </div>
        </form>
      </CardContent>
    </Card>
  );
}
