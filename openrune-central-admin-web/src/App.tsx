import { useCallback, useEffect, useState } from "react";
import { AdminShell } from "./admin/AdminShell";
import { LoginScreen, SetupScreen } from "./auth/AuthScreens";
import { adminApi, ApiError, errorText, setUnauthorizedHandler, type Me } from "./adminApi";

type State = { kind: "loading" } | { kind: "setup" } | { kind: "login" } | { kind: "in"; me: Me } | { kind: "error"; message: string };

export function App() {
  const [state, setState] = useState<State>({ kind: "loading" });

  const load = useCallback(async () => {
    try {
      const { needsOwner } = await adminApi.setupStatus();
      if (needsOwner) {
        setState({ kind: "setup" });
        return;
      }
      setState({ kind: "in", me: await adminApi.me() });
    } catch (e) {
      if (e instanceof ApiError && e.status === 401) {
        setState({ kind: "login" });
      } else {
        setState({ kind: "error", message: `Central is niet bereikbaar: ${errorText(e)}` });
      }
    }
  }, []);

  useEffect(() => {
    setUnauthorizedHandler(() => setState({ kind: "login" }));
    void load();
  }, [load]);

  const logout = async () => {
    try {
      await adminApi.logout();
    } finally {
      setState({ kind: "login" });
    }
  };

  return (
    <div className="mx-auto min-h-screen max-w-[1400px] p-6 md:p-8">
      {state.kind === "loading" && <p className="text-muted-foreground">Laden…</p>}
      {state.kind === "setup" && <SetupScreen onDone={(me) => setState({ kind: "in", me })} />}
      {state.kind === "login" && <LoginScreen onDone={(me) => setState({ kind: "in", me })} />}
      {state.kind === "in" && <AdminShell me={state.me} onLogout={logout} />}
      {state.kind === "error" && <p className="text-destructive">{state.message}</p>}
    </div>
  );
}
