// The ways to understand a sentence that the lab compares. Each one writes the sound down and decides on the text, or decides
// on the sound itself.

/** Models that write down what was said. */
export const EARS = {
	whisper: "@cf/openai/whisper-large-v3-turbo",
	nova: "@cf/deepgram/nova-3",
};
export type Ear = keyof typeof EARS;

export interface Setup {
	id: string;
	name: string;
	about: string;
	/** Without one the decider listens itself. */
	ear?: Ear;
	decider: string;
	/** The setup that decides instead when this one isn't sure enough to act. */
	unsure?: string;
}

const CLEF = "@cf/cloudflare/";

export const SETUPS: readonly Setup[] = [
	{ id: "whisper-clef2", name: "Whisper, Clef 2", about: "All languages. What the phone app did.", ear: "whisper", decider: `${CLEF}clef-2` },
	{ id: "nova-clef2", name: "Nova 3, Clef 2", about: "Writes down much sooner. No Persian.", ear: "nova", decider: `${CLEF}clef-2` },
	{ id: "nova-first", name: "Nova 3, else Whisper", about: "Acts on Nova 3 if that is sure, else on Whisper: soon in English, and Persian works.", ear: "nova", decider: `${CLEF}clef-2`, unsure: "whisper-clef2" },
	{ id: "omni", name: "Clef Omni", about: "Hears the sound itself. Quickest, but can't tell whether it is talked to.", decider: `${CLEF}clef-omni` },
	{ id: "omni-first", name: "Clef Omni, else Whisper", about: "Acts at once if Omni is sure, else Whisper and Clef 2 decide.", decider: `${CLEF}clef-omni`, unsure: "whisper-clef2" },
	{ id: "whisper-flash", name: "Whisper, Clef Flash", about: "The small, cheap decider.", ear: "whisper", decider: `${CLEF}clef-flash` },
	{ id: "whisper-clef1", name: "Whisper, Clef", about: "The first Clef.", ear: "whisper", decider: `${CLEF}clef` },
	{ id: "whisper-jev", name: "Whisper, Jev", about: "Needs credits on Cloudflare's AI Gateway.", ear: "whisper", decider: "typesafe/jev" },
	{ id: "nova-jev", name: "Nova 3, Jev", about: "Needs credits on Cloudflare's AI Gateway.", ear: "nova", decider: "typesafe/jev" },
];
export const setupOf = (id: unknown) => SETUPS.find((s) => s.id === id);
