/** A stop as sent to the car. Every field comes from a tool result; `id` is assigned by us. */
export interface Stop {
  id: string;
  name: string;
  category?: string;
  lat?: number;
  lng?: number;
  /** Straight-line distance from the driver, computed by code from the two coordinates. */
  distanceMeters?: number;
  /** Only when the provider itself returns a travel time. Never estimated. */
  etaMinutes?: number;
  rating?: number;
  ratingCount?: number;
  priceText?: string;
  address?: string;
  phone?: string;
  openNow?: boolean;
  /** Opening state exactly as the source wrote it, e.g. "Open · Closes 8:30 PM". */
  hoursText?: string;
  /** Only while moving with a heading: where the stop is relative to the car, computed from coordinates. */
  direction?: "ahead" | "to the side" | "behind";
  /** Extra distance to visit the stop and carry on, computed (see route.ts). */
  detourMeters?: number;
  facts: string[];
  source: StopSource;
}

export interface StopSource {
  provider: string;
  endpoint: string;
  costUsd?: number;
  fetchedAt: number;
  /** True only for the labelled offline sample. */
  sample: boolean;
}

export const KINDS = ["food", "coffee", "charge", "fuel", "rest", "groceries"] as const;
export type Kind = (typeof KINDS)[number];

export interface Need {
  kind: Kind;
  /** A short place search, for example "EV charging station" or "family restaurant". */
  search: string;
}

/** What each car tile searches for. Fixed, so a tile's search is the same every time and can be prefetched. */
export const TILE_SEARCH: Record<Kind, string> = {
  food: "restaurant",
  coffee: "coffee shop",
  charge: "EV charging station",
  fuel: "petrol station",
  rest: "rest stop",
  groceries: "supermarket",
};

/** Searched when the first search finds nothing nearby. Rest stops are rarely listed in many places; a hotel is where a tired driver can stop. */
export const FALLBACK_SEARCH: Partial<Record<Kind, string>> = {
  rest: "hotel",
};

export interface AskRequest {
  query: string;
  /** The car's compass heading in degrees, sent only while moving. Turns on "on the way" ranking. */
  heading?: number | null;
  /** Set when the driver tapped a tile: the search is fixed and the intent call is skipped. */
  kind?: Kind | null;
  lat: number | null;
  lng: number | null;
  moving: boolean;
  rowCap: number;
}

/** Server-sent frames, one JSON object per `data:` line. */
export type Frame =
  | { type: "trace"; step: string; detail: string; costUsd?: number }
  | { type: "stops"; stops: Stop[] }
  | { type: "delta"; delta: string }
  | { type: "error"; code: string; message: string }
  | { type: "done" };

export type Emit = (f: Frame) => void;
