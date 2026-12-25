// Argon2id through the openpgpjs `argon2id` package. Workers may not compile WebAssembly from bytes at runtime, so the
// .wasm files are imported as modules (Wrangler bundles them as pre-compiled WebAssembly.Module objects).
import setupWasm from "argon2id/lib/setup.js";
import simd from "argon2id/dist/simd.wasm";
import noSimd from "argon2id/dist/no-simd.wasm";

export interface Argon2Params {
	password: Uint8Array;
	salt: Uint8Array;
	parallelism: number;
	passes: number;
	memorySize: number; // KiB
	tagLength: number;
}

type Compute = (p: Argon2Params) => Uint8Array;

let loading: Promise<Compute> | undefined;

const instantiate = (mod: WebAssembly.Module) => async (imports: WebAssembly.Imports) => ({
	instance: await WebAssembly.instantiate(mod, imports),
	module: mod,
});

/** Loaded once per isolate; the module keeps its (cleared) memory between calls. */
export function argon2id(): Promise<Compute> {
	loading ??= setupWasm(instantiate(simd), instantiate(noSimd)) as Promise<Compute>;
	return loading;
}
