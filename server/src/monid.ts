/**
 * Monid client: discover → inspect → run (sync 200 or async 202 + polling), with a cost cap on every
 * run, a per-question budget, and a one-hour cache. Every call is reported to the car as a trace.
 */
import { config } from "./config.js";
import type { Emit } from "./types.js";

export interface DiscoverResult {
  provider: string;
  endpoint: string;
  description?: string;
  price?: number;
  /** Median run time Monid reports for this tool, in ms. */
  p50Ms?: number;
  [k: string]: unknown;
}

export interface Inspected {
  provider: string;
  endpoint: string;
  /** Input sections as Monid describes them, e.g. { body: schema } or { queryParams: schema }. */
  input: Record<string, JsonSchema>;
  price?: number;
}

export interface JsonSchema {
  type?: string | string[];
  properties?: Record<string, JsonSchema>;
  required?: string[];
  items?: JsonSchema;
  default?: unknown;
  enum?: unknown[];
  description?: string;
  title?: string;
  [k: string]: unknown;
}

export interface RunResult {
  output: unknown;
  costUsd?: number;
  runId?: string;
}

export class MonidError extends Error {
  constructor(public code: string, message: string, public status?: number) {
    super(message);
  }
}

/** One question's Monid spend. Stops before a call that could exceed the budget. */
export class Budget {
  spent = 0;
  constructor(public readonly limit: number) {}
  canSpend(max: number) {
    return this.spent + max <= this.limit + 1e-9;
  }
}

const cache = new Map<string, { at: number; value: unknown }>();
function cached<T>(key: string): T | undefined {
  const hit = cache.get(key);
  if (hit && Date.now() - hit.at < config.monid.cacheTtlMs) return hit.value as T;
  if (hit) cache.delete(key);
  return undefined;
}
/** Drops a cached run, so a result found to be wrong isn't served again. */
export function forgetRun(provider: string, endpoint: string, input: unknown) {
  cache.delete(`run:${provider}:${endpoint}:${JSON.stringify(input)}`);
}

function store(key: string, value: unknown) {
  cache.set(key, { at: Date.now(), value });
  if (cache.size > 500) cache.delete(cache.keys().next().value as string);
}

async function call(method: "GET" | "POST", path: string, body?: unknown, timeoutMs = 30_000): Promise<{ status: number; json: any }> {
  if (!config.monid.apiKey) throw new MonidError("NO_KEY", "MONID_API_KEY is not set");
  let res: Response;
  try {
    res = await fetch(config.monid.baseURL + path, {
      method,
      headers: { Authorization: `Bearer ${config.monid.apiKey}`, "Content-Type": "application/json" },
      body: body === undefined ? undefined : JSON.stringify(body),
      signal: AbortSignal.timeout(timeoutMs),
    });
  } catch (e) {
    const err = e as Error;
    if (err.name === "TimeoutError" || err.name === "AbortError") throw new MonidError("TIMEOUT", `Monid didn't answer within ${Math.round(timeoutMs / 1000)} s`);
    throw new MonidError("NETWORK", `Can't reach Monid: ${(err as any).cause?.code ?? err.message}`);
  }
  const text = await res.text();
  let json: any = null;
  try {
    json = text ? JSON.parse(text) : null;
  } catch {
    json = { raw: text.slice(0, 500) };
  }
  if (res.status >= 400) {
    const code = json?.errorCode ?? json?.code ?? HTTP_CODES[res.status] ?? `HTTP_${res.status}`;
    const message = json?.message ?? json?.error ?? `Monid answered ${res.status}`;
    throw new MonidError(String(code), String(message), res.status);
  }
  return { status: res.status, json };
}

const HTTP_CODES: Record<number, string> = {
  400: "BAD_REQUEST",
  401: "UNAUTHORIZED",
  402: "INSUFFICIENT_BALANCE",
  403: "FORBIDDEN",
  404: "NOT_FOUND",
  408: "TIMEOUT",
  429: "RATE_LIMITED",
  500: "MONID_ERROR",
};

