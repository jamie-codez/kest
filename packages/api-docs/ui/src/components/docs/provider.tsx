"use client";
import { createContext, useCallback, useContext, useEffect, useMemo, useState, type ReactNode } from "react";
import { readConfig, type ApiSpec, type KestConfig, type Operation, type SchemaDoc, type ThemeMode, type Tag } from "@/lib/spec";
import { initialForm, type Form, type Lang, type SendResult } from "@/lib/request";
import { bodyText } from "@/lib/examples";

type Load = { status: "loading" } | { status: "error"; error: string } | { status: "ready" };
type Resolved = "light" | "dark";

export type Docs = {
  config: KestConfig;
  load: Load;
  spec: ApiSpec | null;
  ops: Operation[];
  opById: Record<string, Operation>;
  schemas: Record<string, SchemaDoc>;
  tags: Tag[];
  /** The bearer token, kept in this browser only. */
  token: string;
  server: string;
  saveAuth: (token: string, server: string) => void;
  form: (op: Operation) => Form;
  /** The code language the reader last chose for request samples. */
  lang: Lang;
  setLang: (l: Lang) => void;
  setForm: (opId: string, next: Form) => void;
  result: (opId: string) => SendResult | undefined;
  setResult: (opId: string, r: SendResult) => void;
  /** The preference the reader chose (or the server's default). */
  mode: ThemeMode;
  resolved: Resolved;
  setMode: (m: ThemeMode) => void;
  searchOpen: boolean;
  setSearchOpen: (open: boolean) => void;
  authOpen: boolean;
  setAuthOpen: (open: boolean) => void;
  mobileNavOpen: boolean;
  setMobileNavOpen: (open: boolean) => void;
};

const Ctx = createContext<Docs | null>(null);

const KEY = { token: "kest.docs.token", server: "kest.docs.server", theme: "kest.docs.theme", lang: "kest.docs.lang" };

function read(key: string): string | null {
  try {
    return window.localStorage.getItem(key);
  } catch {
    return null;
  }
}
function write(key: string, value: string) {
  try {
    window.localStorage.setItem(key, value);
  } catch {
    /* private mode: the setting lasts for this visit only */
  }
}

function systemDark(): boolean {
  return window.matchMedia("(prefers-color-scheme: dark)").matches;
}

export function DocsProvider({ children }: { children: ReactNode }) {
  const [config] = useState<KestConfig>(() => readConfig());
  const [load, setLoad] = useState<Load>({ status: "loading" });
  const [spec, setSpec] = useState<ApiSpec | null>(null);
  const [token, setToken] = useState("");
  const [server, setServer] = useState("");
  const [mode, setModeState] = useState<ThemeMode>(config.mode);
  const [resolved, setResolved] = useState<Resolved>("light");
  const [lang, setLangState] = useState<Lang>("curl");
  const [forms, setForms] = useState<Record<string, Form>>({});
  const [results, setResults] = useState<Record<string, SendResult>>({});
  const [searchOpen, setSearchOpen] = useState(false);
  const [authOpen, setAuthOpen] = useState(false);
  const [mobileNavOpen, setMobileNavOpen] = useState(false);

  // Saved settings, read after the first render so server and client markup match.
  useEffect(() => {
    setToken(read(KEY.token) ?? "");
    setServer(read(KEY.server) || window.location.origin);
    const saved = read(KEY.theme);
    if (saved === "light" || saved === "dark" || saved === "system") setModeState(saved);
    const savedLang = read(KEY.lang);
    if (savedLang === "curl" || savedLang === "js" || savedLang === "py") setLangState(savedLang);
  }, []);

  // The colour scheme: "system" follows the operating system and updates when it changes.
  useEffect(() => {
    const apply = () => {
      const dark = mode === "dark" || (mode === "system" && systemDark());
      document.documentElement.classList.toggle("dark", dark);
      setResolved(dark ? "dark" : "light");
    };
    apply();
    if (mode !== "system") return;
    const query = window.matchMedia("(prefers-color-scheme: dark)");
    query.addEventListener("change", apply);
    return () => query.removeEventListener("change", apply);
  }, [mode]);

  useEffect(() => {
    let cancelled = false;
    fetch(`${config.base}/spec.json`)
      .then((r) => {
        if (!r.ok) throw new Error(`HTTP ${r.status}`);
        return r.json() as Promise<ApiSpec>;
      })
      .then((s) => {
        if (cancelled) return;
        s.tags.forEach((t) => t.operations.forEach((o) => (o.tag = t.name)));
        setSpec(s);
        setLoad({ status: "ready" });
      })
      .catch((e: unknown) => {
        if (!cancelled) setLoad({ status: "error", error: e instanceof Error ? e.message : String(e) });
      });
    return () => {
      cancelled = true;
    };
  }, [config.base]);

  // Shortcuts: Ctrl/⌘ K and "/" open search.
  useEffect(() => {
    const onKey = (e: KeyboardEvent) => {
      const target = e.target as HTMLElement | null;
      const typing = target?.matches?.("input, textarea, select, [contenteditable='true']");
      if ((e.metaKey || e.ctrlKey) && e.key.toLowerCase() === "k") {
        e.preventDefault();
        setSearchOpen(true);
      } else if (e.key === "/" && !typing && !e.metaKey && !e.ctrlKey) {
        e.preventDefault();
        setSearchOpen(true);
      }
    };
    window.addEventListener("keydown", onKey);
    return () => window.removeEventListener("keydown", onKey);
  }, []);

  const setMode = useCallback((m: ThemeMode) => {
    setModeState(m);
    write(KEY.theme, m);
  }, []);

  const saveAuth = useCallback((t: string, s: string) => {
    const nextServer = s.trim() || window.location.origin;
    setToken(t.trim());
    setServer(nextServer);
    write(KEY.token, t.trim());
    write(KEY.server, nextServer);
  }, []);

  const setForm = useCallback((opId: string, next: Form) => setForms((f) => ({ ...f, [opId]: next })), []);
  const setResult = useCallback((opId: string, r: SendResult) => setResults((x) => ({ ...x, [opId]: r })), []);

  const ops = useMemo(() => (spec ? spec.tags.flatMap((t) => t.operations) : []), [spec]);
  const opById = useMemo(() => Object.fromEntries(ops.map((o) => [o.id, o])), [ops]);
  const schemas = useMemo(() => spec?.schemas ?? {}, [spec]);

  // The code language is the reader's preference, so a new endpoint opens in the language they used last.
  const setLang = useCallback((l: Lang) => {
    setLangState(l);
    write(KEY.lang, l);
  }, []);

  const form = useCallback(
    (op: Operation) => forms[op.id] ?? { ...initialForm(op, schemas, bodyText(op, schemas)), lang },
    [forms, schemas, lang],
  );

  const value: Docs = {
    config,
    load,
    spec,
    ops,
    opById,
    schemas,
    tags: spec?.tags ?? [],
    token,
    server,
    saveAuth,
    form,
    setForm,
    lang,
    setLang,
    result: (id) => results[id],
    setResult,
    mode,
    resolved,
    setMode,
    searchOpen,
    setSearchOpen,
    authOpen,
    setAuthOpen,
    mobileNavOpen,
    setMobileNavOpen,
  };

  return <Ctx.Provider value={value}>{children}</Ctx.Provider>;
}

export function useDocs(): Docs {
  const v = useContext(Ctx);
  if (!v) throw new Error("useDocs must be used inside DocsProvider");
  return v;
}
