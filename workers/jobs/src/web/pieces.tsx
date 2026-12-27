// Small things more than one page shows.
import { Away, Pill, Prose, View, type Fact } from "@coco/web-ui/pages";
import { useContext } from "hono/jsx";
import type { JobSummary } from "../jobs/view";
import type { Material } from "../profile/material";
import { momentText } from "./dates";
import { Assisted } from "./view";
import { materialAuthor, statusFor, VERDICTS } from "./words";

export const When = ({ at }: { at: number }) => <time datetime={new Date(at).toISOString()}>{momentText(at, useContext(View).zone)}</time>;

export function StatusPill({ j }: { j: Pick<JobSummary, "status"> }) {
	const { tone, label } = statusFor(useContext(Assisted), j.status);
	return <Pill tone={tone}>{label}</Pill>;
}

/** What an agent thinks of a job, as its icon says too: it stands beside the status and isn't one. */
export function VerdictPill({ verdict }: { verdict: NonNullable<JobSummary["verdict"]> }) {
	const { label, tone, icon } = VERDICTS[verdict];
	return (
		<Pill tone={tone} icon={icon}>
			{label}
		</Pill>
	);
}

/** On an entry the owner keeps off CVs. */
export const OffCvPill = () => <Pill icon="lock">Not on CVs</Pill>;

/** Where an agent found a piece of material. */
export const sourceFacts = ({ source }: Pick<Material, "source">): Fact[] => [
	...(source?.repository ? [{ label: "Repository", value: source.repository, icon: "code" as const }] : []),
	...(source?.commit ? [{ label: "Commit", value: source.commit, icon: "check" as const }] : []),
	...(source?.link ? [{ label: "Link", value: <Away href={source.link} />, icon: "link" as const }] : []),
];

/** Material as a source to read. */
export const MaterialText = ({ m }: { m: Material }) => (
	<div class="quote">
		<Prose>{m.text}</Prose>
		<div class="muted">{materialAuthor(m)}</div>
		{sourceFacts(m).map((f) => (
			<div class="muted">
				{f.label}: {f.value}
			</div>
		))}
	</div>
);
