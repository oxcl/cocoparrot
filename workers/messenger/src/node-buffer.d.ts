/** What is used of Node's Buffer (nodejs_compat): base64 done natively, which for whole files matters to a worker's CPU time. */
declare module "node:buffer" {
	export const Buffer: {
		from(data: Uint8Array): { toString(encoding: "base64"): string };
		from(data: string, encoding: "base64"): Uint8Array<ArrayBuffer>;
	};
}
