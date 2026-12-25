// How the selection for a job is stored in `cvs`.
import type { Selection } from "./selection";

export interface SelectionRow {
	headline: string;
	intro_id: string | null;
	sections: string;
	entries: string;
	skill_groups: string;
	photo: number;
}
export const SELECTION_COLUMNS = "headline, intro_id, sections, entries, skill_groups, photo";
export const selectionOf = (r: SelectionRow): Selection => ({ headline: r.headline, introId: r.intro_id, sections: JSON.parse(r.sections), entries: JSON.parse(r.entries), skillGroups: JSON.parse(r.skill_groups), photo: !!r.photo });
