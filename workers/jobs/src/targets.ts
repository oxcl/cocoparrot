import { resumeTarget } from "./cv/resumes";
import { answerTarget } from "./jobs/answers";
import { jobTarget } from "./jobs/facts";
import { messageTarget } from "./jobs/messages";
import { noteTarget } from "./jobs/notes";
import { personTarget } from "./jobs/people";
import { basicsTarget } from "./profile/basics";
import { bulletTarget } from "./profile/bullets";
import { documentTarget } from "./profile/documents";
import { entryTarget } from "./profile/entries";
import { languageTarget } from "./profile/languages";
import { materialTarget } from "./profile/material";
import { searchListsTarget } from "./search";
import { searchTarget } from "./searches";
import { settingsTarget } from "./settings";
import type { Target } from "./target";

/**
 * What can be undone, by the `target_type` of its activity. A kind of thing that isn't here has a history but no undo.
 * A function, because these modules and the history import each other.
 */
export const targetOf = (type: string): Target | undefined =>
	[basicsTarget, languageTarget, entryTarget, materialTarget, bulletTarget, documentTarget, resumeTarget, searchTarget, searchListsTarget, settingsTarget, jobTarget, noteTarget, personTarget, answerTarget, messageTarget].find((t) => t.type === type);
