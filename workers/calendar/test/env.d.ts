// The service bindings with their RPC types, and what the fakes (fake-services.js) let a test set.
declare namespace Cloudflare {
	interface Env {
		AUTH: import("@coco/auth-sdk").AuthBinding;
		MAIL: import("@coco/calendar-sdk").MailAccountsMethods & {
			setAccounts(user: number, accounts: import("@coco/calendar-sdk").CalendarAccount[]): Promise<void>;
			setAddresses(user: number, addresses: string[]): Promise<void>;
			setRoutes(user: number, routes: import("./helpers").Route[]): Promise<void>;
			takeCalls(user: number): Promise<(import("@coco/calendar-sdk").ProviderRequest & { accountId: number })[]>;
		};
		PILLS: import("@coco/calendar-sdk").PillsServiceMethods & {
			setDoses(user: number, doses: import("@coco/calendar-sdk").PillDoses | null | "fail"): Promise<void>;
		};
		BIRTHDAY: import("@coco/calendar-sdk").BirthdayServiceMethods & {
			setDates(user: number, dates: import("@coco/calendar-sdk").BirthdayDate[] | "fail"): Promise<void>;
		};
	}
}