function list(json: any): any[] {
  if (Array.isArray(json)) return json;
  for (const k of ["results", "endpoints", "tools", "data", "items"]) if (Array.isArray(json?.[k])) return json[k];
  return [];
}

export function priceOf(x: any): number | undefined {
  const candidates = [
    x?.price?.amount?.value, x?.price?.value, x?.price,
    x?.pricing?.amount?.value, x?.pricing?.price, x?.cost?.value, x?.cost,
  ];
  for (const c of candidates) {
    const n = typeof c === "string" ? Number(c.replace(/[^0-9.]/g, "")) : c;
    if (typeof n === "number" && Number.isFinite(n)) return n;
  }
  return undefined;
}

export async function discover(query: string, emit: Emit, limit = 8): Promise<DiscoverResult[]> {
  const key = `discover:${query}:${limit}`;
  const hit = cached<DiscoverResult[]>(key);
  if (hit) {
    emit({ type: "trace", step: "monid.discover", detail: `Discover "${query}" · ${hit.length} tools (cached)` });
    return hit;
  }
  const { json } = await call("POST", "/v1/discover", { query, limit });
  const results = list(json)
    .map((r: any) => ({
      ...r,
      provider: String(r.provider ?? r.providerSlug ?? ""),
      endpoint: String(r.endpoint ?? r.path ?? ""),
      price: priceOf(r),
      p50Ms: typeof r.metrics?.runTimeMs?.p50 === "number" ? r.metrics.runTimeMs.p50 : undefined,
    }))
    .filter((r: DiscoverResult) => r.provider && r.endpoint);
  store(key, results);
  emit({ type: "trace", step: "monid.discover", detail: `Discover "${query}" · ${results.length} tools found` });
  return results;
}

export async function inspect(provider: string, endpoint: string, emit: Emit): Promise<Inspected> {
  const key = `inspect:${provider}:${endpoint}`;
  const hit = cached<Inspected>(key);
  if (hit) return hit;
  const { json } = await call("POST", "/v1/inspect", { provider, endpoint });
  const input: Record<string, JsonSchema> =
    json?.input && typeof json.input === "object" ? json.input : { body: json?.inputSchema ?? json?.input_schema ?? {} };
  const result: Inspected = { provider, endpoint, input, price: priceOf(json) };
  store(key, result);
  const count = Object.values(input).reduce((n, sch) => n + Object.keys(sch?.properties ?? {}).length, 0);
  emit({
    type: "trace",
    step: "monid.inspect",
    detail: `Inspect ${provider}${endpoint} · ${count} inputs in ${Object.keys(input).join(" + ")}` +
      (result.price !== undefined ? ` · listed at $${result.price}` : ""),
  });
  return result;
}

/** Runs in flight, by cache key: a second identical search waits for the first instead of paying again. */
const inflight = new Map<string, Promise<RunResult>>();

export async function run(provider: string, endpoint: string, input: unknown, budget: Budget, emit: Emit, listedPrice?: number): Promise<RunResult> {
  const key = `run:${provider}:${endpoint}:${JSON.stringify(input)}`;
  const hit = cached<RunResult>(key);
  if (hit) {
    emit({ type: "trace", step: "monid.run", detail: `Run ${provider}${endpoint} · cached result, no new cost`, costUsd: 0 });
    return { ...hit, costUsd: 0 };
  }
  const running = inflight.get(key);
  if (running) {
    emit({ type: "trace", step: "monid.run", detail: `Run ${provider}${endpoint} · joined the same search already running (prefetch), no new cost`, costUsd: 0 });
    const r = await running;
    return { ...r, costUsd: 0 };
  }
  // Refuse before calling Monid when the tool's listed price is already over what's left of the budget.
  // (Cached and shared results above cost nothing, so they're still served.)
  if (listedPrice !== undefined && !budget.canSpend(listedPrice)) {
    throw new MonidError("BUDGET", `${provider}${endpoint} costs $${listedPrice} a search; only $${Math.max(0, budget.limit - budget.spent).toFixed(5)} of this question's $${budget.limit} budget is left`);
  }
  const p = runFresh(key, provider, endpoint, input, budget, emit);
  inflight.set(key, p);
  try {
    return await p;
  } finally {
    inflight.delete(key);
  }
}

