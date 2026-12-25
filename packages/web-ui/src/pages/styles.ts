import { palette, TINT_COUNT, type Accent } from "../theme";

/** The stylesheet of the pages in an app's accent, with the colours every Coco page has (theme.ts). */
export function stylesheet(accent: Accent): string {
	const variables = (mode: "light" | "dark") =>
		Object.entries(palette(accent, mode))
			.map(([name, value]) => `--${name}:${value}`)
			.join(";");
	const tint = (name: string, i: number) => `.${name}{--tint:var(--tint-${i});--on-tint:var(--on-tint-${i})}`;
	return [
		`:root{${variables("light")}}`,
		`@media (prefers-color-scheme:dark){:root{${variables("dark")}}}`,
		// The four hues that mean something, and any of them for a name.
		...["green", "red", "blue", "yellow"].map(tint),
		...Array.from({ length: TINT_COUNT }, (_, i) => tint(`tint-${i}`, i)),
		RULES,
	].join("\n");
}

const RULES = String.raw`/* Phones first; 60rem is where the tabs become a sidebar, 72rem where a list and what is
   open in it fit beside each other. */
:root {
	color-scheme: light dark;
	--shadow: 0 1px 2px rgb(60 40 10 / 0.08);
	--lifted: 0 0.5rem 1.75rem rgb(60 40 10 / 0.16);
	--top: 4.25rem;
	--gap: 0.75rem;
}
@media (prefers-color-scheme: dark) {
	:root {
		--shadow: none;
		--lifted: 0 0.5rem 1.75rem rgb(0 0 0 / 0.5);
	}
}

* {
	box-sizing: border-box;
}
[hidden],
html:not(.js) .js {
	display: none !important;
}
html {
	scroll-padding: 5.5rem 0 7rem;
	-webkit-text-size-adjust: 100%;
}
body {
	margin: 0;
	min-height: 100dvh;
	background: var(--page);
	color: var(--ink);
	font: 0.9375rem/1.5 Inter, "Segoe UI Variable Text", "Segoe UI", system-ui, -apple-system, Roboto, sans-serif;
	overflow-wrap: anywhere;
	-webkit-tap-highlight-color: transparent;
}
a {
	color: var(--accent);
	text-underline-offset: 0.15em;
}
h1,
.title h2,
.list-head h2 {
	margin: 0;
	font-size: 1.625rem;
	line-height: 1.25;
	letter-spacing: -0.015em;
	text-wrap: balance;
}
h2 {
	margin: 0;
	font-size: 1.125rem;
	line-height: 1.3;
	letter-spacing: -0.01em;
}
h3 {
	margin: 1.25rem 0 0.4rem;
	font-size: 0.9375rem;
	line-height: 1.4;
}
h4 {
	margin: 0.9rem 0 0.35rem;
	font-size: 0.9375rem;
	font-weight: 600;
}
p {
	margin: 0.6rem 0;
}
b {
	font-weight: 650;
}
ul {
	margin: 0.5rem 0;
	padding-left: 1.25rem;
}
small,
.muted {
	color: var(--muted);
	font-size: 0.8125rem;
}
.icon {
	flex: none;
	display: block;
	fill: none;
	stroke: currentColor;
	stroke-width: 1.75;
	stroke-linecap: round;
	stroke-linejoin: round;
}
.prose {
	white-space: pre-wrap;
}
.code {
	font: 0.8125rem/1.6 ui-monospace, monospace;
}
:focus-visible {
	outline: 2px solid var(--accent);
	outline-offset: 2px;
}
.unseen {
	position: absolute;
	width: 1px;
	height: 1px;
	overflow: hidden;
	clip-path: inset(50%);
}
.skip {
	position: fixed;
	top: -5rem;
	left: 1rem;
	z-index: 9;
	padding: 0.6rem 1rem;
	border-radius: 0.625rem;
	background: var(--fill);
	color: var(--on-fill);
}
.skip:focus {
	top: 1rem;
}

/* ---------- Tones ---------- */
.neutral {
	--tint: var(--sunken);
	--on-tint: var(--ink);
}
.accent {
	--tint: var(--selected);
	--on-tint: var(--on-selected);
}

/* ---------- The frame of a phone ---------- */
.brand {
	display: flex;
	align-items: center;
	gap: 0.5rem;
	color: inherit;
	font-size: 1.1875rem;
	letter-spacing: -0.015em;
	text-decoration: none;
}
.brand b {
	font-weight: 750;
}
.sidebar {
	display: none;
}
.top {
	display: flex;
	flex-wrap: wrap;
	align-items: center;
	gap: 0.6rem 0.5rem;
	padding: calc(0.6rem + env(safe-area-inset-top)) 1rem 0.35rem;
}
.top .brand {
	margin-right: auto;
}
.top .search {
	display: none;
	order: 1;
	flex: 1 0 100%;
}
.top.searching .search {
	display: flex;
}
.top.searching .find {
	display: none;
}
.find {
	display: grid;
	place-items: center;
	width: 3rem;
	height: 3rem;
	color: var(--ink);
	border-radius: 50%;
}
main {
	padding: 0.75rem 1rem 8.5rem;
}
.tabs {
	position: fixed;
	inset: auto 0.75rem calc(0.6rem + env(safe-area-inset-bottom));
	z-index: 3;
	display: flex;
	background: var(--bar);
	border: 1px solid var(--divider);
	border-radius: 1.125rem;
	box-shadow: var(--lifted);
	padding: 0.4rem 0.35rem;
}
.tabs a {
	flex: 1;
	display: flex;
	flex-direction: column;
	align-items: center;
	gap: 0.15rem;
	color: var(--muted);
	font-size: 0.75rem;
	font-weight: 550;
	text-decoration: none;
}
.spot {
	position: relative;
	padding: 0.25rem 1.1rem;
	border-radius: 1rem;
}
.spot .count {
	position: absolute;
	top: -0.1rem;
	left: calc(50% + 0.35rem);
	min-width: 1.15rem;
	padding: 0 0.3rem;
	border-radius: 1rem;
	background: var(--fill);
	color: var(--on-fill);
	font-size: 0.6875rem;
	font-weight: 700;
	line-height: 1.15rem;
	text-align: center;
}
.tabs a[aria-current] {
	color: var(--accent);
	font-weight: 700;
}
.fab {
	position: fixed;
	right: 1rem;
	bottom: calc(5.9rem + env(safe-area-inset-bottom));
	z-index: 3;
	display: grid;
	place-items: center;
	width: 3.5rem;
	height: 3.5rem;
	border-radius: 1rem;
	background: var(--fill);
	color: var(--on-fill);
	box-shadow: var(--lifted);
}

/* ---------- The window: a sidebar where there is room ---------- */
@media (min-width: 60rem) {
	body.app {
		padding: var(--gap);
	}
	.window {
		display: grid;
		grid-template-columns: 15.5rem minmax(0, 1fr);
		min-height: calc(100dvh - 2 * var(--gap));
	}
	.sidebar {
		display: block;
	}
	.sidebar nav {
		position: sticky;
		top: 0;
		max-height: 100dvh;
		overflow-y: auto;
		padding: 1rem 0.75rem;
		display: flex;
		flex-direction: column;
		gap: 0.15rem;
	}
	.sidebar .brand {
		padding: 0 0.35rem;
		margin-bottom: 0.9rem;
	}
	.sidebar .button {
		margin: 0 0.15rem 1rem;
		padding-block: 0.7rem;
		justify-content: center;
		font-size: 1rem;
	}
	.place {
		display: flex;
		align-items: center;
		gap: 0.8rem;
		padding: 0.55rem 0.8rem;
		border-radius: 0.625rem;
		color: inherit;
		font-weight: 500;
		text-decoration: none;
	}
	.place span:nth-child(2) {
		flex: 1;
	}
	.place:hover {
		background: var(--sunken);
	}
	.place[aria-current] {
		background: var(--fill);
		color: var(--on-fill);
		font-weight: 650;
	}
	.place .count {
		font-weight: 650;
	}
	.group-name {
		margin: 0.9rem 0.15rem 0.3rem;
		padding: 1rem 0.65rem 0.25rem;
		border-top: 1px solid var(--divider);
		color: inherit;
		font-size: 0.875rem;
		font-weight: 600;
		text-decoration: none;
	}
	.group-name:hover,
	.group-name[aria-current] {
		color: var(--accent);
	}
	.stage {
		min-width: 0;
		display: flex;
		flex-direction: column;
	}
	.top,
	.top.searching {
		position: sticky;
		top: 0;
		z-index: 4;
		flex-wrap: nowrap;
		min-height: var(--top);
		padding: 0.7rem 1.75rem;
		background: var(--page);
	}
	.top .brand,
	.top .find,
	.tabs,
	.fab {
		display: none;
	}
	.top .search,
	.top.searching .search {
		display: flex;
		order: 0;
		flex: 0 1 26rem;
		margin-right: auto;
	}
	main {
		flex: 1;
		width: 100%;
		max-width: 68rem;
		padding: 1.75rem 1.75rem 4rem;
	}
	.full main {
		max-width: none;
		padding: 0;
	}
}

/* ---------- Pages ---------- */
.page-head {
	margin-bottom: 1.25rem;
}
.title {
	display: flex;
	flex-wrap: wrap;
	align-items: center;
	gap: 0.75rem 0.9rem;
}
.title ~ .pills {
	margin: 0.9rem 0;
	align-items: center;
}
.title ~ .actions {
	margin-top: 1rem;
}
.title > .words {
	flex: 1 1 14rem;
	min-width: 0;
}
.title > .words > .about {
	margin-top: 0.15rem;
	color: var(--muted);
}
.title > .avatar,
.title > .disc,
.title > .tile {
	align-self: flex-start;
}
/* A picture stays beside its name however long that is. */
.title:has(> .avatar, > .disc, > .tile) > .words {
	flex-basis: calc(100% - 5rem);
}
@media (min-width: 40rem) {
	.title:has(> .avatar, > .disc, > .tile) > .words {
		flex-basis: 14rem;
	}
}
.back {
	display: inline-flex;
	align-items: center;
	gap: 0.4rem;
	margin: 0 0 0.6rem -0.15rem;
	padding: 0.25rem 0.5rem 0.25rem 0.15rem;
	color: var(--muted);
	font-weight: 550;
	text-decoration: none;
	border-radius: 0.5rem;
}
.back:hover {
	color: var(--accent);
}
section {
	margin: 1.75rem 0;
}
section:first-child {
	margin-top: 0;
}
.heading {
	display: flex;
	align-items: center;
	flex-wrap: wrap;
	gap: 0.35rem 0.6rem;
	min-height: 2.25rem;
	margin-bottom: 0.6rem;
}
.heading .action {
	margin-left: auto;
}
.heading .count,
.tab-links .count {
	padding: 0.05rem 0.4rem;
	border-radius: 1rem;
	background: var(--sunken);
	color: var(--ink);
	font-size: 0.75rem;
	font-weight: 600;
}
.card + .columns,
.rows + .columns {
	margin-top: 1.75rem;
}
.columns > aside {
	margin-top: 1.75rem;
}
@media (min-width: 72rem) {
	.columns {
		display: grid;
		grid-template-columns: minmax(0, 1fr) 20rem;
		gap: 2rem;
	}
	.columns > aside {
		margin-top: 0;
	}
}

/* ---------- Cards and rows ---------- */
.card {
	margin: 0 0 0.75rem;
	background: var(--surface);
	border: 1px solid var(--divider);
	border-radius: 0.875rem;
	box-shadow: var(--shadow);
}
.pad {
	padding: 1rem 1.1rem;
}
.card > :first-child {
	margin-top: 0;
}
.card > :last-child {
	margin-bottom: 0;
}
.row {
	display: flex;
	align-items: flex-start;
	gap: 0.85rem;
	padding: 0.85rem 1.1rem;
	color: inherit;
	text-decoration: none;
}
.rows > * + * {
	border-top: 1px solid var(--divider);
}
.rows > :first-child {
	border-radius: 0.8rem 0.8rem 0 0;
}
.rows > :last-child {
	border-radius: 0 0 0.8rem 0.8rem;
}
.rows > :only-child {
	border-radius: 0.8rem;
}
.row > .avatar,
.row > .disc,
.row > .tile {
	align-self: flex-start;
}
.row > .words {
	flex: 1;
	min-width: 0;
	display: flex;
	flex-direction: column;
	gap: 0.1rem;
}
.row > .words > :not(b, .fold, .pills) {
	color: var(--muted);
	font-size: 0.875rem;
}
.row > .words > * + .actions {
	margin-top: 0.6rem;
}
.row > .words > .meta + .fold {
	margin: 0.2rem 0 0;
}
.row > .words > .pills {
	margin-top: 0.35rem;
}
.row > .icon {
	align-self: center;
	color: var(--muted);
}
a.row:hover,
a.card:hover {
	background: var(--page);
}
.tiles {
	display: grid;
	gap: 0.75rem;
	margin-bottom: 0.75rem;
}
.tiles > .card {
	margin: 0;
}
@media (min-width: 48rem) {
	.tiles {
		grid-template-columns: 1fr 1fr;
	}
}
a.card {
	display: block;
	color: inherit;
	text-decoration: none;
}

.tiles > .rows > :only-child {
	height: 100%;
	align-items: flex-start;
}
.card-head,
.opens > summary {
	display: flex;
	flex-wrap: wrap;
	align-items: flex-start;
	gap: 0.6rem 0.85rem;
}
.card-head > .words,
.opens > summary > .words {
	flex: 1 1 9rem;
	min-width: 0;
}
.card-head :is(h2, h3) {
	margin: 0;
}
.card-head:has(> .l) {
	align-items: center;
}
.card > .card-head + * {
	margin-top: 1rem;
}
.card > .card-head + .card-head {
	margin-top: 1rem;
	padding-top: 1rem;
	border-top: 1px solid var(--divider);
}
.opens > summary {
	flex-wrap: nowrap;
	padding: 0.95rem 1.1rem;
	border-radius: 0.8rem;
}
.opens:not([open]) > summary:hover {
	background: var(--page);
}
.opens > summary .pill {
	margin-top: 0.05rem;
}
.opens > summary > .icon {
	margin-top: 0.1rem;
	color: var(--muted);
	transition: transform 0.15s;
}
.opens[open] > summary > .icon {
	transform: rotate(180deg);
}
.opens > .pad {
	border-top: 1px solid var(--divider);
}
.opens > .pad > :first-child {
	margin-top: 0;
}
.opens .actions {
	margin-top: 1rem;
}
.columns > aside .opens > summary {
	flex-wrap: wrap;
}
/* Where there is little room, what stands at the end goes under the words, which then have the whole width. */
.columns > aside .opens > summary > .words {
	flex-basis: calc(100% - 6rem);
}
.columns > aside .opens > summary > .pill {
	order: 1;
	margin-left: 3.35rem;
}
@media (max-width: 40rem) {
	.opens > summary,
	.row:has(> .end button) {
		flex-wrap: wrap;
	}
	.opens > summary > .words {
		flex-basis: calc(100% - 6rem);
	}
	.row:has(> .end button) > .words {
		flex-basis: calc(100% - 3.5rem);
	}
	.opens > summary > .pill {
		order: 1;
	}
	.opens > summary > .pill,
	.row:has(> :is(.avatar, .disc, .tile)) > .end:has(button) {
		margin-left: 3.35rem;
	}
}
/* A day in more than one calendar */
.leaves {
	display: flex;
	flex-wrap: wrap;
	gap: 0.6rem;
}
.leaf {
	display: grid;
	justify-items: center;
	min-width: 6.25rem;
	padding: 0 0.6rem 0.4rem;
	border: 1px solid var(--divider);
	border-radius: 0.875rem;
	background: var(--page);
	line-height: 1.3;
	overflow: clip;
}
.leaf .month {
	justify-self: stretch;
	margin: 0 -0.6rem;
	padding: 0.25rem 0.6rem;
	background: var(--strip);
	font-size: 0.8125rem;
	font-weight: 600;
	text-align: center;
}
.leaf.main .month {
	background: var(--fill);
	color: var(--on-fill);
}
.leaf b {
	margin-top: 0.3rem;
	font-size: 1.75rem;
	line-height: 1.2;
}
.leaf .year {
	color: var(--muted);
	font-size: 0.8125rem;
}
.meta {
	display: flex;
	flex-wrap: wrap;
	align-items: center;
	gap: 0.15rem 0.9rem;
}
.day {
	margin: 0 0 1.5rem;
}
.day > :is(h2, h3) {
	margin: 0 0 0.6rem;
	font-size: 0.9375rem;
}

/* ---------- Labels and pictures ---------- */
.pills {
	display: flex;
	flex-wrap: wrap;
	align-items: center;
	gap: 0.35rem;
}
.pill {
	display: inline-flex;
	flex: none;
	align-items: center;
	max-width: 100%;
	gap: 0.3rem;
	padding: 0.15rem 0.55rem;
	border-radius: 0.5rem;
	background: var(--tint);
	color: var(--on-tint);
	font-size: 0.8125rem;
	font-weight: 600;
	line-height: 1.35;
}
.avatar {
	flex: none;
	display: grid;
	place-items: center;
	width: 2.5rem;
	height: 2.5rem;
	border-radius: 50%;
	background: var(--avatar);
	color: var(--on-avatar);
	font-size: 1rem;
	font-weight: 600;
	line-height: 1;
}
.avatar.s {
	width: 1.75rem;
	height: 1.75rem;
	font-size: 0.75rem;
}
.avatar.l {
	width: 3.5rem;
	height: 3.5rem;
	font-size: 1.375rem;
}
.disc {
	flex: none;
	display: block;
	width: 2.5rem;
	height: 2.5rem;
}
.disc.l {
	width: 3.5rem;
	height: 3.5rem;
}
.tile {
	flex: none;
	display: grid;
	place-items: center;
	width: 2.5rem;
	height: 2.5rem;
	border-radius: 0.7rem;
	background: var(--tint);
	color: var(--on-tint);
}
.tile.s {
	width: 1.75rem;
	height: 1.75rem;
	border-radius: 0.5rem;
}
.tile.l {
	width: 3.5rem;
	height: 3.5rem;
	border-radius: 0.95rem;
}

/* ---------- Buttons ---------- */
button,
summary {
	font: inherit;
	cursor: pointer;
}
.button {
	display: inline-flex;
	align-items: center;
	justify-content: center;
	gap: 0.5rem;
	min-height: 3rem;
	padding: 0.45rem 0.95rem;
	border: 1px solid var(--accent);
	border-radius: 0.6875rem;
	background: var(--surface);
	color: var(--accent);
	font-weight: 700;
	line-height: 1.3;
	text-align: center;
	text-decoration: none;
}
.button:hover {
	background: var(--selected);
	color: var(--on-selected);
}
.button.primary {
	background: var(--fill);
	border-color: var(--fill);
	color: var(--on-fill);
}
.button.primary:hover {
	background: var(--fill-hover);
	color: var(--on-fill);
}
/* Deletes for good: filled and without a line, so that a red accent can't blur the two (DESIGN.md). */
.button.danger {
	border-color: transparent;
	background: var(--danger-tint);
	color: var(--danger);
}
.button.danger:hover {
	border-color: var(--danger);
}
button.link {
	padding: 0.25rem 0.4rem;
	border: 0;
	border-radius: 0.4rem;
	background: none;
	color: var(--accent);
	font-weight: 700;
}
.actions {
	display: flex;
	flex-wrap: wrap;
	align-items: center;
	gap: 0.6rem;
}
.card > .meta,
.card > .meta + .facts,
.pad > .facts + .file,
.row > .words > .facts,
.card > .facts + .actions,
.card > .prose + .muted {
	margin-top: 0.75rem;
}
.card > * + .actions,
.folded > * + .actions {
	margin-top: 1rem;
}

/* ---------- Facts and text ---------- */
.facts {
	display: grid;
	grid-template-columns: repeat(auto-fit, minmax(min(100%, 14rem), 1fr));
	gap: 0.95rem 1.5rem;
	margin: 0;
}
.facts.long {
	grid-template-columns: 1fr;
}
.facts > div {
	display: grid;
	grid-template-columns: auto 1fr;
	column-gap: 0.75rem;
	align-content: start;
	min-width: 0;
}
.facts .icon {
	grid-row: span 2;
	margin-top: 0.15rem;
	color: var(--muted);
}
.facts dt {
	color: var(--muted);
	font-size: 0.8125rem;
}
.facts dd {
	margin: 0;
	font-weight: 550;
	white-space: pre-line;
}
.facts.long dd {
	font-weight: 400;
}
.facts dt:first-child,
.facts dt:first-child + dd {
	grid-column: 1 / -1;
}
.facts dd small {
	display: block;
	font-weight: 400;
}
.callout {
	display: flex;
	gap: 0.75rem;
	margin: 0 0 0.75rem;
	padding: 0.8rem 1rem;
	border-radius: 0.875rem;
	background: var(--tint);
	color: var(--on-tint);
}
.callout > .icon {
	margin-top: 0.1rem;
}
.callout > div {
	flex: 1;
	min-width: 0;
}
.callout b {
	display: block;
}
.file {
	display: flex;
	flex-wrap: wrap;
	align-items: center;
	gap: 0.6rem;
	margin: 0 0 0.75rem;
}
.file > a {
	flex: 1 1 12rem;
	display: flex;
	align-items: center;
	gap: 0.85rem;
	padding: 0.75rem 1rem 0.75rem 0.75rem;
	border: 1px solid var(--divider);
	border-radius: 0.75rem;
	background: var(--page);
	color: inherit;
	text-decoration: none;
}
.file > a:hover {
	border-color: var(--border);
}
.file .words {
	flex: 1;
	min-width: 0;
}
.file small {
	display: block;
}
.copyable,
.quote {
	margin: 0.4rem 0 0.75rem;
	padding: 0.7rem 0.75rem 0.7rem 0.95rem;
	border: 1px solid var(--divider);
	border-radius: 0.75rem;
	background: var(--page);
}
.copyable {
	display: flex;
	flex-wrap: wrap;
	align-items: flex-start;
	justify-content: flex-end;
	gap: 0.5rem 0.75rem;
}
.copyable .prose {
	flex: 1 1 14rem;
	min-width: 0;
}
.copyable .button {
	padding: 0.2rem 0.65rem;
	font-size: 0.8125rem;
}
.empty {
	display: flex;
	flex-direction: column;
	align-items: center;
	gap: 0.75rem;
	padding: 2.25rem 1.25rem;
	border: 1px dashed var(--divider);
	border-radius: 0.875rem;
	color: var(--muted);
	text-align: center;
	text-wrap: balance;
}
.empty p {
	margin: 0;
	max-width: 30rem;
}

.changes {
	display: grid;
	gap: 0.9rem;
}
.changes b {
	display: block;
	margin-bottom: 0.3rem;
	font-size: 0.875rem;
}
.sides {
	display: grid;
	gap: 0.5rem;
}
.sides > div {
	min-width: 0;
	padding: 0.5rem 0.8rem 0.6rem;
	border-radius: 0.625rem;
	background: var(--tint);
	color: var(--on-tint);
	font-size: 0.875rem;
}
.sides small {
	color: inherit;
	font-weight: 650;
}
@media (min-width: 40rem) {
	.sides:has(:nth-child(2)) {
		grid-template-columns: 1fr 1fr;
	}
}

/* ---------- Forms ---------- */
.field,
fieldset {
	display: block;
	margin: 0 0 1.15rem;
}
.field:last-child,
fieldset:last-child {
	margin-bottom: 0;
}
.label {
	display: block;
	margin-bottom: 0.35rem;
	padding: 0;
	font-size: 0.875rem;
	font-weight: 600;
}
.field > small,
fieldset > small {
	display: block;
	margin-top: 0.35rem;
}
input:not([type="checkbox"], [type="radio"], [type="hidden"]),
textarea,
select {
	display: block;
	width: 100%;
	min-width: 0;
	min-height: 3rem;
	padding: 0.6rem 0.85rem;
	/* Smaller and phones would zoom in. */
	font: inherit;
	font-size: 1rem;
	color: inherit;
	background: var(--surface);
	border: 1px solid var(--border);
	border-radius: 0.625rem;
}
input::placeholder {
	color: var(--muted);
	opacity: 1;
}
input:focus-visible,
textarea:focus-visible,
select:focus-visible {
	border-color: var(--accent);
	outline: 3px solid var(--selected);
	outline-offset: 0;
	box-shadow: 0 0 0 1px var(--accent);
}
@media (min-width: 60rem) {
	input:not([type="checkbox"], [type="radio"], [type="hidden"]),
	textarea,
	select {
		font-size: 0.9375rem;
	}
}
input[type="file"] {
	padding: 0.45rem;
	background: var(--page);
}
input::file-selector-button {
	margin-right: 0.75rem;
	padding: 0.4rem 0.8rem;
	border: 1px solid var(--divider);
	border-radius: 0.5rem;
	background: var(--surface);
	color: inherit;
	font: inherit;
	font-weight: 600;
	cursor: pointer;
}
textarea {
	line-height: 1.55;
	resize: vertical;
	field-sizing: content;
	min-height: 6em;
	min-height: calc(attr(rows type(<number>), 4) * 1.55em + 1.3rem);
	max-height: 75vh;
}
.pens {
	display: flex;
	flex-wrap: wrap;
	gap: 0.4rem;
	margin-top: 0.5rem;
}
/* Words the writer marked */
mark {
	background: none;
	color: inherit;
}
mark.hl {
	padding: 0.05em 0.15em;
	border-radius: 0.2em;
	background: var(--tint-3);
	color: var(--on-tint-3);
	box-decoration-break: clone;
}
mark.ul {
	text-decoration: underline 2px var(--accent);
	text-underline-offset: 0.2em;
}
mark.circle {
	padding: 0 0.3em;
	border: 1.5px solid var(--accent);
	border-radius: 1em;
	box-decoration-break: clone;
}
mark.b {
	font-weight: 700;
}
textarea[data-line] {
	min-height: 3rem;
	overflow: hidden;
	resize: none;
}
.select {
	position: relative;
	display: block;
}
.select select {
	appearance: none;
	padding-right: 2.5rem;
}
.select .icon {
	position: absolute;
	right: 0.8rem;
	top: calc(50% - 9px);
	color: var(--muted);
	pointer-events: none;
}
fieldset {
	min-width: 0;
	padding: 0;
	border: 0;
}
.beside {
	display: grid;
	grid-template-columns: repeat(auto-fit, minmax(min(100%, 11rem), 1fr));
	gap: 1.15rem 1rem;
	margin: 0 0 1.15rem;
}
.beside > .field {
	margin: 0;
}
.beside:last-child {
	margin-bottom: 0;
}
.links > div {
	display: grid;
	grid-template-columns: minmax(0, 1fr) minmax(0, 2fr);
	gap: 0.6rem;
	margin-bottom: 0.6rem;
}
.links .select {
	grid-column: 1 / -1;
}

/* A few short answers */
.chip-choice > div {
	display: flex;
	flex-wrap: wrap;
	gap: 0.5rem;
}
.chip-choice.even > div {
	display: grid;
	grid-template-columns: repeat(auto-fill, minmax(4.75rem, 1fr));
}
.chip-choice label {
	position: relative;
	display: grid;
}
.chip-choice input {
	position: absolute;
	inset: 0;
	width: 100%;
	height: 100%;
	margin: 0;
	opacity: 0;
	cursor: pointer;
}
.chip-choice span {
	display: grid;
	place-items: center;
	min-height: 2.75rem;
	padding: 0.35rem 0.85rem;
	border: 1px solid var(--border);
	border-radius: 0.625rem;
	font-weight: 550;
	text-align: center;
}
.chip-choice.even span {
	padding-inline: 0.25rem;
	white-space: nowrap;
}
.chip-choice input:hover + span {
	border-color: var(--accent);
}
.chip-choice input:checked + span {
	border-color: var(--fill);
	background: var(--fill);
	color: var(--on-fill);
	font-weight: 650;
}
.chip-choice input:focus-visible + span {
	outline: 2px solid var(--accent);
	outline-offset: 2px;
}
.card:not(:has(.reveals:checked)) .revealed {
	display: none;
}
.revealed {
	margin-bottom: 1.15rem;
}
html.js [data-saves] .form-end {
	display: none;
}
.saved {
	min-height: 1.5em;
	margin: 0.4rem 0 0;
	color: var(--muted);
	font-size: 0.8125rem;
	text-align: end;
}
/* Answers with what they mean */
.option {
	position: relative;
	display: flex;
	align-items: flex-start;
	gap: 0.8rem;
	margin-bottom: 0.5rem;
	padding: 0.7rem 0.9rem;
	border: 1px solid var(--divider);
	border-radius: 0.75rem;
	cursor: pointer;
}
.options.flow .option {
	vertical-align: top;
	display: inline-flex;
	width: auto;
	margin: 0 6px 6px 0;
}
.option:last-child {
	margin-bottom: 0;
}
.option:hover {
	border-color: var(--border);
}
.option b {
	display: block;
	font-weight: 600;
}
.option small {
	display: block;
}
.option input {
	appearance: none;
	flex: none;
	display: grid;
	place-items: center;
	width: 1.25rem;
	height: 1.25rem;
	margin: 0.1rem 0 0;
	border: 1.5px solid var(--border);
	border-radius: 0.375rem;
	background: var(--surface);
	cursor: pointer;
}
.option input[type="radio"] {
	border-radius: 50%;
}
.option input:checked {
	border-color: var(--accent);
	background: var(--fill);
}
.option input:checked::after {
	content: "";
	width: 0.32rem;
	height: 0.6rem;
	margin-top: -0.12rem;
	border: solid var(--on-fill);
	border-width: 0 2px 2px 0;
	transform: rotate(45deg);
}
.option input[type="radio"]:checked::after {
	width: 0.5rem;
	height: 0.5rem;
	margin: 0;
	border: 0;
	border-radius: 50%;
	background: var(--on-fill);
	transform: none;
}
.options:not(.switches) .option:has(:checked) {
	border-color: var(--accent);
	background: var(--selected);
	color: var(--on-selected);
}
.options:not(.switches) .option:has(:checked) small {
	color: inherit;
}
.switches .option {
	flex-direction: row-reverse;
	justify-content: space-between;
	margin: 0;
	padding: 0.8rem 0;
	border: 0;
	border-radius: 0;
}
.switches .option + .option {
	border-top: 1px solid var(--divider);
}
.switches legend + .option {
	padding-top: 0;
}
.switches .option:last-child {
	padding-bottom: 0;
}
.switches .option input {
	display: block;
	position: relative;
	width: 2.75rem;
	height: 1.6rem;
	border-radius: 1rem;
	background: var(--sunken);
	transition: background 0.15s;
}
.switches .option input::after,
.switches .option input:checked::after {
	content: "";
	position: absolute;
	top: 50%;
	left: 0.2rem;
	width: 0.95rem;
	height: 0.95rem;
	margin: 0;
	border: 0;
	border-radius: 50%;
	background: var(--border);
	transform: translateY(-50%);
	transition: left 0.15s;
}
.switches .option input:checked::after {
	left: calc(100% - 1.3rem);
	width: 1.1rem;
	height: 1.1rem;
	background: var(--on-fill);
}

/* Fields that one answer needs, under it */
.inside {
	margin: 0.15rem 0 0.9rem 0.6rem;
	padding: 0.35rem 0 0.35rem 1rem;
	border-left: 2px solid var(--divider);
}
.option:not(:has(:checked)) + .inside,
.field:not(:has([data-inside]:checked)) + .inside {
	display: none;
}
.field + .inside {
	margin-top: -0.25rem;
}
.pictures {
	display: flex;
	flex-wrap: wrap;
	gap: 0.45rem;
}
.pictures label {
	position: relative;
	padding: 0.25rem;
	border: 2px solid transparent;
	border-radius: 0.875rem;
	cursor: pointer;
}
.pictures label:hover {
	background: var(--sunken);
}
.pictures label:has(:checked) {
	border-color: var(--accent);
	background: var(--selected);
}
.pictures label:has(:focus-visible) {
	outline: 2px solid var(--accent);
	outline-offset: 2px;
}

/* Fields that belong together, with what they are for beside them */
.group > .what {
	margin-bottom: 0.75rem;
}
.group > .what p {
	margin: 0.25rem 0 0;
	color: var(--muted);
	font-size: 0.875rem;
}
.group > .card {
	margin: 0;
	padding: 1.15rem;
}
.group {
	margin: 0 0 1.75rem;
}
.form + .group {
	margin-top: 1.75rem;
}
.form-end {
	margin-top: 1.25rem;
}
@media (min-width: 60rem) {
	.group {
		display: grid;
		grid-template-columns: minmax(0, 15rem) minmax(0, 1fr);
		gap: 2rem;
		padding-top: 1.75rem;
		border-top: 1px solid var(--divider);
	}
	.page-head + .group,
	.page-head + form > .group:first-of-type {
		padding-top: 0.5rem;
		border-top: 0;
	}
	.form:has(> .group) > .form-end {
		margin-left: 17rem;
	}
}
.refused {
	display: flex;
	gap: 0.7rem;
	margin: 0 0 1rem;
	padding: 0.75rem 1rem;
	border-radius: 0.75rem;
	background: var(--tint-1);
	color: var(--on-tint-1);
	font-weight: 600;
	outline: none;
}
.restored {
	display: flex;
	flex-wrap: wrap;
	align-items: center;
	gap: 0.6rem;
	margin: 0.6rem 0;
	padding: 0.6rem 0.9rem;
	border-radius: 0.75rem;
	background: var(--tint-3);
	color: var(--on-tint-3);
}
.restored span {
	flex: 1 1 12rem;
}
.search {
	display: flex;
	align-items: center;
	border: 1px solid var(--divider);
	border-radius: 0.75rem;
	background: var(--surface);
}
.search:focus-within {
	border-color: var(--accent);
	box-shadow: 0 0 0 3px var(--selected);
}
.search button {
	display: grid;
	place-items: center;
	padding: 0 0.35rem 0 0.8rem;
	align-self: stretch;
	border: 0;
	background: none;
	color: var(--ink);
	border-radius: 0.75rem;
}
.search input:not(#_) {
	border: 0;
	background: none;
	padding-left: 0.35rem;
	outline: none;
	box-shadow: none;
}

/* ---------- What opens in place ---------- */
summary {
	list-style: none;
}
summary::-webkit-details-marker {
	display: none;
}
.fold {
	margin: 0.75rem 0;
}
.fold > summary:not(.button) {
	display: inline-flex;
	align-items: center;
	gap: 0.4rem;
	padding: 0.2rem 0;
	color: var(--accent);
	font-weight: 600;
	border-radius: 0.4rem;
}
.fold > summary > .icon:last-child {
	transition: transform 0.15s;
}
.fold[open] > summary:not(.button) > .icon:last-child {
	transform: rotate(180deg);
}
.folded {
	margin-top: 0.75rem;
}
.rows > .fold {
	margin: 0;
	padding: 0.7rem 1.1rem;
}
.rows > .fold > summary:not(.button) {
	display: flex;
	color: inherit;
	font-weight: 400;
}
.rows > .fold > summary > span:not(.pill) {
	flex: 1;
}
.rows > .fold > summary > .icon {
	color: var(--muted);
}
.menu {
	position: relative;
}
.menu > .card {
	position: absolute;
	top: calc(100% + 0.4rem);
	left: 0;
	z-index: 5;
	width: max-content;
	min-width: 14rem;
	max-width: min(22rem, calc(100vw - 2rem));
	margin: 0;
	padding: 0.4rem;
	box-shadow: var(--lifted);
}
.menu.end > .card {
	left: auto;
	right: 0;
}
/* Set by the script when there is no room to the right of the button. */
.menu.flip > .card {
	left: auto;
	right: 0;
}
.menu form:not([data-logout]) {
	padding: 0.6rem;
}
.menu > .face {
	border-radius: 50%;
}
.who {
	margin: 0;
	padding: 0.5rem 0.7rem 0.6rem;
	color: var(--muted);
	border-bottom: 1px solid var(--divider);
	margin-bottom: 0.4rem;
}
.who b {
	color: var(--ink);
}
.menu-item {
	display: flex;
	align-items: center;
	gap: 0.75rem;
	width: 100%;
	padding: 0.6rem 0.7rem;
	border: 0;
	border-radius: 0.55rem;
	background: none;
	color: inherit;
	font-weight: 500;
	text-align: left;
	text-decoration: none;
}
.menu-item:hover {
	background: var(--page);
}

/* ---------- What the last change says ---------- */
.toast {
	position: fixed;
	left: 50%;
	bottom: calc(5.75rem + env(safe-area-inset-bottom));
	z-index: 6;
	display: flex;
	align-items: center;
	gap: 0.7rem;
	width: max-content;
	max-width: min(36rem, calc(100vw - 2rem));
	padding: 0.65rem 0.8rem 0.65rem 0.9rem;
	border: 1px solid var(--divider);
	border-radius: 0.875rem;
	background: var(--surface);
	box-shadow: var(--lifted);
	transform: translateX(-50%);
}
.sign {
	flex: none;
	display: grid;
	place-items: center;
	width: 1.6rem;
	height: 1.6rem;
	border-radius: 50%;
	background: var(--on-tint-0);
	color: var(--surface);
}
.toast.error .sign {
	background: var(--danger);
}
.says {
	flex: 1;
	font-weight: 550;
}
.toast > a {
	display: grid;
	place-items: center;
	padding: 0.35rem;
	color: var(--muted);
	border-radius: 0.5rem;
}
@media (min-width: 60rem) {
	.toast {
		left: calc(50% + 7.75rem);
		bottom: 1.75rem;
	}
}

/* ---------- Lists ---------- */
.list-head > :is(h1, h2) {
	margin-bottom: 0.35rem;
}
.tab-links {
	display: flex;
	flex-wrap: wrap;
	gap: 0 0.8rem;
	margin-bottom: 0.9rem;
	border-bottom: 1px solid var(--divider);
}
.tab-links a {
	display: flex;
	align-items: center;
	gap: 0.3rem;
	margin-bottom: -1px;
	padding: 0.5rem 0.1rem;
	border-bottom: 2.5px solid transparent;
	color: var(--muted);
	font-size: 0.875rem;
	font-weight: 600;
	text-decoration: none;
}
.tab-links a:hover {
	color: var(--ink);
}
.tab-links a[aria-current] {
	border-color: var(--accent);
	color: var(--accent);
}
.chips {
	display: flex;
	flex-wrap: wrap;
	gap: 0.5rem;
	margin-bottom: 1.1rem;
}
.chips a {
	padding: 0.35rem 0.85rem;
	border: 1px solid var(--divider);
	border-radius: 0.625rem;
	background: var(--surface);
	color: inherit;
	font-weight: 550;
	text-decoration: none;
}
.chips a:hover {
	border-color: var(--border);
}
.chips a[aria-current] {
	border-color: var(--accent);
	background: var(--selected);
	color: var(--on-selected);
	font-weight: 650;
}
.pick-list {
	list-style: none;
	margin: 0;
	padding: 0;
}
.pick-item {
	position: relative;
	display: flex;
	margin-bottom: 0.6rem;
	border: 1px solid var(--divider);
	border-radius: 0.875rem;
	background: var(--surface);
	box-shadow: var(--shadow);
}
.pick-item > a {
	flex: 1;
	min-width: 0;
	display: grid;
	grid-template-columns: minmax(0, 1fr) auto;
	align-content: start;
	gap: 0.1rem 0.75rem;
	padding: 0.85rem 1rem 0.85rem 0.75rem;
	border-radius: 0.8rem;
	color: inherit;
	text-decoration: none;
	-webkit-touch-callout: none;
}
/* A date of two lines stands beside the title and the line under it, so that it leaves no gap between them. */
.pick-item > a > * {
	grid-column: 1 / -1;
}
.pick-item .first {
	display: contents;
	line-height: 1.35;
}
.pick-item .first b,
.pick-item .first + * {
	grid-column: 1;
	min-width: 0;
}
.pick-item time {
	grid-column: 2;
	grid-row: 1 / span 2;
	color: var(--muted);
	font-size: 0.8125rem;
	text-align: right;
}
.pick-item time span {
	display: block;
}
.pick-item .pills {
	margin-top: 0.35rem;
}
.pick {
	position: relative;
	padding: 0.95rem 0 0.95rem 1rem;
	cursor: pointer;
}
.pick input {
	position: absolute;
	inset: 0;
	width: 100%;
	height: 100%;
	margin: 0;
	opacity: 0;
	cursor: pointer;
}
.tick {
	position: absolute;
	top: 0.95rem;
	left: 1rem;
	display: grid;
	place-items: center;
	width: 2.5rem;
	height: 2.5rem;
	border: 2px solid var(--border);
	border-radius: 50%;
	background: var(--surface);
	color: transparent;
	opacity: 0;
	pointer-events: none;
}
.pick input:checked ~ .tick {
	border-color: var(--accent);
	background: var(--fill);
	color: var(--on-fill);
}
.pick input:focus-visible ~ .tick {
	outline: 2px solid var(--accent);
	outline-offset: 2px;
}
/* The circle takes the place of the letter when it is of use: near the pointer, and everywhere once something is ticked. */
.pick input:focus-visible ~ .tick,
body:has(.pick input:checked) .tick {
	opacity: 1;
}
@media (hover: hover) {
	.pick:hover .tick {
		opacity: 1;
	}
	.pick-item:hover {
		background: var(--page);
	}
}
/* Paler than the accent's own tint, so that pills stay visible on it (as on Android). */
.pick-item:has(:checked) {
	border-color: var(--accent);
	background: color-mix(in srgb, var(--selected) 55%, var(--surface));
}
/* A block of items under one name */
.pick-group {
	margin: 0 0 1rem;
	border: 1px solid var(--divider);
	border-radius: 0.875rem;
	background: var(--surface);
	overflow: clip;
}
.pick-group > :is(h2, h3) {
	margin: 0;
	padding: 0.45rem 1rem;
	border-bottom: 1px solid var(--divider);
	background: var(--strip);
	color: var(--muted);
	font-size: 0.8125rem;
	font-weight: 600;
	letter-spacing: 0;
}
.pick-group .pick-item {
	margin: 0;
	border-width: 0;
	border-radius: 0;
	box-shadow: none;
}
.pick-group .pick-item + .pick-item {
	border-top-width: 1px;
}
.list-head:has(+ .pick-group) {
	margin-bottom: 0.75rem;
}
.pick-group .pick-item > a {
	border-radius: 0;
}
.pick-group .pick-item > a:focus-visible {
	outline-offset: -3px;
}
.toggle {
	flex: none;
}
.toggle button {
	display: grid;
	place-items: center;
	width: 3rem;
	height: 3rem;
	padding: 0;
	border: 0;
	border-radius: 0.625rem;
	background: none;
	color: var(--muted);
}
.toggle button:hover {
	background: var(--sunken);
}
.toggle [aria-pressed="true"] {
	color: var(--dot-3);
}
.toggle [aria-pressed="true"] .icon {
	fill: currentColor;
}
.toggle [aria-pressed="false"] .icon {
	fill: none;
}
/* With something to press before it there is less room: a name keeps the whole line then, and the time goes under it. */
.pick-item > .toggle ~ a {
	container-type: inline-size;
}
@container (max-width: 15rem) {
	.pick-item > .toggle ~ a .first :is(b, time) {
		grid-column: 1 / -1;
		grid-row: auto;
		text-align: start;
	}
}
.pick-item > .toggle {
	margin: 0.7rem -0.75rem 0 0.35rem;
}
.more {
	text-align: center;
}

/* What to do with the ticked ones, in place of the tabs */
.chosen {
	display: none;
}
body:has(.pick input:checked) .chosen {
	position: fixed;
	inset: auto 0 0;
	z-index: 4;
	display: block;
	padding: 0.35rem 0.5rem calc(0.45rem + env(safe-area-inset-bottom));
	border-top: 1px solid var(--divider);
	background: var(--surface);
	box-shadow: var(--lifted);
}
.chosen .which {
	display: flex;
	align-items: center;
	gap: 0.35rem;
	padding: 0 0.35rem;
	font-weight: 650;
}
.which a {
	display: grid;
	place-items: center;
	min-width: 3rem;
	min-height: 3rem;
	color: inherit;
	border-radius: 0.6rem;
	text-decoration: none;
}
.which [data-all] {
	margin-left: auto;
	padding: 0 0.7rem;
	color: var(--accent);
	font-weight: 700;
}
.chosen .what {
	display: flex;
}
.chosen .what > button,
.up > summary {
	flex: 1;
	display: flex;
	flex-direction: column;
	align-items: center;
	gap: 0.2rem;
	width: 100%;
	padding: 0.4rem 0.2rem;
	border: 0;
	border-radius: 0.6rem;
	background: none;
	color: var(--ink);
	font-size: 0.8125rem;
	font-weight: 600;
}
.up {
	flex: 1;
}
.chosen .what > button:hover,
.up > summary:hover,
.up[open] > summary {
	background: var(--selected);
	color: var(--on-selected);
}
.up > .card {
	position: absolute;
	right: 0.5rem;
	bottom: calc(100% + 0.5rem);
	width: min(22rem, calc(100vw - 1rem));
	margin: 0;
	box-shadow: var(--lifted);
}
.up > .card .button {
	width: 100%;
}
.up > .card hr {
	margin: 1rem 0;
	border: 0;
	border-top: 1px solid var(--divider);
}
@media (max-width: 59.99rem) {
	body:has(.pick input:checked) :is(.tabs, .fab) {
		display: none;
	}
}

/* A list beside what is open in it */
.split.open > .list-pane,
.split:not(.open) > .detail {
	display: none;
}
@media (min-width: 60rem) {
	.list-pane,
	.detail {
		padding: 1.5rem 1.75rem 4rem;
	}
	body:has(.pick input:checked) .chosen {
		inset: auto auto 1.75rem calc(50% + 7.75rem);
		width: 26rem;
		border: 1px solid var(--divider);
		border-radius: 0.875rem;
		transform: translateX(-50%);
	}
}
@media (min-width: 72rem) {
	.split {
		display: grid;
		grid-template-columns: minmax(20rem, 24rem) minmax(0, 1fr);
	}
	.split.open > .list-pane,
	.split:not(.open) > .detail {
		display: block;
	}
	.split > .list-pane {
		position: sticky;
		top: var(--top);
		align-self: start;
		height: calc(100dvh - var(--top) - 2 * var(--gap));
		overflow-y: auto;
		padding: 0;
		border-right: 1px solid var(--divider);
		scrollbar-width: thin;
	}
	.split > .detail {
		max-width: 60rem;
		min-height: calc(100dvh - var(--top) - 2 * var(--gap));
	}
	.split .back {
		display: none;
	}
	.split .list-head {
		padding: 1.25rem 1.1rem 0;
	}
	.split .tab-links {
		column-gap: 0.45rem;
		margin: 0;
	}
	.split .pick-item {
		margin: 0;
		border-width: 0 0 1px;
		border-radius: 0;
		background: none;
		box-shadow: none;
	}
	.split .pick-item > a {
		border-radius: 0;
	}
	.split .pick-item > a:focus-visible {
		outline-offset: -3px;
	}
	.split .pick-item:hover {
		background: var(--page);
	}
	.split .pick-item.open {
		background: var(--page);
		box-shadow: inset 3px 0 var(--accent);
	}
	.split .pick-group {
		margin: 0 1rem 1rem;
	}
	.split .pick-group .pick-item {
		border-width: 0;
	}
	.split .pick-group .pick-item + .pick-item {
		border-top-width: 1px;
	}
	.split .pick-item:has(:checked) {
		background: color-mix(in srgb, var(--selected) 55%, var(--surface));
	}
	body:has(.pick input:checked) .split > .list-pane > .chosen {
		position: sticky;
		inset: auto 0 0;
		width: auto;
		border-width: 1px 0 0;
		border-radius: 0;
		transform: none;
	}
	.split .empty {
		margin: 1.1rem;
	}
}

/* An empty list has nothing to show beside it. */
@media (min-width: 72rem) {
	.split.alone {
		display: block;
	}
	.split.alone > .list-pane {
		position: static;
		width: auto;
		height: auto;
		max-height: none;
		border: 0;
	}
}

/* ---------- Signing in, and pages for someone who isn't ---------- */
.signin main {
	display: grid;
	place-items: center;
	max-width: none;
	min-height: 100dvh;
	padding: 1.5rem 1rem;
}
.signin form {
	width: min(25rem, 100%);
	margin: 0;
	padding: 2rem 1.75rem 1.75rem;
	border-radius: 1.125rem;
}
.signin .icon {
	margin: 0 auto 0.75rem;
}
.signin h1,
.signin .about {
	text-align: center;
}
.signin .about {
	margin: 0.25rem 0 1.5rem;
	color: var(--muted);
}
.signin .button {
	width: 100%;
	margin-top: 1.5rem;
	font-size: 1rem;
}
.outside {
	max-width: 44rem;
	margin: 0 auto;
	padding: 1.25rem 1rem;
}
.outside main {
	padding: 1.75rem 0;
}
`;
