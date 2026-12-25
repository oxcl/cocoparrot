// Today: the doses that are due, those that come later, and what was answered.
import { backTo, Button, Columns, Empty, Live, Row, Rows, Section, textOf } from "@coco/web-ui/pages";
import { HttpError, now } from "../lib";
import { validId } from "../model";
import { endOfLocalDay } from "../schedule";
import { answerDose, pillStates, reconcileMissed, today as dosesToday } from "../service";
import { getSettings } from "../settings";
import { Answer, AnswerButtons, DoseState, PillDisc, PillName } from "./pill";
import { amountText, capital, dayText, doseText, timeText, whenText } from "./text";
import { onPost, show, uid, type Ctx, type Web } from "./view";

async function todayPage(c: Ctx): Promise<Response> {
	const { timeZone: tz } = await getSettings(c.env, uid(c));
	const at = now();
	await reconcileMissed(c.env, uid(c), tz, at);
	const [list, states] = await Promise.all([dosesToday(c.env, uid(c), tz, endOfLocalDay(at, tz), at), pillStates(c.env, uid(c), tz, at)]);
	const due = list.filter((o) => o.state === "due");
	const later = list.filter((o) => o.state === "upcoming");
	const done = list.filter((o) => o.state !== "due" && o.state !== "upcoming").reverse();
	const active = states.filter((s) => s.active);
	const low = states.filter((s) => s.low);
	const next = active.filter((s) => s.next).sort((a, b) => a.next!.dueAt - b.next!.dueAt)[0];

	const main = (
		<>
			{due.length > 0 && (
				<Section title="Due now" count={due.length}>
					<Rows>
						{due.map((o) => (
							<Row lead={<PillDisc pill={o.pill} size="l" />} title={<PillName pill={o.pill} />}>
								<div>{doseText(o.pill)}</div>
								{o.pill.notes && <div class="prose">{o.pill.notes}</div>}
								<div>
									Due at {timeText(o.dueAt, tz)}, missed after {timeText(o.windowEnd, tz)}
								</div>
								<AnswerButtons pillId={o.pill.id} dueAt={o.dueAt} />
							</Row>
						))}
					</Rows>
				</Section>
			)}
			{active.length === 0 && (
				<Empty
					action={
						<Button href="/pills/new" kind="primary" icon="plus">
							Add a pill
						</Button>
					}
				>
					No pills yet. Reminders and alarms ring on your phone, and you can answer them here too.
				</Empty>
			)}
			{active.length > 0 && !due.length && !later.length && (
				<Section title={done.length ? "All done for today" : "Nothing is due today"}>
					<Empty>{next ? `Next is ${next.pill.name}, ${whenText(next.next!.dueAt, tz)}.` : "No dose is coming up."}</Empty>
				</Section>
			)}
			{later.length > 0 && (
				<Section title="Later today" count={later.length}>
					<Rows>
						{later.map((o) => (
							<Row href={`/pills/${o.pill.id}`} lead={<PillDisc pill={o.pill} />} title={<PillName pill={o.pill} />} end={<b>{timeText(o.dueAt, tz)}</b>}>
								<div>{doseText(o.pill)}</div>
								{o.pill.notes && <div class="prose">{o.pill.notes}</div>}
							</Row>
						))}
					</Rows>
				</Section>
			)}
			{done.length > 0 && (
				<Section title="Earlier today">
					<Rows>
						{done.map((o) => {
							const took = o.state === "taken";
							return (
								<Row
									lead={<PillDisc pill={o.pill} />}
									title={<PillName pill={o.pill} />}
									end={
										<div class="actions">
											<Answer
												pillId={o.pill.id}
												dueAt={o.dueAt}
												status={took ? "skipped" : "taken"}
												label={took ? "I didn't take it" : o.state === "missed" ? "Taken late" : "I took it"}
											/>
											<DoseState state={o.state} />
										</div>
									}
								>
									<div>
										{capital(doseText(o.pill))}, due at {timeText(o.dueAt, tz)}
									</div>
								</Row>
							);
						})}
					</Rows>
				</Section>
			)}
		</>
	);
	return show(
		c,
		{ title: "Today", path: "/", section: "today", main: true, head: { about: dayText(at, tz) } },
		<Live>
			{low.length > 0 ? (
				<Columns
					aside={
						<Section title="Running low" count={low.length}>
							<Rows>
								{low.map((s) => (
									<Row href={`/pills/${s.pill.id}#stock`} title={s.pill.name}>
										<div>{s.stock > 0 ? `Only ${amountText(s.stock, s.pill.doseUnit)} left` : "None left"}</div>
									</Row>
								))}
							</Rows>
						</Section>
					}
				>
					{main}
				</Columns>
			) : (
				main
			)}
		</Live>,
	);
}

export function todayPages(web: Web): void {
	web.get("/", todayPage);

	onPost(web, "/doses/answer", async (c, form) => {
		const status = textOf(form, "status");
		const dueAt = Number(textOf(form, "dueAt"));
		if ((status !== "taken" && status !== "skipped") || !Number.isInteger(dueAt)) throw new HttpError(400, "That is not a dose");
		const { timeZone } = await getSettings(c.env, uid(c));
		await answerDose(c.env, uid(c), timeZone, validId(textOf(form, "pillId"), "pillId"), dueAt, status);
		return { to: backTo(form.get("back"), "/"), says: status === "taken" ? "Marked as taken" : "Marked as skipped" };
	});
}
