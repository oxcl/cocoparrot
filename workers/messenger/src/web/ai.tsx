/**
 * Agentic search in the web app: the POST behind "Search with AI". It runs the API's own route and renders what comes back
 * as it comes: as a page (no script) or as progress lines followed by the rendered results (coco.js).
 */
import { agenticSearchRoute } from "@coco/ai-sdk";
import type { CocoItem } from "@coco/items";
import { jsonErrorHandler } from "@coco/worker-kit";
import { AiButton, filterParams, Highlighted, Icon, ListRow, Pill } from "@coco/web-ui";
import { Hono, type Context } from "hono";
import type { Child } from "hono/jsx";
import { searchAdapter } from "../search";
import type { WebEnv } from "./layout";
import { convHref, listHref, wire, type ListRef } from "./list";

interface Hit {
	item: CocoItem;
	preview: string;
	highlights: [number, number][];
	written: boolean;
}

export type Outcome = { type: "result"; items: Hit[]; note: string | null } | { type: "error"; message: string };

type Line = Outcome | { type: "progress"; text: string } | { type: "found"; items: Hit[] };

const isOutcome = (l: Line): l is Outcome => l.type === "result" || l.type === "error";

/** The hidden fields of the forms that start the search: the list they are on. */
export const aiValues = (list: ListRef) => ({ view: list.view, ...(list.q ? { q: list.q } : {}), ...filterParams(list.filters) });

/** The list's own conditions that the search can express; it looks through all messages of the line or of all lines. */
export function aiRequest(list: ListRef, tz: string) {
	const only = list.view === "sent" ? " is:sent" : list.view === "unread" ? " is:unread" : "";
	return { q: wire(list, tz) + only, tz, container: /^line:(\d+)$/.exec(list.view)?.[1] ?? null };
}

const searchedAll = (view: string) => view !== "all" && view !== "sent" && view !== "unread" && !view.startsWith("line:");

const Rows = ({ list, items }: { list: ListRef; items: Hit[] }) => (
	<>
		{items.map(({ item, preview, highlights, written }) => (
			<ListRow
				href={convHref({ lineId: Number(item.data.lineId), addressKey: String(item.data.addressKey) }, { ...list, ai: true })}
				name={item.title}
				time={item.date}
				unread={item.unread ? 1 : 0}
				full
				text={
					<>
						{written && (
							<span class="spark" role="img" aria-label="Preview written by AI" title="Preview written by AI">
								<Icon name="sparkle" />
							</span>
						)}
						{item.fromMe && !written && "You: "}
						<Highlighted text={preview} ranges={highlights} />
					</>
				}
				meta={<Pill>{item.containerName}</Pill>}
			/>
		))}
	</>
);

/** What stands in the list's place once the search is over. */
export function AiResults({ list, outcome }: { list: ListRef; outcome: Outcome }) {
	const back = listHref({ ...list, ai: false, before: undefined });
	const normal = (
		<a href={back} data-normal>
			Show normal results
		</a>
	);
	if (outcome.type === "error")
		return (
			<div class="ai-state" role="alert">
				<Icon name="alert" />
				<p>{outcome.message}</p>
				<AiButton action="/search/agent" values={aiValues(list)} label="Try again" primary />
				{normal}
			</div>
		);
	return (
		<>
			{outcome.items.length === 0 && <p class="empty">Nothing found.</p>}
			{outcome.items.length > 0 && (
				<div class="block">
					<Rows list={list} items={outcome.items} />
				</div>
			)}
			<div class="ai-bar">
				<Icon name="sparkle" />
				<h1>AI results</h1>
				{normal}
				{searchedAll(list.view) && <p>From all messages.</p>}
				{outcome.note && <p dir="auto">{outcome.note}</p>}
			</div>
		</>
	);
}

/** The API's route (`POST /api/v1/search/agent`) for the signed-in person of this request. */
function search(c: Context<WebEnv>, body: object) {
	const app = new Hono<WebEnv>();
	app.onError(jsonErrorHandler());
	app.post(
		"/",
		async (inner, next) => {
			inner.set("identity", c.get("identity"));
			inner.set("p", c.get("p"));
			await next();
		},
		agenticSearchRoute<WebEnv>(searchAdapter),
	);
	// The browser's own signal goes along: a person who leaves stops the run, with a script or without.
	const init = { method: "POST", headers: { "content-type": "application/json" }, body: JSON.stringify(body), signal: c.req.raw.signal };
	return app.request("/", init, c.env, c.executionCtx);
}

