/**
 * "On the way": with the car's heading, a stop ahead costs a short detour and a stop behind means
 * turning round. Pitstop ranks by that detour, computed by code from coordinates, never guessed.
 */
import { haversine } from "./places.js";
import type { Stop } from "./types.js";

export type Direction = "ahead" | "to the side" | "behind";

const toRad = (d: number) => (d * Math.PI) / 180;

/** Initial compass bearing from point 1 to point 2, 0–360°. */
export function bearing(lat1: number, lng1: number, lat2: number, lng2: number): number {
  const y = Math.sin(toRad(lng2 - lng1)) * Math.cos(toRad(lat2));
  const x = Math.cos(toRad(lat1)) * Math.sin(toRad(lat2)) - Math.sin(toRad(lat1)) * Math.cos(toRad(lat2)) * Math.cos(toRad(lng2 - lng1));
  return ((Math.atan2(y, x) * 180) / Math.PI + 360) % 360;
}

/**
 * Where a stop sits relative to the car, and the extra distance to visit it and carry on.
 * Ahead: out and back from the road, about twice the sideways offset. Behind: turn round, about
 * twice the straight-line distance. A rough model, but it's computed, and it ranks the way drivers do.
 */
export function relative(carLat: number, carLng: number, heading: number, stopLat: number, stopLng: number): { direction: Direction; detourMeters: number } {
  const d = haversine(carLat, carLng, stopLat, stopLng);
  const delta = toRad(((bearing(carLat, carLng, stopLat, stopLng) - heading + 540) % 360) - 180);
  const along = d * Math.cos(delta);
  const across = Math.abs(d * Math.sin(delta));
  const direction: Direction = Math.abs(delta) <= toRad(45) ? "ahead" : Math.abs(delta) <= toRad(110) ? "to the side" : "behind";
  const detourMeters = Math.round(along >= 0 ? 2 * across : 2 * d);
  return { direction, detourMeters };
}

/** Adds direction and detour to every stop with a position, and sorts by detour (then distance). */
export function onTheWay<T extends Omit<Stop, "id">>(stops: T[], lat: number, lng: number, heading: number): T[] {
  return stops
    .map((s) => (s.lat == null || s.lng == null ? s : { ...s, ...relative(lat, lng, heading, s.lat, s.lng) }))
    .sort((a, b) => (a.detourMeters ?? Infinity) - (b.detourMeters ?? Infinity) || (a.distanceMeters ?? Infinity) - (b.distanceMeters ?? Infinity));
}
