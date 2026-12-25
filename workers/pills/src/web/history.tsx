import { Button, Day, Empty, Rows } from "@coco/web-ui/pages";
import type { Dose } from "../model";
import { localDateTime } from "../schedule";
import { reconcileMissed } from "../service";
import { getSettings } from "../settings";
import { listDoses, listPills, type DoseCursor } from "../store";
import { DoseRow } from "./pill";
import { capital, dayText, nearDay } from "./text";
import { show, uid, type Ctx, type Web } from "./view";

const PAGE = 100;

/** `?before=<dueAt>.<pillId>`: the last dose of the page before. */
function cursorOf(value: string | undefined): DoseCursor | undefined {
	const m = /^(\d{1,15})\.([A-Za-z0-9_-]{1,64})$/.exec(value ?? "");
	return m ? { dueAt: Number(m[1]), pillId: m[2] } : undefined;
}

async function historyPage(c: Ctx): Promise<Response> {
	const { timeZone: tz } = await getSettings(c.env, uid(c));
	await reconcileMissed(c.env, uid(c), tz);
	const before = cursorOf(c.req.query("before"));
	const [doses, pills] = await Promise.all([listDoses(c.env, uid(c), { limit: PAGE + 1, before }), listPills(c.env, uid(c))]);
	const byId = new Map(pills.map((p) => [p.id, p]));
	const shown = doses.slice(0, PAGE);
	const last = shown.at(-1);
	const days = new Map<string, Dose[]>();
	for (const d of shown) {
		if (!byId.has(d.pillId)) continue;
		const { date } = localDateTime(d.dueAt, tz);
		days.set(date, [...(days.get(date) ?? []), d]);
	}
	return show(
		c,
		{ title: "History", path: "/history", section: "history" },
		<>
			{days.size === 0 && <Empty>{before ? "There is nothing older." : "No doses yet. Every dose you take, skip or miss is listed here."}</Empty>}
			{[...days.values()].map((list) => {
				const near = nearDay(list[0].dueAt, tz);
				const day = dayText(list[0].dueAt, tz);
				return (
					<Day title={near ? `${capital(near)}, ${day}` : day}>
						<Rows>
							{list.map((d) => (
								<DoseRow dose={d} tz={tz} pill={byId.get(d.pillId)!} />
							))}
						</Rows>
					</Day>
				);
			})}
			<div class="actions">
				{before && <Button href="/history">Newest</Button>}
				{doses.length > PAGE && last && <Button href={`/history?before=${last.dueAt}.${last.pillId}`}>Older</Button>}
			</div>
		</>,
	);
}

export const historyPages = (web: Web): void => void web.get("/history", historyPage);
