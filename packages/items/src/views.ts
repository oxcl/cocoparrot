/**
 * The server-defined sidebar (docs/SHARED.md §6): `GET <base>/views` → `{ groups: [{ id, name, views: [{ id, name,
 * unread, … }] }] }`. The phone's `ServerDrawer` draws it in order; the product supplies its groups and counts.
 */

export interface SidebarView {
	/** What the product's list endpoint takes as the view. */
	id: string;
	name: string;
	/** The unread count shown next to it, or null for none. */
	unread: number | null;
	/** Product-specific fields (icon, count, enabled, line, tier…). */
	[extra: string]: unknown;
}

export interface SidebarGroup<V extends SidebarView = SidebarView> {
	id: string;
	/** "" for a group drawn without a heading. */
	name: string;
	views: V[];
}

export type Sidebar<V extends SidebarView = SidebarView, X extends object = {}> = X & { groups: SidebarGroup<V>[] };

export function view<X extends object = {}>(id: string, name: string, unread: number | null = null, extras?: X): SidebarView & X {
	return { id, name, unread, ...(extras as X) };
}

export function group<V extends SidebarView>(id: string, name: string, views: V[]): SidebarGroup<V> {
	return { id, name, views };
}

/** The whole answer; `extras` go next to `groups` (mail: the `tiers` a "move to…" menu offers). */
export function sidebar<V extends SidebarView, X extends object = {}>(groups: SidebarGroup<V>[], extras?: X): Sidebar<V, X> {
	return { ...(extras as X), groups };
}
