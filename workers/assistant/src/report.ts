// One conversation as a page that needs nothing else: what was said, what Coco did, how long it took and what the screen showed.
import type { Conversation, Message, Step } from "./history";

/** What the memory of an object has room for, several times over; the first pictures are left out of a longer one. */
const MAX_PICTURES_BYTES = 10_000_000;

const escaped = (text: string) => text.replace(/[&<>"]/g, (c) => `&#${c.charCodeAt(0)};`);

export function pageOf(all: Conversation & { messages: Message[]; steps: Step[] }, picture: (step: string) => ArrayBuffer | undefined): Uint8Array<ArrayBuffer> {
	const pictures = new Map<string, string>();
	let size = 0;
	for (const s of all.steps.toReversed()) {
		const jpeg = s.picture && picture(s.id);
		if (!jpeg) continue;
		size += jpeg.byteLength;
		if (size > MAX_PICTURES_BYTES) break;
		pictures.set(s.id, base64(jpeg));
	}
	const time = (at: number) => `<time>${new Date(at).toISOString()}</time>`;
	const said = all.messages.map((m) => ({ at: m.at, html: `<p>${time(m.at)} <b>${m.role}</b>: ${escaped(m.text)}</p>` }));
	const done = all.steps.map((s) => ({
		at: s.at,
		html: `<details open><summary>${time(s.at)} <b>${escaped(s.name)}</b> ${s.ms === null ? "never finished" : `${s.ok ? "done" : "FAILED"} in ${s.ms} ms`}</summary><pre>${escaped(s.input)}</pre><pre>${escaped(s.output)}</pre>${pictures.has(s.id) ? `<img src="data:image/jpeg;base64,${pictures.get(s.id)}">` : s.picture ? "<p>(picture left out)</p>" : ""}</details>`,
	}));
	// Bytes: with a letter that isn't Latin the text would take twice the room.
	return new TextEncoder().encode(`<!doctype html><meta charset="utf-8"><meta name="viewport" content="width=device-width"><title>${escaped(all.title)}</title><style>body{font:15px system-ui;max-width:60em;margin:1em auto;padding:0 1em}pre{white-space:pre-wrap;overflow-wrap:anywhere;background:#8882;padding:.5em}img{max-width:360px}time{opacity:.6}</style>
<h1>${escaped(all.title)}</h1>
${[...said, ...done].sort((a, b) => a.at - b.at).map((e) => e.html).join("\n")}
`);
}

export function base64(bytes: ArrayBuffer): string {
	let text = "";
	const all = new Uint8Array(bytes);
	for (let i = 0; i < all.length; i += 0x8000) text += String.fromCharCode(...all.subarray(i, i + 0x8000));
	return btoa(text);
}