export async function runAiSearch(c: Context<WebEnv>, list: ListRef, tz: string) {
	const res = await search(c, aiRequest(list, tz));
	if (!res.ok) {
		const { error } = (await res.json()) as { error: string };
		const message = error === "ai_off" ? "AI is off. It is turned on in Coco Cloud." : error;
		return { reader: null, failed: { type: "error", message } as Outcome };
	}
	const reader = res.body!.pipeThrough(new TextDecoderStream()).getReader();
	let buffer = "";
	/** The next lines of the answer (none for a keep-alive), or null at its end. */
	const read = async (): Promise<Line[] | null> => {
		const { value, done } = await reader.read();
		if (done) return null;
		const lines = (buffer + value).split("\n");
		buffer = lines.pop()!;
		return lines.filter(Boolean).map((l) => JSON.parse(l) as Line);
	};
	return { reader: { read, cancel: () => reader.cancel() }, failed: null };
}

type Run = Awaited<ReturnType<typeof runAiSearch>>;

const STOPPED = "The search was stopped, so there may be more.";
const INTERRUPTED: Outcome = { type: "error", message: "The AI search was interrupted." };

/**
 * The search as NDJSON for coco.js: its progress lines and, for results found meanwhile, `{ type: "found", rows, html }`
 * (the new rows, and the whole page if the search ended here), then `{ type: "page", html, ok }`.
 */
export function streamOf({ reader, failed }: Run, list: ListRef): Response {
	const encoder = new TextEncoder();
	const page = (outcome: Outcome) => ({ type: "page", ok: outcome.type === "result", html: String(<AiResults list={list} outcome={outcome} />) });
	const found = new Map<string, Hit>();
	const body = new ReadableStream<Uint8Array>({
		async pull(controller) {
			const send = (line: object) => controller.enqueue(encoder.encode(`${JSON.stringify(line)}\n`));
			const lines = reader ? await reader.read() : null;
			if (!lines) {
				send(page(failed ?? INTERRUPTED));
				return controller.close();
			}
			if (!lines.length) controller.enqueue(encoder.encode("\n"));
			for (const line of lines) {
				if (line.type === "progress") send(line);
				else if (line.type === "found") {
					const rows = line.items.filter((hit) => !found.has(hit.item.id));
					for (const hit of line.items) found.set(hit.item.id, hit);
					send({ type: "found", rows: String(<Rows list={list} items={rows} />), html: page({ type: "result", items: [...found.values()], note: STOPPED }).html });
				} else {
					send(page(line));
					await reader!.cancel();
					return controller.close();
				}
			}
		},
		cancel: () => reader?.cancel(),
	});
	return new Response(body, { headers: { "Content-Type": "application/x-ndjson; charset=utf-8", "Cache-Control": "no-store", "X-Content-Type-Options": "nosniff" } });
}

/**
 * The search as a page, for a browser without a script, sent as it comes: `around` with a spinner and a line per step in
 * the list's place (styles.ts shows the newest), then the results, which hide them. Writing as it goes is also how a
 * browser that has left is noticed: the search stops.
 */
export async function pageOf({ reader, failed }: Run, list: ListRef, around: (slot: Child) => Response | Promise<Response>): Promise<Response> {
	const shell = await around(<ai-slot />);
	const [head, tail] = (await shell.text()).split("<ai-slot></ai-slot>") as [string, string];
	const encoder = new TextEncoder();
	const body = new ReadableStream<Uint8Array>({
		start(controller) {
			const wait = (
				<>
					<div class="ai-wait spinner" aria-hidden="true" />
					<a class="ai-wait btn" href={listHref({ ...list, ai: false, before: undefined })}>
						Stop
					</a>
				</>
			);
			controller.enqueue(encoder.encode(head + String(wait)));
		},
		async pull(controller) {
			const send = (html: string) => controller.enqueue(encoder.encode(html));
			const lines = reader ? await reader.read() : null;
			const last = lines ? lines.find(isOutcome) : (failed ?? INTERRUPTED);
			// Something is written every time, a keep-alive included.
			const steps = (lines ?? []).flatMap((l) => (l.type === "progress" ? [String(<p class="ai-wait">{l.text}…</p>)] : []));
			send(steps.join("") || "\n");
			if (!last) return;
			send(String(<AiResults list={list} outcome={last} />) + tail);
			await reader?.cancel();
			controller.close();
		},
		cancel: () => reader?.cancel(),
	});
	const headers = new Headers(shell.headers);
	// Compression would hold the first pieces back until the last.
	headers.set("Content-Encoding", "identity");
	headers.set("Cache-Control", "no-store, no-transform");
	return new Response(body, { status: shell.status, headers });
}
