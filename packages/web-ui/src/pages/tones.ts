import { tintOf } from "../theme";

/** The hue of a label, a tile or a note. `accent` is the app's own; a `tint-…` belongs to a name ({@link toneOf}). */
export type Tone = "neutral" | "accent" | "green" | "red" | "blue" | "yellow" | `tint-${number}`;

/** The same name always has the same hue, on the phone too. */
export const toneOf = (name: string): Tone => `tint-${tintOf(name)}`;
