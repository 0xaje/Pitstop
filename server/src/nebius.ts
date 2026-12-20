/**
 * Nebius Token Factory (OpenAI-compatible). Two calls per question:
 *  1. intent: what kinds of stop the driver needs, as JSON (validated with zod);
 *  2. answer: one car screen in OpenUI Lang, streamed, using stop ids only.
 */
import OpenAI from "openai";
import { z } from "zod";
import { config } from "./config.js";
import { systemPrompt } from "./library.js";
import { KINDS, type Need, type Stop } from "./types.js";

let client: OpenAI | null = null;
function nebius(): OpenAI {
  if (!config.nebius.apiKey) throw new Error("NEBIUS_API_KEY is not set");
  client ??= new OpenAI({ apiKey: config.nebius.apiKey, baseURL: config.nebius.baseURL });
  return client;
}

const IntentSchema = z.object({
  needs: z
    .array(z.object({ kind: z.enum(KINDS), search: z.string().min(2).max(60) }))
    .min(1)
    .max(2),
});

const INTENT_PROMPT = `You turn a driver's request into at most two place searches.
Answer with JSON only: {"needs":[{"kind":"food|coffee|charge|fuel|rest|groceries","search":"short place search"}]}
"search" is what you would type into a map search, for example "EV charging station", "family restaurant", "petrol station".
Use two needs only when the driver clearly asks for two kinds of stop.`;

export async function intent(query: string): Promise<Need[]> {
  const res = await nebius().chat.completions.create({
    model: config.nebius.model,
    messages: [
      { role: "system", content: INTENT_PROMPT },
      { role: "user", content: query },
    ],
    response_format: { type: "json_object" },
    temperature: 0,
    max_tokens: 200,
  });
  const text = res.choices[0]?.message?.content ?? "";
  return IntentSchema.parse(JSON.parse(extractJson(text))).needs;
}

/** Keyword fallback when there is no model: never shown as a model decision. */
export function keywordIntent(query: string): Need[] {
  const q = query.toLowerCase();
  const needs: Need[] = [];
  const add = (kind: Need["kind"], search: string) => needs.length < 2 && !needs.some((n) => n.kind === kind) && needs.push({ kind, search });
  if (/(charg|ev\b|electric|plug)/.test(q)) add("charge", "EV charging station");
  if (/(coffee|cafe|café|espresso)/.test(q)) add("coffee", "coffee shop");
  if (/(fuel|petrol|gas|diesel|filling)/.test(q)) add("fuel", "petrol station");
  if (/(grocer|supermarket|market|shop)/.test(q)) add("groceries", "supermarket");
  if (/(rest|toilet|restroom|bathroom|break|sleep)/.test(q)) add("rest", "rest area");
  if (/(eat|food|lunch|dinner|breakfast|restaurant|hungry|kids)/.test(q) || !needs.length) add("food", "restaurant");
  return needs;
}

export function dataBlock(stops: Stop[]): string {
  if (!stops.length) return "DATA: no stops found.";
  const lines = stops.map((s) => {
    const parts = [s.id, s.name, s.category ?? ""];
    if (s.distanceMeters !== undefined) parts.push(`${s.distanceMeters} m away`);
    if (s.direction) parts.push(`${s.direction}${s.detourMeters !== undefined ? `, detour ${s.detourMeters} m` : ""}`);
    if (s.rating !== undefined) parts.push(`rated ${s.rating}${s.ratingCount ? ` by ${s.ratingCount}` : ""}`);
    if (s.priceText) parts.push(`price ${s.priceText}`);
    if (s.openNow === true) parts.push("open now");
    if (s.openNow === false) parts.push("closed now");
    if (s.hoursText) parts.push(`hours: ${s.hoursText}`);
    if (s.phone) parts.push("has phone");
    if (s.facts.length) parts.push(`facts: ${s.facts.slice(0, 6).join(", ")}`);
    return parts.filter(Boolean).join(" | ");
  });
  return `DATA:\n${lines.join("\n")}`;
}

export async function* streamAnswer(query: string, stops: Stop[], moving: boolean, rowCap: number, signal: AbortSignal, notes: string[] = []): AsyncGenerator<string> {
  const stream = await nebius().chat.completions.create(
    {
      model: config.nebius.model,
      stream: true,
      temperature: 0.2,
      max_tokens: 700,
      messages: [
        { role: "system", content: systemPrompt() },
        {
          role: "user",
          content:
            `Driver asked: ${JSON.stringify(query)}\n` +
            `The car is ${moving ? "moving: at most " + rowCap + " rows, keep text very short" : "parked: up to " + rowCap + " rows"}.\n` +
            notes.map((n) => `NOTE: ${n}\n`).join("") +
            dataBlock(stops),
        },
      ],
    },
    { signal },
  );
  const fence = new FenceStripper();
  for await (const chunk of stream) {
    const d = chunk.choices[0]?.delta?.content;
    if (d) {
      const clean = fence.push(d);
      if (clean) yield clean;
    }
  }
  const rest = fence.flush();
  if (rest) yield rest;
}

/**
 * Passes the model's output on a line at a time (OpenUI Lang is one statement per line) and drops any
 * markdown code-fence lines (```) a model may wrap its answer in.
 */
export class FenceStripper {
  private buf = "";
  push(chunk: string): string {
    this.buf += chunk;
    const cut = this.buf.lastIndexOf("\n");
    if (cut < 0) return "";
    const ready = this.buf.slice(0, cut + 1);
    this.buf = this.buf.slice(cut + 1);
    return keep(ready);
  }
  flush(): string {
    const rest = this.buf;
    this.buf = "";
    return keep(rest);
  }
}

function keep(text: string): string {
  return text
    .split(/(?<=\n)/)
    .filter((line) => !line.trimStart().startsWith("```"))
    .join("");
}

function extractJson(text: string): string {
  const start = text.indexOf("{");
  const end = text.lastIndexOf("}");
  return start >= 0 && end > start ? text.slice(start, end + 1) : text;
}
