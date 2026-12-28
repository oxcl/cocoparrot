import { applyD1Migrations, env } from "cloudflare:test";
import { afterAll, expect } from "vitest";
import { keptWrong } from "./kept";

await applyD1Migrations(env.DB, (env as unknown as { TEST_MIGRATIONS: Parameters<typeof applyD1Migrations>[1] }).TEST_MIGRATIONS);

// Whatever the tests of a file did: what is kept beside things still says what working it out would.
afterAll(async () => expect(await keptWrong()).toEqual({}));
