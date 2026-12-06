import type { ServerId } from "../api.ts";
import { useAuth } from "../auth.tsx";

/**
 * Server selector, populated only from the owner-signed server list. There is no
 * add/remove: the list changes only when the owner publishes a newer signed list.
 * Each server keeps its own login and cache.
 */
export function ServerSelect() {
  const { server, servers, switchServer } = useAuth();

  return (
    <div className="server-select-wrap">
      <label className="server-select">
        <span>Server</span>
        <select
          aria-label="Server"
          data-testid="server-select"
          value={server}
          onChange={(e) => switchServer(e.target.value as ServerId)}
        >
          {servers.map((s) => (
            <option key={s.id} value={s.id}>
              {s.label}
            </option>
          ))}
        </select>
      </label>
    </div>
  );
}
