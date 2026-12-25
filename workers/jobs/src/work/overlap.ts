// Whether two lines of a CV say the same thing.
import { normalize } from "@coco/items";

const SMALL = new Set("a an and as at by for from in into it its no of on or per the that this to using via was were which with without while across".split(" "));
const wordsOf = (text: string): string[] => text.split(/[\s,;:()/{}*"“”→~-]+|\.(?=\s|$)/).filter(Boolean);
const contentOf = (text: string): Set<string> => new Set(wordsOf(normalize(text)).filter((w) => !SMALL.has(w)));
/** Below this many words of content, two lines are alike by chance. */
const ENOUGH = 6;

/** How much of the shorter line is in the other one, from 0 to 1. */
export function overlap(a: string, b: string): number {
	const [short, long] = [contentOf(a), contentOf(b)].sort((x, y) => x.size - y.size);
	return short.size < ENOUGH ? 0 : [...short].filter((w) => long.has(w)).length / short.size;
}
