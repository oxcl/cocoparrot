// Entry point for the test runtime only (see wrangler.jsonc); @coco/items itself is a library.
export default { fetch: () => new Response("items test runtime") };
