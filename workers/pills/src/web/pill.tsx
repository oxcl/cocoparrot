// How a pill and its doses look on every page.
import { Act, Disc, Pill as Label, Row, type Tone } from "@coco/web-ui/pages";
import type { Child } from "hono/jsx";
import type { Dose, Pill } from "../model";
import type { OccurrenceState } from "../schedule";
import { amountText, timeText } from "./text";

/** The icons and colours a pill can have: the phone's lists (PillForm.kt). */
export const ICONS = {
	"💊": "Pill",
	"💉": "Syringe",
	"🧴": "Bottle",
	"💧": "Drop",
	"🧪": "Tube",
	"🩹": "Plaster",
	"🌿": "Herb",
	"🍊": "Orange",
	"🦴": "Bone",
	"❤️": "Heart",
	"🧠": "Brain",
	"👁️": "Eye",
	"🦷": "Tooth",
	"🩸": "Blood",
	"☀️": "Sun",
	"🌙": "Moon",
	"⚡": "Lightning",
	"🛡️": "Shield",
};
export const COLORS = {
	"#3a7bd5": "Blue",
	"#2f9e8f": "Teal",
	"#d9467a": "Pink",
	"#e0892b": "Orange",
	"#8e5bd0": "Purple",
	"#c8453c": "Red",
	"#6b8e23": "Olive",
	"#5f6b7a": "Grey",
};

/** The pill's emoji on a disc of its colour. */
export const PillDisc = ({ pill, size }: { pill: Pick<Pill, "color" | "icon">; size?: "l" }) => (
	<Disc color={pill.color} size={size}>
		{pill.icon}
	</Disc>
);

/** A pill's name and, quieter, its strength. */
export const PillName = ({ pill }: { pill: Pick<Pill, "name" | "strength"> }) => (
	<>
		{pill.name}
		{pill.strength && <span class="muted"> {pill.strength}</span>}
	</>
);

const STATES: Record<OccurrenceState, [Tone, string]> = {
	taken: ["green", "Taken"],
	skipped: ["neutral", "Skipped"],
	missed: ["red", "Missed"],
	due: ["yellow", "Due now"],
	upcoming: ["neutral", "Later"],
};

export function DoseState({ state }: { state: OccurrenceState }) {
	const [tone, text] = STATES[state];
	return <Label tone={tone}>{text}</Label>;
}

interface AnswerProps {
	pillId: string;
	dueAt: number;
	status: "taken" | "skipped";
	label: string;
	main?: boolean;
}

/** The button that answers a dose and comes back to its page. */
export const Answer = ({ pillId, dueAt, status, label, main }: AnswerProps) => (
	<Act action="/doses/answer" label={label} kind={main ? "primary" : "secondary"} icon={main ? "check" : undefined} fields={{ pillId, dueAt: String(dueAt), status }} />
);

/** Taken and Skip, for a dose that is due. */
export const AnswerButtons = ({ pillId, dueAt }: { pillId: string; dueAt: number }) => (
	<div class="actions">
		<Answer pillId={pillId} dueAt={dueAt} status="taken" label="Taken" main />
		<Answer pillId={pillId} dueAt={dueAt} status="skipped" label="Skip" />
	</div>
);

/** A dose of the past, under its pill's name or, with `day`, under that day. A missed one can still be marked taken. */
export function DoseRow({ dose, pill, tz, day }: { dose: Dose; pill: Pill; tz: string; day?: Child }) {
	const due = `Due at ${timeText(dose.dueAt, tz)}`;
	return (
		<Row
			lead={!day && <PillDisc pill={pill} />}
			title={day ?? <PillName pill={pill} />}
			end={
				<div class="actions">
					{dose.status === "missed" && !pill.archivedAt && <Answer pillId={dose.pillId} dueAt={dose.dueAt} status="taken" label="Taken late" />}
					<DoseState state={dose.status} />
				</div>
			}
		>
			<div>{dose.status === "taken" ? `${due}, ${amountText(dose.amount, pill.doseUnit)} taken at ${timeText(dose.at, tz)}` : due}</div>
		</Row>
	);
}
