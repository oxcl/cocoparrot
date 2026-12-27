// Recordings of tests, so that Claude can look into what went wrong: the page sends them while the microphone is on (public/record.js), and
// scripts/recording.mjs fetches them.
import { HttpError } from "@coco/worker-kit";
import { Hono } from "hono";
import type { HonoEnv } from "./lib";

const KEPT_MS = 7 * 86_400_000;
const MAX_BYTES = 1_000_000;
/** Of 5 seconds each: two hours. */
const MAX_PARTS = 1440;

export const recordings = new Hono<HonoEnv>();

recordings.put("/:id{[0-9a-f-]{36}}/:kind{mic|voice|notes}/:part{[0-9]{1,4}}", async (c) => {
	const { id, kind } = c.req.param();
	const part = Number(c.req.param("part"));
	if (part >= MAX_PARTS || Number(c.req.header("content-length")) > MAX_BYTES) throw new HttpError(413, "The recording is too long");
	const data = await c.req.arrayBuffer();
	if (!data.byteLength || data.byteLength > MAX_BYTES) throw new HttpError(400, "Expected up to 1 MB");
	const now = Date.now();
	await c.env.DB.batch([
		c.env.DB.prepare("DELETE FROM recordings WHERE at < ?").bind(now - KEPT_MS),
		c.env.DB.prepare("INSERT OR REPLACE INTO recordings (id, user_id, kind, part, at, data) VALUES (?, ?, ?, ?, ?, ?)").bind(id, c.var.identity.userId, kind, part, now, data),
	]);
	return c.body(null, 204);
});
recordings.delete("/", async (c) => {
	await c.env.DB.prepare("DELETE FROM recordings WHERE user_id = ?").bind(c.var.identity.userId).run();
	return c.body(null, 204);
});
