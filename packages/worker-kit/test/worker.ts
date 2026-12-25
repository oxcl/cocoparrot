// Entry point for the test runtime only (see wrangler.jsonc); worker-kit itself is a library.
export default { fetch: () => new Response("worker-kit test runtime") };
