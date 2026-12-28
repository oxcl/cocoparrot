// How an assistant is connected to the MCP server: what the owner reads in the app and on the web.
import { mcpAddress } from "./oauth";

export interface Way {
	title: string;
	steps: string[];
	/** To be copied into a terminal. */
	command?: string;
}

const APPROVE = "You come to a page of Coco Jobs. Sign in, give the agent a name, choose what it may do, and press Connect.";

export function connecting(base: string): { address: string; ways: Way[] } {
	const address = mcpAddress(base);
	return {
		address,
		ways: [
			{
				title: "ChatGPT",
				steps: [
					"Open chatgpt.com/plugins in a browser, press the plus and choose “Add custom MCP server”.",
					"Name it Coco Jobs, paste the address as the Server URL and choose OAuth.",
					"Accept the warning and press “Create as a plugin”. Then install and connect it.",
					APPROVE,
					"In a chat, type @, pick Coco Jobs and say what to do, such as: look for new jobs for me. Or: do the next work until nothing is left.",
				],
			},
			{
				title: "Claude",
				steps: [
					"Open claude.ai/customize/connectors, press Add and choose “Add custom connector”.",
					"Paste the address, press Continue, leave the settings as they are and press Add. Then press Connect.",
					APPROVE,
					"In a chat, say what to do, such as: do the next work in Coco Jobs until nothing is left. Or: look for new jobs for me in Coco Jobs.",
				],
			},
			{ title: "Claude Code", steps: ["Run the command, start Claude Code, type /mcp and choose coco-jobs to sign in.", APPROVE], command: `claude mcp add --transport http coco-jobs ${address}` },
			{
				title: "Another assistant",
				steps: ["Add a remote MCP server (also called Streamable HTTP) with the address. If it asks how to sign in, choose OAuth.", "If it can't sign in but takes a header, make an agent with a key instead: its page has the header to copy."],
			},
		],
	};
}

/** The same with the key of an agent just made, for assistants that take a header. */
export const mcpWithKey = (base: string, key: string): string =>
	[
		`MCP server: ${mcpAddress(base)}`,
		`Header: Authorization: Bearer ${key}`,
		"",
		"For Claude Code:",
		`claude mcp add --transport http coco-jobs ${mcpAddress(base)} --header "Authorization: Bearer ${key}"`,
	].join("\n");
