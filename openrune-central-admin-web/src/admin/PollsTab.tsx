import { useCallback, useEffect, useState } from "react";
import {
  adminApi,
  errorText,
  formatDate,
  fromLocalInput,
  rankAtLeast,
  toLocalInput,
  type Me,
  type PollDetail,
  type PollInput,
  type PollStatus,
  type PollSummary,
} from "@/adminApi";
import { Button } from "@/components/ui/button";
import { Card, CardContent, CardHeader, CardTitle } from "@/components/ui/card";
import { Input } from "@/components/ui/input";
import { Table, TableBody, TableCell, TableHead, TableHeader, TableRow } from "@/components/ui/table";
import { Textarea } from "@/components/ui/textarea";
import { FieldRow, NativeSelect, Notice, StatusBadge } from "./ui";

const MAX_QUESTIONS = 4;
const MAX_OPTIONS = 15;
const MAX_TITLE = 80;
const MAX_QUESTION = 200;
const MAX_OPTION = 80;
const MAX_DESCRIPTION = 2000;
const RESULTS_REFRESH_MS = 5000;

type PollForm = Omit<PollInput, "closesAt"> & { closesAt: string };

const emptyQuestion = () => ({ text: "", options: ["", ""] });

function emptyForm(): PollForm {
  return { title: "", description: "", closesAt: "", questions: [emptyQuestion()] };
}

function toForm(poll: PollDetail): PollForm {
  return {
    title: poll.title,
    description: poll.description,
    closesAt: toLocalInput(poll.closesAt),
    questions: poll.questions.map((q) => ({ text: q.text, options: q.options.map((o) => o.text) })),
  };
}

function toInput(form: PollForm): PollInput {
  return { ...form, closesAt: fromLocalInput(form.closesAt) };
}

export function PollsTab({ me }: { me: Me }) {
  const canEdit = rankAtLeast(me.rank, "ADMIN");
  const [polls, setPolls] = useState<PollSummary[] | null>(null);
  const [selected, setSelected] = useState<number | "new" | null>(null);
  const [error, setError] = useState<string | null>(null);
  const [busy, setBusy] = useState(false);

  const load = useCallback(() => {
    adminApi.polls().then(setPolls, (e) => setError(errorText(e)));
  }, []);
  useEffect(load, [load]);

  const select = (next: number | "new" | null) => {
    setError(null);
    setSelected(next);
  };

  return (
    <div className="space-y-4">
      <div className="flex items-center justify-between">
        <h2 className="text-lg font-semibold">Polls</h2>
        {canEdit && <Button onClick={() => select("new")}>New poll</Button>}
      </div>
      <p className="text-sm text-muted-foreground">Open polls can be voted on at the in-game poll booths.</p>
      <Notice error={error} />
      {polls && polls.length === 0 && <p className="text-sm text-muted-foreground">No polls yet.</p>}
      {polls && polls.length > 0 && (
        <Table>
          <TableHeader>
            <TableRow>
              <TableHead>Id</TableHead>
              <TableHead>Status</TableHead>
              <TableHead>Title</TableHead>
              <TableHead>Closes</TableHead>
              <TableHead>Votes</TableHead>
            </TableRow>
          </TableHeader>
          <TableBody>
            {polls.map((p) => (
              <TableRow key={p.id} className="cursor-pointer" onClick={() => select(p.id)}>
                <TableCell>{p.id}</TableCell>
                <TableCell>
                  <StatusBadge status={p.effectiveStatus} />
                </TableCell>
                <TableCell>{p.title}</TableCell>
                <TableCell>{formatDate(p.closesAt)}</TableCell>
                <TableCell>{p.votes}</TableCell>
              </TableRow>
            ))}
          </TableBody>
        </Table>
      )}

      {canEdit && selected === "new" && (
        <PollEditor
          key="new"
          title="New poll"
          initial={emptyForm()}
          busy={busy}
          onCancel={() => select(null)}
          onSave={async (input) => {
            setBusy(true);
            setError(null);
            try {
              setSelected((await adminApi.createPoll(input)).id);
              load();
            } catch (e) {
              setError(errorText(e));
            } finally {
              setBusy(false);
            }
          }}
        />
      )}
      {typeof selected === "number" && (
        <PollView key={selected} id={selected} canEdit={canEdit} onChanged={load} onClose={() => select(null)} />
      )}
    </div>
  );
}

