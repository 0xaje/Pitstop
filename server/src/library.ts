/**
 * The Pitstop component library: the only vocabulary the model may answer in.
 *
 * Every component maps 1:1 to an Android Auto host template (see android/core SafetyCompiler).
 * The model chooses and arranges; it never writes names, prices, distances or links. Those come
 * from Monid results, referenced by stop id ("s1", "s2"...), and the car-side compiler fills them in.
 *
 * This file is the single source of truth: `npm run spec` exports it to shared/pitstop.spec.json,
 * which the Kotlin app loads with com.openui:openui-lang's Library.fromJson, and the system prompt is
 * generated from it with lang-core's library.prompt().
 */
import { createLibrary, defineComponent } from "@openuidev/lang-core";
import { z } from "zod";

const stopId = z
  .string()
  .describe('A stop id from the data block, exactly as given (for example "s2"). Never invent one.');

export const StopRow = defineComponent({
  name: "StopRow",
  description:
    "One stop in a list. The app fills in its name, distance, price, rating and source from live data. " +
    "reason is at most four plain words on why it fits, with no digits (for example \"kids' menu, charger\").",
  props: z.object({
    stop: stopId,
    reason: z.string().optional().describe("At most four words, no digits."),
    primary: z
      .enum(["navigate", "call", "details"])
      .optional()
      .describe("What a tap does. Default navigate."),
  }),
  component: "Row",
});

export const StopList = defineComponent({
  name: "StopList",
  description:
    "A list of stops, best first. Use for any comparison. The app caps the rows to what is safe for the driver.",
  props: z.object({
    title: z.string().describe("At most five words, no digits, for example \"Lunch and a charge\"."),
    rows: z.array(StopRow.ref),
  }),
  component: "ListTemplate",
});

export const StopDetail = defineComponent({
  name: "StopDetail",
  description:
    "Full detail for one stop: highlights from its menu or reviews. Only shown when the car is parked; " +
    "while moving the app shows a short row instead.",
  props: z.object({
    stop: stopId,
    highlights: z
      .array(z.string())
      .optional()
      .describe("Up to four short phrases taken from the stop's own data, no invented facts."),
  }),
  component: "PaneTemplate",
});

export const Category = defineComponent({
  name: "Category",
  description: "One tile in a category grid.",
  props: z.object({
    kind: z.enum(["food", "coffee", "charge", "fuel", "rest", "groceries"]),
  }),
  component: "GridItem",
});

export const Categories = defineComponent({
  name: "Categories",
  description: "A grid of stop categories, when the driver's request is too vague to search yet.",
  props: z.object({
    title: z.string(),
    items: z.array(Category.ref),
  }),
  component: "GridTemplate",
});

export const Notice = defineComponent({
  name: "Notice",
  description:
    "A short message: nothing found, data unavailable, or a question back to the driver. " +
    "Never use it to state facts that are not in the data.",
  props: z.object({
    title: z.string(),
    text: z.string(),
  }),
  component: "MessageTemplate",
});

export const Screen = defineComponent({
  name: "Screen",
  description: "The one car screen you answer with. It holds exactly one answer component.",
  props: z.object({
    answer: z.union([StopList.ref, StopDetail.ref, Categories.ref, Notice.ref]),
  }),
  component: "Screen",
});

export const pitstopLibrary = createLibrary({
  id: "pitstop-car-1",
  root: "Screen",
  components: [Screen, StopList, StopRow, StopDetail, Categories, Category, Notice],
  componentGroups: [
    { name: "Screen", components: ["Screen"] },
    { name: "Answers", components: ["StopList", "StopDetail", "Categories", "Notice"] },
    { name: "Parts", components: ["StopRow", "Category"] },
  ],
});

/** Rules the car-side compiler enforces anyway; telling the model saves wasted tokens. */
export const pitstopRules = [
  "You answer a driver on an Android Auto car screen. Write exactly one Screen holding one answer: StopList, StopDetail, Categories or Notice.",
  "Use only stop ids from the DATA block. Never write a stop name, address, price, distance, rating, time or phone number: the app adds them from live data.",
  "Write no digits anywhere. The app will drop any text that contains one.",
  "Prefer StopList with three to five rows, best match first. Keep every text short: titles at most five words, reasons at most four words.",
  "When stops are marked ahead, behind or to the side, the driver is moving: list stops ahead first. The app already shows the direction, so the reason says something else. Put a stop marked behind last, and only if nothing ahead fits.",
  "A reason says why the stop fits what the driver asked (\"kids' menu\", \"quiet, has wifi\"). Don't repeat what the app already shows: distance, rating, open or closed, phone.",
  "A reason only uses what the stop's category and facts say. Never claim an amenity (restroom, wifi, charger, parking) that isn't in its facts. The title names what the stops really are.",
  "If the DATA block has no stops, or says data is unavailable, answer with Notice and say so plainly.",
  "Write the root statement first, then each row on its own line, so the screen can build up while you write.",
];

export const pitstopExample = [
  "root = Screen(list)",
  'list = StopList("Lunch and a charge", [r1, r2, r3])',
  'r1 = StopRow("s2", "charger, kids\' menu")',
  'r2 = StopRow("s1", "fast charger")',
  'r3 = StopRow("s4", "quiet cafe", "details")',
].join("\n");

export function systemPrompt(): string {
  return pitstopLibrary.prompt({
    preamble:
      "You are Pitstop, an in-car assistant. You answer with a car screen written in OpenUI Lang, never with prose.",
    additionalRules: pitstopRules,
    examples: [pitstopExample],
    toolCalls: false,
    bindings: false,
    builtinFunctions: false,
  });
}

/** The LibrarySpec JSON the Kotlin parser loads: {root, components, schema}. */
export function librarySpec() {
  const spec = pitstopLibrary.toSpec() as unknown as Record<string, unknown>;
  return { root: pitstopLibrary.root, ...spec, schema: pitstopLibrary.toJSONSchema() };
}
