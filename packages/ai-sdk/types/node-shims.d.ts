// src/types.ts mentions Workers RPC types; node-side checks only need them to exist.
declare namespace Rpc {
	interface WorkerEntrypointBranded {}
}
type Service<T = unknown> = { fetch: unknown } & T;