async function runFresh(key: string, provider: string, endpoint: string, input: unknown, budget: Budget, emit: Emit): Promise<RunResult> {
  const maxCost = Math.min(config.monid.maxCostPerCall, budget.limit - budget.spent);
  if (maxCost <= 0 || !budget.canSpend(Math.min(maxCost, config.monid.maxCostPerCall))) {
    throw new MonidError("BUDGET", `This question's Monid budget ($${budget.limit}) is used up`);
  }
  emit({ type: "trace", step: "monid.run", detail: `Run ${provider}${endpoint} · capped at $${maxCost.toFixed(3)}` });
  const started = Date.now();
  let { status, json } = await call("POST", "/v1/run", { provider, endpoint, input, maxCost }, config.monid.runTimeoutMs);
  const runId: string | undefined = json?.runId ?? json?.id;

  // Async: 202 with a run id, poll until it finishes.
  let polls = 0;
  while (status === 202 || isPending(json?.status)) {
    if (!runId) throw new MonidError("NO_RUN_ID", "Monid accepted the run but gave no run id");
    if (Date.now() - started > config.monid.runTimeoutMs) throw new MonidError("TIMEOUT", "The place search took too long");
    await sleep(polls < 5 ? 1500 : 3000);
    polls++;
    if (polls === 1 || polls % 5 === 0) {
      emit({ type: "trace", step: "monid.poll", detail: `Waiting on run ${runId} · ${Math.round((Date.now() - started) / 1000)} s` });
    }
    ({ status, json } = await call("GET", `/v1/runs/${encodeURIComponent(runId)}`));
  }

  const state = String(json?.status ?? "COMPLETED").toUpperCase();
  if (state === "BLOCKED") throw new MonidError("BLOCKED", json?.message ?? "Monid blocked this run");
  if (state === "FAILED" || state === "ERROR") throw new MonidError(json?.errorCode ?? "RUN_FAILED", json?.message ?? "The tool run failed");
  const httpStatus = json?.providerResponse?.httpStatus;
  if (typeof httpStatus === "number" && httpStatus >= 400) {
    throw new MonidError("PROVIDER_ERROR", `The provider answered ${httpStatus}`);
  }
  const costUsd = priceOf({ price: json?.cost ?? json?.costUsd ?? json?.charged ?? json?.billing?.amount });
  budget.spent += costUsd ?? maxCost; // unknown cost counts as the cap, so the budget is never exceeded
  const result: RunResult = { output: json?.output ?? json?.result ?? json?.data ?? json, costUsd, runId };
  store(key, result);
  emit({
    type: "trace",
    step: "monid.run",
    detail: `Finished ${provider}${endpoint} in ${((Date.now() - started) / 1000).toFixed(1)} s` + (runId ? ` · run ${runId}` : ""),
    costUsd: costUsd ?? undefined,
  });
  return result;
}

export async function walletBalance(): Promise<number | null> {
  try {
    const { json } = await call("GET", "/v1/wallet/balance");
    const b = json?.balance;
    const v = typeof b === "object" ? b?.value : b;
    return typeof v === "number" ? v : null;
  } catch {
    return null;
  }
}

function isPending(s: unknown) {
  return typeof s === "string" && ["PENDING", "RUNNING", "QUEUED", "STARTED", "IN_PROGRESS", "READY"].includes(s.toUpperCase());
}

const sleep = (ms: number) => new Promise((r) => setTimeout(r, ms));
