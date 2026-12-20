/** Pitstop backend: POST /api/ask streams Server-Sent Events to the car app. */
import { createServer, type IncomingMessage, type ServerResponse } from "node:http";
import { z } from "zod";
import { config, sampleMode } from "./config.js";
import { walletBalance } from "./monid.js";
import { answer, lastPrefetchCost, prefetch } from "./pipeline.js";
import { KINDS, type Frame } from "./types.js";

const PrefetchBody = z.object({
  lat: z.number().min(-90).max(90),
  lng: z.number().min(-180).max(180),
  kinds: z.array(z.enum(KINDS)).min(1).max(6).default(["food", "coffee", "fuel", "charge"]),
});

const AskBody = z.object({
  query: z.string().trim().min(1).max(300),
  lat: z.number().min(-90).max(90).nullable().default(null),
  lng: z.number().min(-180).max(180).nullable().default(null),
  moving: z.boolean().default(false),
  kind: z.enum(KINDS).nullable().optional(),
  heading: z.number().min(0).max(360).nullable().optional(),
  // Hosts can report large list limits; Pitstop never shows more than 8 rows.
  rowCap: z.number().int().default(6).transform((n) => Math.min(8, Math.max(1, n))),
});

async function readBody(req: IncomingMessage): Promise<string> {
  let size = 0;
  const parts: Buffer[] = [];
  for await (const c of req) {
    size += (c as Buffer).length;
    if (size > 16_384) throw new Error("body too large");
    parts.push(c as Buffer);
  }
  return Buffer.concat(parts).toString("utf8");
}

function json(res: ServerResponse, status: number, body: unknown) {
  res.writeHead(status, { "Content-Type": "application/json" }).end(JSON.stringify(body));
}

const server = createServer(async (req, res) => {
  const url = new URL(req.url ?? "/", "http://localhost");
  try {
    if (req.method === "GET" && url.pathname === "/api/health") {
      const live = { places: !sampleMode.places, model: !sampleMode.model };
      const wallet = live.places ? await walletBalance() : null;
      res.writeHead(200, { "Content-Type": "text/plain" }).end(
        `places ${live.places ? "live (Monid)" : "SAMPLE"} · model ${live.model ? config.nebius.model : "SAMPLE"}` +
          (wallet !== null ? ` · Monid wallet $${wallet.toFixed(2)}` : ""),
      );
      return;
    }
    if (req.method === "POST" && url.pathname === "/api/ask") {
      const parsed = AskBody.safeParse(JSON.parse(await readBody(req)));
      if (!parsed.success) return json(res, 400, { error: parsed.error.issues.map((i) => i.message).join("; ") });
      res.writeHead(200, { "Content-Type": "text/event-stream", "Cache-Control": "no-cache", Connection: "keep-alive" });
      const abort = new AbortController();
      res.on("close", () => abort.abort());
      const emit = (f: Frame) => {
        if (!res.writableEnded) res.write(`data: ${JSON.stringify(f)}\n\n`);
      };
      const started = Date.now();
      console.log(`ask "${parsed.data.query}" moving=${parsed.data.moving} cap=${parsed.data.rowCap}`);
      try {
        await answer(parsed.data, emit, abort.signal);
      } catch (e) {
        console.error(e);
        emit({ type: "error", code: "SERVER", message: "Pitstop hit an error answering that." });
      }
      console.log(`  done in ${Date.now() - started} ms`);
      res.end();
      return;
    }
    if (req.method === "POST" && url.pathname === "/api/prefetch") {
      const parsed = PrefetchBody.safeParse(JSON.parse(await readBody(req)));
      if (!parsed.success) return json(res, 400, { error: parsed.error.issues.map((i) => i.message).join("; ") });
      const { lat, lng, kinds } = parsed.data;
      const started = Date.now();
      const result = await prefetch(lat, lng, kinds);
      console.log(`prefetch ${kinds.join(",")} · $${lastPrefetchCost.toFixed(5)} · ${Date.now() - started} ms`);
      return json(res, 200, { kinds: result, costUsd: lastPrefetchCost, ms: Date.now() - started });
    }
    json(res, 404, { error: "not found" });
  } catch (e) {
    console.error(e);
    if (!res.headersSent) json(res, 400, { error: (e as Error).message });
    else res.end();
  }
});

server.listen(config.port, "127.0.0.1", () => {
  console.log(`Pitstop server on http://127.0.0.1:${config.port}`);
  console.log(`  places: ${sampleMode.places ? "SAMPLE (set MONID_API_KEY for live data)" : "live via Monid"}`);
  console.log(`  model:  ${sampleMode.model ? "SAMPLE composer (set NEBIUS_API_KEY)" : config.nebius.model}`);
});