function PollView({
  id,
  canEdit,
  onChanged,
  onClose,
}: {
  id: number;
  canEdit: boolean;
  onChanged: () => void;
  onClose: () => void;
}) {
  const [poll, setPoll] = useState<PollDetail | null>(null);
  const [editing, setEditing] = useState(false);
  const [error, setError] = useState<string | null>(null);
  const [info, setInfo] = useState<string | null>(null);
  const [busy, setBusy] = useState(false);

  const load = useCallback(() => {
    adminApi.poll(id).then(setPoll, (e) => setError(errorText(e)));
  }, [id]);
  useEffect(() => {
    load();
    const timer = window.setInterval(load, RESULTS_REFRESH_MS);
    return () => window.clearInterval(timer);
  }, [load]);

  const run = async (action: () => Promise<unknown>, done: string) => {
    setBusy(true);
    setError(null);
    setInfo(null);
    try {
      await action();
      setInfo(done);
      load();
      onChanged();
      return true;
    } catch (e) {
      setError(errorText(e));
      return false;
    } finally {
      setBusy(false);
    }
  };

  if (!poll) {
    return <Notice error={error} />;
  }

  if (editing && canEdit) {
    return (
      <div className="space-y-4">
        <Notice error={error} />
        <PollEditor
          title={`Edit poll #${id}`}
          initial={toForm(poll)}
          locked={poll.votes > 0}
          busy={busy}
          onCancel={() => {
            setError(null);
            setEditing(false);
          }}
          onSave={async (input) => {
            if (await run(() => adminApi.updatePoll(id, input), "Poll saved.")) {
              setEditing(false);
            }
          }}
        />
      </div>
    );
  }

  const setStatus = (status: PollStatus, done: string) => void run(() => adminApi.setPollStatus(id, status), done);

  return (
    <Card>
      <CardHeader>
        <CardTitle className="flex items-center gap-2 text-base">
          #{poll.id} {poll.title} <StatusBadge status={poll.effectiveStatus} />
        </CardTitle>
      </CardHeader>
      <CardContent className="space-y-4">
        <Notice error={error} info={info} />
        {poll.description && <p className="whitespace-pre-wrap break-words text-sm">{poll.description}</p>}
        <p className="text-sm text-muted-foreground">
          {poll.votes} votes · created {formatDate(poll.createdAt)}
          {poll.openedAt && ` · opened ${formatDate(poll.openedAt)}`}
          {poll.closesAt && ` · closes ${formatDate(poll.closesAt)}`}
          {poll.closedAt && ` · closed ${formatDate(poll.closedAt)}`}
        </p>

        {poll.questions.map((q) => {
          const total = q.options.reduce((sum, o) => sum + o.votes, 0);
          return (
            <div key={q.id} className="space-y-1">
              <h3 className="text-sm font-medium">
                {q.position + 1}. {q.text} <span className="font-normal text-muted-foreground">({total} votes)</span>
              </h3>
              {q.options.map((o) => {
                const percent = total ? (o.votes * 100) / total : 0;
                return (
                  <div key={o.id} className="flex items-center gap-3 text-sm">
                    <span className="w-1/3 break-words">{o.text}</span>
                    <span className="h-2 flex-1 overflow-hidden rounded-full bg-muted">
                      <span className="block h-full bg-primary" style={{ width: `${percent}%` }} />
                    </span>
                    <span className="w-24 text-right tabular-nums">
                      {o.votes} ({percent.toFixed(1)}%)
                    </span>
                  </div>
                );
              })}
            </div>
          );
        })}

        {canEdit && poll.effectiveStatus === "open" && (
          <TestVote key={poll.questions.map((q) => q.id).join()} poll={poll} busy={busy} run={run} />
        )}

        {poll.recentVotes.length > 0 && (
          <details className="text-sm">
            <summary className="cursor-pointer font-medium">Latest voters</summary>
            <Table>
              <TableHeader>
                <TableRow>
                  <TableHead>Voter</TableHead>
                  <TableHead>World</TableHead>
                  <TableHead>Voted at</TableHead>
                </TableRow>
              </TableHeader>
              <TableBody>
                {poll.recentVotes.map((v) => (
                  <TableRow key={v.voterName}>
                    <TableCell>{v.voterName}</TableCell>
                    <TableCell>{v.world ?? "—"}</TableCell>
                    <TableCell>{formatDate(v.votedAt)}</TableCell>
                  </TableRow>
                ))}
              </TableBody>
            </Table>
          </details>
        )}

        <div className="flex flex-wrap gap-2">
          {canEdit && (
            <>
              {poll.status !== "open" && (
                <Button disabled={busy} onClick={() => setStatus("open", "Poll opened.")}>
                  Open
                </Button>
              )}
              {poll.status === "open" && (
                <Button disabled={busy} onClick={() => setStatus("closed", "Poll closed.")}>
                  Close poll
                </Button>
              )}
              {poll.status !== "draft" && poll.votes === 0 && (
                <Button variant="outline" disabled={busy} onClick={() => setStatus("draft", "Poll is a draft again.")}>
                  Back to draft
                </Button>
              )}
              <Button variant="outline" disabled={busy} onClick={() => setEditing(true)}>
                Edit
              </Button>
              {poll.votes > 0 && (
                <Button
                  variant="destructive"
                  disabled={busy}
                  onClick={() => {
                    if (window.confirm(`Remove every vote on poll "${poll.title}"?`)) {
                      void run(() => adminApi.clearPollVotes(id), "All votes removed.");
                    }
                  }}
                >
                  Clear all votes
                </Button>
              )}
              <Button
                variant="destructive"
                disabled={busy}
                onClick={async () => {
                  if (
                    window.confirm(`Delete poll "${poll.title}" and its ${poll.votes} votes?`) &&
                    (await run(() => adminApi.deletePoll(id), "Poll deleted."))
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

function TestVote({
  poll,
  busy,
  run,
}: {
  poll: PollDetail;
  busy: boolean;
  run: (action: () => Promise<unknown>, done: string) => Promise<boolean>;
}) {
  const [name, setName] = useState("");
  const [answers, setAnswers] = useState(() => poll.questions.map((q) => q.options[0]?.position ?? 0));

  return (
    <details className="text-sm">
      <summary className="cursor-pointer font-medium">Cast a test vote (same database function the game uses)</summary>
      <form
        className="mt-2 flex flex-wrap items-end gap-2"
        onSubmit={(e) => {
          e.preventDefault();
          void run(() => adminApi.testVote(poll.id, name, answers), "Vote recorded.");
        }}
      >
        <div className="w-48">
          <FieldRow label="Account name" htmlFor="p-voter">
            <Input id="p-voter" value={name} required onChange={(e) => setName(e.target.value)} />
          </FieldRow>
        </div>
        {poll.questions.map((q, qi) => (
          <div key={q.id} className="w-48">
            <FieldRow label={`Question ${qi + 1}`} htmlFor={`p-answer-${qi}`}>
              <NativeSelect
                id={`p-answer-${qi}`}
                value={answers[qi]}
                onChange={(e) => setAnswers(answers.map((a, i) => (i === qi ? Number(e.target.value) : a)))}
              >
                {q.options.map((o) => (
                  <option key={o.id} value={o.position}>
                    {o.text}
                  </option>
                ))}
              </NativeSelect>
            </FieldRow>
          </div>
        ))}
        <Button type="submit" variant="outline" disabled={busy}>
          Vote
        </Button>
      </form>
    </details>
  );
}

function PollEditor({
  title,
  initial,
  locked = false,
  busy,
  onSave,
  onCancel,
}: {
  title: string;
  initial: PollForm;
  locked?: boolean;
  busy: boolean;
  onSave: (input: PollInput) => Promise<void>;
  onCancel: () => void;
}) {
  const [form, setForm] = useState(initial);
  const set = (patch: Partial<PollForm>) => setForm({ ...form, ...patch });
  const setQuestion = (qi: number, patch: Partial<PollForm["questions"][number]>) =>
    set({ questions: form.questions.map((q, i) => (i === qi ? { ...q, ...patch } : q)) });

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
            void onSave(toInput(form));
          }}
        >
          <FieldRow label={`Title (${form.title.length}/${MAX_TITLE})`} htmlFor="p-title">
            <Input
              id="p-title"
              value={form.title}
              maxLength={MAX_TITLE}
              required
              onChange={(e) => set({ title: e.target.value })}
            />
          </FieldRow>
          <FieldRow label="Description" htmlFor="p-desc">
            <Textarea
              id="p-desc"
              rows={3}
              maxLength={MAX_DESCRIPTION}
              value={form.description}
              onChange={(e) => set({ description: e.target.value })}
            />
          </FieldRow>
          <div className="max-w-xs">
            <FieldRow label="Closes at (optional, local time)" htmlFor="p-closes">
              <Input
                id="p-closes"
                type="datetime-local"
                value={form.closesAt}
                onChange={(e) => set({ closesAt: e.target.value })}
              />
            </FieldRow>
          </div>
          {locked && <p className="text-sm text-muted-foreground">This poll has votes, so its questions and options are locked.</p>}
          {form.questions.map((q, qi) => (
            <fieldset key={qi} disabled={locked} className="space-y-2 rounded-md border border-border p-3">
              <legend className="px-1 text-sm font-medium">Question {qi + 1}</legend>
              <div className="flex gap-2">
                <Input
                  aria-label={`Question ${qi + 1}`}
                  placeholder="Question"
                  value={q.text}
                  maxLength={MAX_QUESTION}
                  required
                  onChange={(e) => setQuestion(qi, { text: e.target.value })}
                />
                {!locked && form.questions.length > 1 && (
                  <Button
                    type="button"
                    variant="outline"
                    onClick={() => set({ questions: form.questions.filter((_, i) => i !== qi) })}
                  >
                    Remove question
                  </Button>
                )}
              </div>
              {q.options.map((option, oi) => (
                <div key={oi} className="flex items-center gap-2 pl-4">
                  <span className="w-6 text-sm text-muted-foreground">{oi + 1}.</span>
                  <Input
                    aria-label={`Question ${qi + 1}, option ${oi + 1}`}
                    placeholder="Option"
                    value={option}
                    maxLength={MAX_OPTION}
                    required
                    onChange={(e) => setQuestion(qi, { options: q.options.map((x, i) => (i === oi ? e.target.value : x)) })}
                  />
                  {!locked && q.options.length > 2 && (
                    <Button
                      type="button"
                      variant="ghost"
                      size="sm"
                      aria-label={`Remove option ${oi + 1}`}
                      onClick={() => setQuestion(qi, { options: q.options.filter((_, i) => i !== oi) })}
                    >
                      ×
                    </Button>
                  )}
                </div>
              ))}
              {!locked && q.options.length < MAX_OPTIONS && (
                <Button type="button" variant="outline" size="sm" onClick={() => setQuestion(qi, { options: [...q.options, ""] })}>
                  Add option
                </Button>
              )}
            </fieldset>
          ))}
          {!locked && form.questions.length < MAX_QUESTIONS && (
            <Button type="button" variant="outline" onClick={() => set({ questions: [...form.questions, emptyQuestion()] })}>
              Add question
            </Button>
          )}
          <p className="text-sm text-muted-foreground">
            The booth supports {MAX_QUESTIONS} questions with up to {MAX_OPTIONS} options each.
          </p>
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
