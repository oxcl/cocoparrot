// Not named after GPT: ad blockers take gpt.js for Google's ads, and then the page has nothing.
// GPT Live: one model that hears, decides, thinks and speaks. The sound goes straight to and from OpenAI (WebRTC); src/gptlive.ts begins the call and
// tells what is said.
import { recordPlayed } from "./record.js";
import { loud, openMicrophone } from "./sound.js";

const RATE = 24_000;
/** So much of its sound is recorded at once: a third of a second. */
const TOGETHER = 50;
/** It begins to speak when this loud after so many quiet pieces of 6.7 ms. */
const AUDIBLE = 60;
const QUIET_PIECES = 45;

/** `begin(sdp, signal)`: starts the call and gives back its messages. `onPiece`, `onOpen`: the microphone's. `onText(role, text)`: a piece of what is
 *  being said; `onWhole(role, text)`: the whole turn; `onSound()`: it begins to be heard. Gives back what hangs up. */
export async function callGpt({ begin, onPiece, onOpen, onConnected, onText, onWhole, onSound, onLost }) {
	const stop = new AbortController();
	const link = new RTCPeerConnection();
	const voice = new Audio();
	voice.autoplay = true;
	const context = new AudioContext({ sampleRate: RATE });
	let closeMicrophone;
	const close = () => {
		if (stop.signal.aborted) return;
		stop.abort();
		link.close();
		voice.srcObject = null;
		void context.close();
		closeMicrophone?.();
	};
	const lost = (why) => {
		if (stop.signal.aborted) return;
		close();
		onLost(why);
	};
	link.onconnectionstatechange = () => {
		if (link.connectionState === "connected") onConnected();
		else if (link.connectionState === "failed") lost("The connection to GPT Live was lost.");
	};
	link.ontrack = ({ track }) => {
		const sound = new MediaStream([track]);
		voice.srcObject = sound;
		void voice.play().catch(() => {});
		void follow(context, sound, onSound).catch((e) => console.error("its sound", e));
	};
	try {
		// The microphone and the call are opened side by side.
		const microphone = link.addTransceiver("audio", { direction: "sendrecv" });
		link.createDataChannel("oai-events");
		const opening = openMicrophone(onPiece, (stream) => {
			onOpen(stream);
			if (!stop.signal.aborted) void microphone.sender.replaceTrack(stream.getAudioTracks()[0]);
		}).then((c) => (stop.signal.aborted ? c() : (closeMicrophone = c)));
		opening.catch(() => {});
		// It needn't wait for this device's addresses: OpenAI's are public.
		await link.setLocalDescription(await link.createOffer());
		const messages = await begin(link.localDescription.sdp, stop.signal);
		const first = (await messages.next()).value;
		if (!first?.sdp) throw new Error(first?.failed ?? "GPT Live didn't answer");
		await link.setRemoteDescription({ type: "answer", sdp: first.sdp });
		await opening;
		void (async () => {
			try {
				for await (const { role, text, whole, failed } of messages) {
					if (failed) return lost(failed);
					if (text) onText(role, text);
					else onWhole(role, whole);
				}
				lost("GPT Live hung up.");
			} catch (e) {
				lost(`GPT Live was lost: ${e.message}`);
			}
		})();
	} catch (e) {
		close();
		throw e;
	}
	return close;
}

/** Records its sound and notices when it begins to speak. */
async function follow(context, sound, onSound) {
	await context.audioWorklet.addModule("/mic.js");
	const pieces = new AudioWorkletNode(context, "pieces");
	let quiet = QUIET_PIECES;
	let waiting = [];
	pieces.port.onmessage = ({ data }) => {
		const audible = loud(data) >= AUDIBLE;
		if (audible && quiet >= QUIET_PIECES) onSound();
		quiet = audible ? 0 : quiet + 1;
		waiting.push(data);
		if (waiting.length < TOGETHER) return;
		if (quiet < TOGETHER) {
			const samples = new Float32Array(waiting.length * data.length);
			waiting.forEach((piece, i) => samples.set(Float32Array.from(piece, (s) => s / 32768), i * data.length));
			recordPlayed(samples, performance.now() - (samples.length / RATE) * 1000);
		}
		waiting = [];
	};
	context.createMediaStreamSource(sound).connect(pieces);
}
