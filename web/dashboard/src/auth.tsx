import { createContext, useContext, useEffect, useState, type ReactNode } from "react";
import {
  api,
  setToken,
  getToken,
  getServer,
  setServer,
  listServers,
  getSignedServerList,
  refreshServerList,
  subscribeServers,
  type ServerEntry,
  type ServerId,
} from "./api.ts";

interface AuthValue {
  authed: boolean;
  server: ServerId;
  /** Servers from the owner-signed list only — there is no add/remove. */
  servers: ServerEntry[];
  serverListVersion: number;
  switchServer: (next: ServerId) => void;
  signIn: (email: string, password: string, signup: boolean) => Promise<void>;
  signOut: () => void;
}

const Ctx = createContext<AuthValue | null>(null);

export function AuthProvider({ children }: { children: ReactNode }) {
  const [authed, setAuthed] = useState(() => !!getToken());
  const [server, setServerState] = useState<ServerId>(() => getServer());
  const [servers, setServers] = useState<ServerEntry[]>(() => listServers());
  const [serverListVersion, setServerListVersion] = useState(() => getSignedServerList().version);

  // On load, ask the known servers for a newer owner-signed list. The bundled/cached
  // list renders immediately; a verified newer list swaps in when it arrives (and
  // falls the selection back to main if the selected server was removed).
  useEffect(() => {
    const sync = () => {
      setServers(listServers());
      setServerListVersion(getSignedServerList().version);
      setServerState(getServer());
      // Each server has its own account/token; show login if this one has none saved.
      setAuthed(!!getToken());
    };
    const unsubscribe = subscribeServers(sync);
    void refreshServerList();
    return unsubscribe;
  }, []);

  function switchServer(next: ServerId) {
    setServer(next);
    setServerState(getServer());
    setAuthed(!!getToken());
  }

  async function signIn(email: string, password: string, signup: boolean) {
    const result = signup ? await api.signup(email, password) : await api.login(email, password);
    setToken(result.token);
    setAuthed(true);
  }

  function signOut() {
    // Signing out clears only the login token. The saved copy in this browser is
    // kept, so the loaded chats are still here after signing back in — the copy is
    // only read after a fresh sign-in, so the password still protects it on a
    // shared computer. To erase this browser's saved copy, use Device → Local
    // cache → "Clear local cache".
    setToken(null);
    setAuthed(false);
  }

  return (
    <Ctx.Provider
      value={{ authed, server, servers, serverListVersion, switchServer, signIn, signOut }}
    >
      {children}
    </Ctx.Provider>
  );
}

export function useAuth(): AuthValue {
  const value = useContext(Ctx);
  if (!value) throw new Error("useAuth must be used within AuthProvider");
  return value;
}
