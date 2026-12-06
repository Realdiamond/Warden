import { Fragment, useCallback, useEffect, useMemo, useState, type ReactNode } from "react";
import { Eye, Plus, X, Phone } from "lucide-react";
import { api, ApiError, type WatchGroup, type WatchTerm } from "../api";
import { appName, avatarHue, dayLabel, initial, shortTime, pluralize } from "../lib/format";

/** Wrap every case-insensitive occurrence of `term` (incl. inside a word) in <mark>. */
function highlight(text: string | undefined, term: string): ReactNode {
  if (!text) return text ?? "";
  const t = term.trim().toLowerCase();
  if (!t) return text;
  const lower = text.toLowerCase();
  const out: ReactNode[] = [];
  let i = 0;
  let idx = lower.indexOf(t, i);
  let k = 0;
  while (idx !== -1) {
    if (idx > i) out.push(text.slice(i, idx));
    out.push(<mark key={k++}>{text.slice(idx, idx + t.length)}</mark>);
    i = idx + t.length;
    idx = lower.indexOf(t, i);
  }
  if (i < text.length) out.push(text.slice(i));
  return out;
}

/** A term made only of digits/phone punctuation is shown as a "number" chip. */
function termKind(term: string): "number" | "text" {
  return /^[\d\s()+\-.]+$/.test(term) && /\d/.test(term) ? "number" : "text";
}

/** Keep only matches on the chosen day ("all" = every day), dropping groups left empty. */
function filterByDay(groups: WatchGroup[], day: string): WatchGroup[] {
  if (day === "all") return groups;
  const out: WatchGroup[] = [];
  for (const g of groups) {
    const matches = g.matches.filter((m) => new Date(m.capturedAt).toDateString() === day);
    if (matches.length) out.push({ ...g, matches, count: matches.length });
  }
  return out;
}

