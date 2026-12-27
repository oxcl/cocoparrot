// A worker beside the page: says whose voice some sound is, as numbers (embed.js). Nothing leaves the browser.
import * as ort from "/runtime/ort.wasm.min.mjs";
import { embed } from "./embed.js";

const MODEL = "/api/voice-model";
ort.env.wasm.wasmPaths = "/runtime/";
// More than one needs a page that is isolated from others (public/_headers, index.tsx).
ort.env.wasm.numThreads = self.crossOriginIsolated ? Math.min(4, Math.ceil(navigator.hardwareConcurrency / 2)) : 1;

async function load() {
	const kept = await caches.open("voice-model");
	let answer = await kept.match(MODEL);
	if (!answer) {
		const fetched = await fetch(MODEL);
		if (!fetched.ok) throw new Error("The voice model couldn't be loaded");
		// Whole or not at all.
		answer = new Response(await fetched.arrayBuffer());
		await kept.put(MODEL, answer.clone());
	}
	return ort.InferenceSession.create(new Uint8Array(await answer.arrayBuffer()));
}
const session = load();
session.then(
	() => postMessage({ loaded: true }),
	(e) => postMessage({ failed: e.message }),
);

let queue = Promise.resolve();
onmessage = ({ data: { id, sound } }) => {
	queue = queue.then(async () => {
		try {
			postMessage({ id, ...(await embed(ort, await session, sound)) });
		} catch (e) {
			postMessage({ id, failed: e.message });
		}
	});
};
