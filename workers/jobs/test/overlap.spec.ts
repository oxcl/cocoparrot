import { describe, expect, it } from "vitest";
import { overlap, unheardOf } from "../src/work/overlap";

const OWN = "Owned the **NestJS**{hl} backend for a map editor; built REST and WebSocket APIs, JWT auth, and PostgreSQL schemas with TypeORM, deployed via Docker.";

describe("lines that say the same", () => {
	it("finds a reworded line, and leaves another subject alone", () => {
		expect(overlap(OWN, "Built REST and WebSocket APIs for a NestJS editor, with JWT authentication and PostgreSQL data models.")).toBeGreaterThanOrEqual(0.6);
		expect(overlap(OWN, "Wrote unit tests for the NestJS backend, covering endpoints and validation logic to keep releases reliable.")).toBeLessThan(0.3);
		expect(overlap("Shipped the editor", "Shipped the editor")).toBe(0);
	});

	it("finds names and numbers nobody told", () => {
		expect(unheardOf("Wrote tests with Jest and Node.js. Cut runtime by 40% for NestJS.", OWN + " node.js")).toEqual(["Jest", "40%"]);
		expect(unheardOf("Built REST/WebSocket APIs (JWT).", OWN)).toEqual([]);
	});
});
