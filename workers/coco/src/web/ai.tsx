import { Form, FormEnd, type IconName, IconTile, Line, lineOf, Options, Row, Rows, textOf } from "@coco/web-ui/pages";
import { HttpError } from "@coco/worker-kit";
import { type AiChoice, type AiPart, aiChoices, aiWorks, chooseAi, hasChatGpt, isAiPart } from "../ai";
import { type Ctx, onPost, show, type Web } from "./view";

/** The same words as in the Coco Cloud app. */
const PARTS: Record<AiPart, { title: string; icon: IconName; does: string; none: string }> = {
	text: { title: "Reading and writing", icon: "sparkle", does: "Translates, searches in plain words and answers.", none: "No AI" },
	voice: { title: "Voice to text", icon: "speech", does: "Writes down what you say.", none: "No voice to text" },
	search: { title: "Web search", icon: "globe", does: "Lets the AI look things up on the web.", none: "No web search" },
	decide: { title: "Small decisions", icon: "check", does: "Answers yes or no, like whether a mail is spam.", none: "No decisions by AI" },
	live: { title: "Live conversation", icon: "chat", does: "Talks with you in real time, as Coco Assistant does.", none: "No live conversation" },
};

const NAMES: Record<string, string> = { "": "Not chosen yet", off: "Off", cloudflare: "Cloudflare's AI", chatgpt: "ChatGPT", llm: "The AI for reading and writing", exa: "Exa", tinyfish: "TinyFish" };
const nameOf = (choice: AiChoice): string => (choice.who === "own" ? `${choice.model}, ${new URL(choice.url).hostname}` : NAMES[choice.who]);

async function aiPage(c: Ctx): Promise<Response> {
	const [choices, works] = await Promise.all([aiChoices(c.env), aiWorks(c.env, c.executionCtx)]);
	return show(
		c,
		{ title: "AI", path: "/ai", section: "ai", head: { about: "Choose once for all your Coco apps. Everything else in them works without AI." } },
		<Rows>
			{(Object.keys(PARTS) as AiPart[]).map((part) => (
				<Row href={`/ai/${part}`} lead={<IconTile name={PARTS[part].icon} tone={works[part] ? "accent" : "neutral"} />} title={PARTS[part].title}>
					<small>{choices[part].who === "" ? (works[part] ? "On" : "Off") : nameOf(choices[part])}</small>
				</Row>
			))}
		</Rows>,
	);
}

const Key = ({ from, has }: { from: string; has: boolean }) => (
	<Line name={`key-${from}`} label="Key" type="password" autocomplete="off" hint={has ? "There is one already. Leave this empty to keep it." : "It is kept encrypted on your own server."} />
);

const partOf = (c: Ctx): AiPart => {
	const part = c.req.param("part") ?? "";
	if (!isAiPart(part)) throw new HttpError(404, "There is no such page.");
	return part;
};

async function partPage(c: Ctx): Promise<Response> {
	const part = partOf(c);
	const now = (await aiChoices(c.env))[part];
	const { title, does, none } = PARTS[part];
	const chatGpt = hasChatGpt(c.env) ? "Uses your ChatGPT plan, the way Codex does." : "Uses your ChatGPT plan. Sign in to it in the Coco Cloud app first.";
	const engine = (id: string, label: string, meaning: string) => ({ id, label, meaning, inside: <Key from={id} has={now.who === id && now.hasKey} /> });
	return show(
		c,
		{ title, path: `/ai/${part}`, section: "ai", head: { back: { href: "/ai", label: "AI" }, about: does } },
		<Form action={`/ai/${part}`} card>
			<Options
				name="who"
				label="Who does it"
				hideLabel
				value={[now.who]}
				options={[
					...(part === "search"
						? [engine("exa", "Exa", "A search engine made for AI. You need an account there."), engine("tinyfish", "TinyFish", "Searches, and opens pages in a real browser. You need an account there.")]
						: part === "live"
							? []
							: [{ id: "cloudflare", label: "Cloudflare's AI", meaning: "Runs on your own Cloudflare account. The free plan includes some use every day." }]),
					part === "decide"
						? { id: "llm", label: "The AI for reading and writing", meaning: "It answers here too. Slower than a decision model." }
						: { id: "chatgpt", label: "ChatGPT", meaning: part === "live" ? `${chatGpt} You talk with GPT Live.` : chatGpt },
					...(part === "search" || part === "live"
						? []
						: [
								{
									id: "own",
									label: "Another service",
									meaning: part === "decide" ? "OpenRouter, or another service with decision models." : "OpenRouter, OpenAI, or any other that speaks OpenAI's protocol.",
									inside: (
										<>
											<Line name="url" label="Address" type="url" value={now.url} placeholder="https://openrouter.ai/api/v1" autocomplete="off" />
											<Line name="model" label="Model" value={now.model} autocomplete="off" autocapitalize="none" />
											<Key from="own" has={now.who === "own" && now.hasKey} />
										</>
									),
								},
							]),
					{ id: "off", label: none, meaning: "You can turn it on later, here." },
				]}
			/>
			<FormEnd save="Save" cancel="/ai" />
		</Form>,
	);
}

export function aiPages(web: Web): void {
	web.get("/ai", aiPage);
	web.get("/ai/:part", partPage);
	onPost(
		web,
		"/ai/:part",
		async (c, form) => {
			const part = partOf(c);
			const who = textOf(form, "who");
			await chooseAi(c.env, c.executionCtx, c.get("identity").userId, part, { who, url: lineOf(form, "url"), model: lineOf(form, "model"), key: lineOf(form, `key-${who}`) });
			return { to: "/ai", says: "Saved" };
		},
		partPage,
	);
}
