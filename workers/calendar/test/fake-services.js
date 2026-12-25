// Coco Mail and Coco Birthday as far as the calendar worker calls them, told by the tests what to answer. Both are one
// script: the state is per user, so tests with their own user don't get into each other's way.
import { WorkerEntrypoint } from "cloudflare:workers";

const mail = new Map(); // user → { accounts, routes: [{ method?, path, status?, body, once?, error? }], calls }
const pills = new Map();
const birthdays = new Map(); // user → dates
const of = (user) => {
	if (!mail.has(user)) mail.set(user, { accounts: [], addresses: [], routes: [], calls: [] });
	return mail.get(user);
};

export class MailAccounts extends WorkerEntrypoint {
	async calendarAccounts(user) {
		return of(user).accounts;
	}
	async ownAddresses(user) {
		return of(user).addresses;
	}
	async calendarRequest(user, accountId, request) {
		const m = of(user);
		m.calls.push({ accountId, ...request });
		const path = decodeURIComponent(request.path);
		const i = m.routes.findIndex((r) => (r.accountId ?? accountId) === accountId && (r.method ?? "GET") === request.method && path.includes(r.path));
		if (i < 0) return { status: 404, body: { error: { code: "noRoute" } } };
		const [route] = m.routes.slice(i, i + 1);
		if (route.once) m.routes.splice(i, 1);
		return route.error ?? { status: route.status ?? 200, body: route.body };
	}

	// For the tests.
	async setAccounts(user, accounts) {
		of(user).accounts = accounts;
	}
	async setAddresses(user, addresses) {
		of(user).addresses = addresses;
	}
	async setRoutes(user, routes) {
		of(user).routes = routes;
	}
	/** The calls since the last time this was asked. */
	async takeCalls(user) {
		return of(user).calls.splice(0);
	}
}

export class BirthdayService extends WorkerEntrypoint {
	async dates(user) {
		const dates = birthdays.get(user) ?? [];
		if (dates === "fail") throw new Error("birthday is down");
		return dates;
	}
	async setDates(user, dates) {
		birthdays.set(user, dates);
	}
}

export class PillsService extends WorkerEntrypoint {
	async doses(user, from, to) {
		const found = pills.get(user) ?? null;
		if (found === "fail") throw new Error("pills is down");
		return found && { ...found, doses: found.doses.filter((d) => d.dueAt >= from && d.dueAt <= to) };
	}
	async setDoses(user, doses) {
		pills.set(user, doses);
	}
}

export default { fetch: () => new Response("only RPC", { status: 404 }) };
