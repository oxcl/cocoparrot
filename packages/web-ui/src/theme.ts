/**
 * The colours of the suite (DESIGN.md), the same values as `CocoTheme` on Android (its TokensTest reads this file). An app brings one accent (a light and a
 * dark variant); everything else is shared or derived from it here.
 */
export interface Accent {
	light: string;
	dark: string;
	/** Fills buttons, ticks and the open item of the sidebar in both modes, with dark text on it. */
	fill: string;
}

export const ACCENTS = {
	orange: { light: "#9A4A08", dark: "#E98E54", fill: "#E78A4E" },
	red: { light: "#A83232", dark: "#F28B82", fill: "#EA6962" },
	green: { light: "#566020", dark: "#A9B665", fill: "#A9B665" },
	blue: { light: "#35606A", dark: "#7DAEA3", fill: "#7DAEA3" },
} as const satisfies Record<string, Accent>;

// Gruvbox Material. `danger-tint` lies behind the text of a destructive button: filled, where a secondary one is outlined, so a red accent can't blur the two.
const NEUTRALS = {
	light: { page: "#F2E5BC", surface: "#FBF1C7", sunken: "#EBDBB2", divider: "#E6D5A8", border: "#A89984", ink: "#3C3836", muted: "#665C54", danger: "#9D2B2B", "danger-tint": "#F3CDB5", avatar: "#E3C79B", "on-avatar": "#4F3829" },
	dark: { page: "#282828", surface: "#3C3836", sunken: "#45403D", divider: "#504945", border: "#7C6F64", ink: "#EBDBB2", muted: "#BDAE93", danger: "#F4968E", "danger-tint": "#4C2F2D", avatar: "#6A5A54", "on-avatar": "#EBDBB2" },
};

/** The text on a fill. */
export const NEUTRAL_INK = NEUTRALS.dark.page;

/** Label tints, in the order of Android's `Tones`: a muted fill with text of the same colour. The class `tint-<index>` applies one. */
const TINTS = {
	light: [
		["#E1DDA0", "#4B5419"],
		["#F3CBB8", "#8A2727"],
		["#CFDCCB", "#2B535D"],
		["#F3DC9B", "#6E4A05"],
		["#EBCFC9", "#743F61"],
		["#D3E0BA", "#2F5F43"],
		["#F7D2A8", "#85400A"],
		["#F0C9C2", "#7E2F45"],
	],
	dark: [
		["#555B27", "#EEF0C8"],
		["#7A403D", "#FBE0DA"],
		["#3E5F66", "#DCEBEA"],
		["#6E5320", "#F8E6BD"],
		["#6B4860", "#F6DDE6"],
		["#43604F", "#DDEFDD"],
		["#7A4A2A", "#FBE0CB"],
		["#74474F", "#FADFE2"],
	],
} as const;

/** The full colour of each tint, for dots, in both modes. */
const DOTS = ["#8A9A3B", "#D1504A", "#5F95A5", "#D8A657", "#A9698A", "#89B482", "#E78A4E", "#D3869B"];

/** A steady tint for a name: the same person or label always has the same colour. */
export function tintOf(name: string): number {
	let h = 0;
	const s = name.trim().toLowerCase();
	// Java's String.hashCode, so that the phone picks the same tint.
	for (let i = 0; i < s.length; i++) h = (h * 31 + s.charCodeAt(i)) >>> 0;
	return h % TINTS.light.length;
}

const channels = (hex: string) => [1, 3, 5].map((i) => parseInt(hex.slice(i, i + 2), 16));

/** `share` of `a` over `b`. */
export function mix(a: string, b: string, share: number): string {
	const [x, y] = [channels(a), channels(b)];
	return `#${x.map((v, i) => Math.round(v * share + y[i] * (1 - share)).toString(16).padStart(2, "0")).join("")}`;
}

/** Every colour variable of one mode. */
export function palette(accent: Accent, mode: "light" | "dark"): Record<string, string> {
	const n = NEUTRALS[mode];
	const a = accent[mode];
	const vars: Record<string, string> = {
		...n,
		accent: a,
		fill: accent.fill,
		"fill-hover": mix(accent.fill, NEUTRALS.dark.ink, 0.88),
		"on-fill": NEUTRAL_INK,
		// The strip with a group's name at the top of its block, and the floating bars.
		strip: mix(n.surface, n.sunken, mode === "light" ? 0.8 : 0.5),
		bar: mode === "light" ? n.surface : n.sunken,
		// Selected items and outgoing messages, and the text on them.
		selected: mix(a, mode === "light" ? n.surface : n.page, 0.14),
		"on-selected": mix(a, n.ink, 0.65),
	};
	TINTS[mode].forEach(([bg, fg], i) => {
		vars[`tint-${i}`] = bg;
		vars[`on-tint-${i}`] = fg;
		vars[`dot-${i}`] = DOTS[i];
	});
	return vars;
}

export const TINT_COUNT = TINTS.light.length;
