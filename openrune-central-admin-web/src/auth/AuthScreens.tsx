import { useState, type FormEvent } from "react";
import { adminApi, errorText, type Me } from "@/adminApi";
import { Button } from "@/components/ui/button";
import { Card, CardContent, CardDescription, CardFooter, CardHeader, CardTitle } from "@/components/ui/card";
import { Input } from "@/components/ui/input";
import { Label } from "@/components/ui/label";

function Field({ id, label, ...props }: { id: string; label: string } & React.InputHTMLAttributes<HTMLInputElement>) {
  return (
    <div className="space-y-2">
      <Label htmlFor={id}>{label}</Label>
      <Input id={id} {...props} />
    </div>
  );
}

export function SetupScreen({ onDone }: { onDone: (me: Me) => void }) {
  const [code, setCode] = useState("");
  const [username, setUsername] = useState("");
  const [password, setPassword] = useState("");
  const [repeat, setRepeat] = useState("");
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState<string | null>(null);

  const submit = async (e: FormEvent) => {
    e.preventDefault();
    if (password !== repeat) {
      setError("De wachtwoorden zijn niet gelijk.");
      return;
    }
    setBusy(true);
    setError(null);
    try {
      onDone(await adminApi.setup(code, username, password));
    } catch (err) {
      setError(errorText(err));
    } finally {
      setBusy(false);
    }
  };

  return (
    <form onSubmit={submit} className="mx-auto mt-16 max-w-md">
      <Card>
        <CardHeader>
          <CardTitle>Eigenaar aanmaken</CardTitle>
          <CardDescription>
            Er is nog geen eigenaar. De setup-code staat in de log van Central ("Admin setup code"). Gebruik je
            bestaande game-account met het juiste wachtwoord, of kies een nieuwe naam.
          </CardDescription>
        </CardHeader>
        <CardContent className="space-y-4">
          <Field id="setup-code" label="Setup-code" value={code} onChange={(e) => setCode(e.target.value)} autoComplete="off" />
          <Field id="setup-name" label="Accountnaam" value={username} onChange={(e) => setUsername(e.target.value)} autoComplete="username" />
          <Field id="setup-pass" label="Wachtwoord" type="password" value={password} onChange={(e) => setPassword(e.target.value)} autoComplete="new-password" />
          <Field id="setup-pass2" label="Wachtwoord herhalen" type="password" value={repeat} onChange={(e) => setRepeat(e.target.value)} autoComplete="new-password" />
          {error && <p className="text-sm text-destructive">{error}</p>}
        </CardContent>
        <CardFooter>
          <Button type="submit" disabled={busy || !code || !username || !password}>
            {busy ? "Bezig…" : "Eigenaar aanmaken"}
          </Button>
        </CardFooter>
      </Card>
    </form>
  );
}

export function LoginScreen({ onDone }: { onDone: (me: Me) => void }) {
  const [username, setUsername] = useState("");
  const [password, setPassword] = useState("");
  const [busy, setBusy] = useState(false);
  const [error, setError] = useState<string | null>(null);

  const submit = async (e: FormEvent) => {
    e.preventDefault();
    setBusy(true);
    setError(null);
    try {
      onDone(await adminApi.login(username, password));
    } catch (err) {
      setError(errorText(err));
    } finally {
      setBusy(false);
    }
  };

  return (
    <form onSubmit={submit} className="mx-auto mt-16 max-w-md">
      <Card>
        <CardHeader>
          <CardTitle>Inloggen</CardTitle>
          <CardDescription>Log in met je game-account. Alleen moderators en hoger hebben toegang.</CardDescription>
        </CardHeader>
        <CardContent className="space-y-4">
          <Field id="login-name" label="Accountnaam" value={username} onChange={(e) => setUsername(e.target.value)} autoComplete="username" />
          <Field id="login-pass" label="Wachtwoord" type="password" value={password} onChange={(e) => setPassword(e.target.value)} autoComplete="current-password" />
          {error && <p className="text-sm text-destructive">{error}</p>}
        </CardContent>
        <CardFooter>
          <Button type="submit" disabled={busy || !username || !password}>
            {busy ? "Bezig…" : "Inloggen"}
          </Button>
        </CardFooter>
      </Card>
    </form>
  );
}
