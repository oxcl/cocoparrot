declare module "argon2id/lib/setup.js" {
	const setupWasm: (
		getSIMD: (imports: WebAssembly.Imports) => Promise<{ instance: WebAssembly.Instance; module: WebAssembly.Module }>,
		getNonSIMD: (imports: WebAssembly.Imports) => Promise<{ instance: WebAssembly.Instance; module: WebAssembly.Module }>,
	) => Promise<unknown>;
	export default setupWasm;
}
