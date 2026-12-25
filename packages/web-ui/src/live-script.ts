/**
 * The browser's end of live updates (docs/SHARED.md §13), part of `/coco.js`:
 *   live(path, since, update)
 * keeps a socket to `path` open and calls `update(topics)` when something changed after `since` (the server's time in ms
 * from before this page's data was read). `topics` is null when it may be anything. One update runs at a time; one that
 * throws or answers false is asked for again. A hidden tab updates when it is shown. Nothing is fetched on a timer: the
 * only one is the ping, which finds dead connections and missed changes.
 */
export const LIVE_JS = String.raw`
function live(path, since, update) {
	const GATHER_MS = 80, BEAT_MS = 30000, PONG_MS = 8000, ENDED = 4001;
	let known = since, heard = since; // the latest change on this screen, and the latest one there is
	let all = false, running = false, failures = 0;
	let ws = null, retry, silence;
	const topics = new Set();

	async function pump() {
		if (running || document.hidden) return;
		running = true;
		while (heard > known && !document.hidden) {
			await new Promise((r) => setTimeout(r, GATHER_MS)); // changes this close together get one update
			const target = heard;
			const about = all ? null : [...topics];
			all = false;
			topics.clear();
			let done = false;
			try {
				done = (await update(about)) !== false;
			} catch {
				// Offline, or the server is: the next pong asks again.
			}
			if (!done) {
				all = true;
				break;
			}
			known = target;
		}
		running = false;
	}

	function hear(rev, after, about) {
		if (rev > heard) {
			if (after <= heard && about.length) for (const t of about) topics.add(t);
			else all = true; // something was missed, or it doesn't say what about
			heard = rev;
		}
		if (heard > known) pump();
	}

	/** Checks the connection now, and makes one if there is none. */
	function check() {
		if (!ws) return connect();
		if (ws.readyState !== 1) return;
		clearTimeout(silence);
		silence = setTimeout(ended, PONG_MS, ws);
		ws.send("ping");
	}

	function ended(socket, code) {
		if (socket !== ws) return;
		ws = null;
		clearTimeout(silence);
		socket.close();
		failures++;
		// Signed out, or twice no connection: a page asked for the usual way finds out what is wrong.
		if (code === ENDED || failures === 2) Promise.resolve().then(() => update(null)).catch(() => {});
		if (code === ENDED) return;
		clearTimeout(retry);
		retry = setTimeout(() => document.hidden || ws || connect(), Math.min(30000, 1000 * 2 ** (failures - 1)));
	}

	function connect() {
		clearTimeout(retry);
		const socket = (ws = new WebSocket(new URL(path, location.href).href.replace(/^http/, "ws")));
		socket.onclose = (e) => ended(socket, e.code);
		socket.onmessage = (e) => {
			if (socket !== ws) return;
			clearTimeout(silence);
			failures = 0;
			if (e.data.startsWith("pong:")) return hear(Number(e.data.slice(5)), Infinity);
			const m = JSON.parse(e.data);
			hear(m.rev, m.after ?? Infinity, m.topics);
		};
	}

	setInterval(() => ws && check(), BEAT_MS);
	addEventListener("online", check);
	document.addEventListener("visibilitychange", () => {
		if (document.hidden) return;
		check();
		if (heard > known) pump();
	});
	connect();
}
`;