export function Watchlist({
  deviceId,
  allMatches,
  onTermsChanged,
  onJump,
}: {
  deviceId: string;
  // All-terms matches, loaded once by the parent (shared with the nav badge). null while loading.
  allMatches: { groups: WatchGroup[]; total: number } | null;
  // Called after a term is added or removed, so the parent re-loads the all-terms set + badge.
  onTermsChanged: () => void;
  // Jump to where a match came from (chat thread, Alerts or Calls tab, on that match's day).
  onJump?: (t: { kind: string; app?: string; title: string; source?: string; capturedAt: string }) => void;
}) {
  const [terms, setTerms] = useState<WatchTerm[]>([]);
  // null = the "All" view (every term, from the shared allMatches prop); otherwise a single term.
  const [selected, setSelected] = useState<string | null>(null);
  const [input, setInput] = useState("");
  const [adding, setAdding] = useState(false);
  const [termGroups, setTermGroups] = useState<WatchGroup[] | null>(null);
  const [loading, setLoading] = useState(false);
  const [error, setError] = useState<string | null>(null);
  // Day filter — defaults to today, so you land on today's matches, but every past day stays
  // browsable (nothing is ever reset).
  const [day, setDay] = useState<string>(() => new Date().toDateString());

  const loadTerms = useCallback(async () => {
    try {
      const { terms } = await api.listWatchTerms(deviceId);
      setTerms(terms);
    } catch (e) {
      setError(e instanceof ApiError ? e.code : "load_failed");
    }
  }, [deviceId]);

  useEffect(() => {
    loadTerms();
  }, [loadTerms]);

  // Single-term view filters the shared all-terms matches locally — no extra database scan.
  useEffect(() => {
    if (selected === null || !allMatches) {
      setTermGroups(null);
      setLoading(selected !== null && !allMatches);
      return;
    }
    setLoading(false);
    setTermGroups(
      allMatches.groups
        .map((g) => ({ ...g, matches: g.matches.filter((m) => m.term === selected) }))
        .filter((g) => g.matches.length > 0)
        .map((g) => ({ ...g, count: g.matches.length })),
    );
  }, [selected, allMatches]);

  async function addTerm(e: React.FormEvent) {
    e.preventDefault();
    const term = input.trim();
    if (!term || adding) return;
    setAdding(true);
    try {
      await api.addWatchTerm(deviceId, term);
      setInput("");
      await loadTerms();
      onTermsChanged();
      setSelected(term);
    } catch (err) {
      setError(err instanceof ApiError ? err.code : "add_failed");
    } finally {
      setAdding(false);
    }
  }

  async function removeTerm(t: WatchTerm) {
    await api.deleteWatchTerm(deviceId, t.id).catch(() => undefined);
    if (selected === t.term) setSelected(null);
    await loadTerms();
    onTermsChanged();
  }

  // The groups currently in view: the shared all-terms set, or the selected term's set.
  const sourceGroups = selected === null ? allMatches?.groups ?? null : termGroups;
  const busy = selected === null ? allMatches === null : loading;

  // Every day that has at least one match, newest first, always including today — so the Day
  // selector offers today even before anything has matched today.
  const dayOptions = useMemo(() => {
    const set = new Set<string>();
    set.add(new Date().toDateString());
    for (const g of sourceGroups ?? []) for (const m of g.matches) set.add(new Date(m.capturedAt).toDateString());
    return Array.from(set).sort((a, b) => new Date(b).getTime() - new Date(a).getTime());
  }, [sourceGroups]);

  const groups = useMemo(() => (sourceGroups ? filterByDay(sourceGroups, day) : null), [sourceGroups, day]);
  const total = useMemo(() => (groups ? groups.reduce((n, g) => n + g.count, 0) : 0), [groups]);

  return (
    <section className="panel" data-testid="watchlist">
      <div className="panel-head">
        <Eye size={18} />
        <h2>Watchlist</h2>
        {terms.length > 0 && <span className="panel-head-meta">{pluralize(terms.length, "term")}</span>}
      </div>

      <p className="muted" style={{ marginBottom: "0.9rem" }}>
        Add a name, number or keyword. Anything matching it — in chats or calls — is collected here,
        organised per chat. Nothing is sent as an alert; it just waits for you.
      </p>

      <form className="wl-add" onSubmit={addTerm}>
        <div className="search-box wl-input">
          <Plus size={16} />
          <input
            type="text"
            aria-label="Add watch term"
            placeholder="Add a name, number or keyword…"
            value={input}
            onChange={(e) => setInput(e.target.value)}
          />
        </div>
        <button className="primary" type="submit" disabled={!input.trim() || adding}>
          {adding ? "Adding…" : "Add"}
        </button>
      </form>

      {terms.length > 0 && (
        <div className="wl-chips" role="group" aria-label="Watch terms">
          <button
            className={`wl-chip all ${selected === null ? "active" : ""}`}
            onClick={() => setSelected(null)}
          >
            <span className="wl-chip-label">All</span>
          </button>
          {terms.map((t) => (
            <span
              key={t.id}
              className={`wl-chip ${selected === t.term ? "active" : ""} ${termKind(t.term)}`}
            >
              <button className="wl-chip-label" onClick={() => setSelected(t.term)}>
                {t.term}
              </button>
              <button className="wl-chip-x" aria-label={`Remove ${t.term}`} onClick={() => removeTerm(t)}>
                <X size={13} />
              </button>
            </span>
          ))}
        </div>
      )}

      {error && <p className="error">{error}</p>}

      {terms.length === 0 ? (
        <p className="panel-empty">
          No watch terms yet. Add a name, a number or a keyword above to start collecting matches.
        </p>
      ) : (
        <>
          <div className="wl-toolbar">
            <label className="day-select">
              <span className="day-select-label">Day</span>
              <select value={day} onChange={(e) => setDay(e.target.value)} aria-label="Filter by day">
                <option value="all">All days</option>
                {dayOptions.map((d) => (
                  <option key={d} value={d}>
                    {dayLabel(d)}
                  </option>
                ))}
              </select>
            </label>
            {!busy && groups && (
              <span className="wl-summary-inline" data-testid="wl-count">
                {selected === null ? "All terms" : <strong>“{selected}”</strong>} —{" "}
                <strong>{pluralize(total, "match", "matches")}</strong>
                {day !== "all" ? ` ${dayLabel(day).toLowerCase()}` : ""}
              </span>
            )}
          </div>

          {busy ? (
            <div className="wl-results">
              <div className="skel skel-line" style={{ width: "40%" }} />
              <div className="skel skel-block" />
            </div>
          ) : !groups || groups.length === 0 ? (
            <p className="panel-empty">
              {day === "all"
                ? "Nothing has matched yet."
                : `Nothing matched ${dayLabel(day).toLowerCase()}. Try another day.`}
            </p>
          ) : (
            <div className="wl-results" data-testid="wl-results">
              {groups.map((g) => (
                <div key={g.key} className="wl-group">
                  <div className="wl-ghead">
                    {g.kind === "call" ? (
                      <span className="wl-badge call">
                        <Phone size={15} />
                      </span>
                    ) : (
                      <span className="wl-badge" style={{ background: `hsl(${avatarHue(g.title)} 48% 40%)` }}>
                        {initial(g.title)}
                      </span>
                    )}
                    <div className="wl-gmeta">
                      <div className="wl-gname">{g.title}</div>
                      <div className="wl-gapp">{g.kind === "call" ? "Calls" : appName(g.app)}</div>
                    </div>
                    <span className="wl-gcount">{pluralize(g.count, "match", "matches")}</span>
                  </div>

                  <div className="wl-items">
                    {g.matches.map((m, i) => {
                      const prev = g.matches[i - 1];
                      const showDay =
                        day === "all" &&
                        (!prev || new Date(prev.capturedAt).toDateString() !== new Date(m.capturedAt).toDateString());
                      // In the All view, highlight by the term this row actually matched.
                      const hl = selected ?? m.term ?? "";
                      // Where this match came from, shown as a small badge and used as the jump hint.
                      const srcLabel = m.kind === "call" ? "Call" : m.source === "notification" ? "Alert" : "Chat";
                      const doJump = onJump
                        ? () =>
                            onJump({
                              kind: m.kind,
                              app: m.app ?? g.app,
                              title: g.title,
                              source: m.source,
                              capturedAt: m.capturedAt,
                            })
                        : undefined;
                      const jumpProps = doJump
                        ? {
                            role: "button" as const,
                            tabIndex: 0,
                            title: `Open in ${srcLabel === "Call" ? "Calls" : srcLabel === "Alert" ? "Alerts" : "this chat"}`,
                            onClick: doJump,
                            onKeyDown: (e: React.KeyboardEvent) => {
                              if (e.key === "Enter" || e.key === " ") {
                                e.preventDefault();
                                doJump();
                              }
                            },
                          }
                        : {};
                      return (
                        <Fragment key={m.id}>
                          {showDay && <div className="wl-day">{dayLabel(m.capturedAt)}</div>}
                          {m.kind === "call" ? (
                            <div className={`wl-call${doJump ? " wl-clickable" : ""}`} {...jumpProps}>
                              <span className="wl-src-tag wl-src-call">{srcLabel}</span>
                              <span className="wl-call-main">
                                {highlight(m.name ?? m.number ?? "Unknown", hl)}
                                {m.number && m.name ? <span className="wl-call-num"> · {highlight(m.number, hl)}</span> : null}
                              </span>
                              <span className={`call-dir call-${m.direction ?? "in"}`}>{m.direction ?? "call"}</span>
                              <span className="wl-time">{shortTime(m.capturedAt)}</span>
                            </div>
                          ) : (
                            <div
                              className={`wl-msg-row ${m.direction === "out" ? "out" : "in"}${doJump ? " wl-clickable" : ""}`}
                              {...jumpProps}
                            >
                              <div className={`wl-bubble ${m.direction === "out" ? "out" : "in"}`}>
                                <span className={`wl-src-tag ${m.source === "notification" ? "wl-src-alert" : "wl-src-chat"}`}>{srcLabel}</span>
                                {selected === null && m.term ? <span className="wl-term-tag">{m.term}</span> : null}
                                <span className="wl-text">{highlight(m.text, hl)}</span>
                                <span className="wl-time">{shortTime(m.capturedAt)}</span>
                              </div>
                            </div>
                          )}
                        </Fragment>
                      );
                    })}
                  </div>
                </div>
              ))}
            </div>
          )}
        </>
      )}
    </section>
  );
}
