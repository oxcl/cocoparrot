import { palette, TINT_COUNT, type Accent } from "./theme";

const variables = (vars: Record<string, string>) =>
	Object.entries(vars)
		.map(([k, v]) => `--${k}:${v}`)
		.join(";");

const tintClasses = Array.from({ length: TINT_COUNT }, (_, i) => `.tint-${i}{--bg:var(--tint-${i});--fg:var(--on-tint-${i});--dot:var(--dot-${i})}`).join("\n");

/** The one stylesheet of the suite's web pages, in an app's accent. Light and dark follow the browser. */
export const stylesheet = (accent: Accent) => `:root{color-scheme:light dark;${variables(palette(accent, "light"))}}
@media (prefers-color-scheme:dark){:root{${variables(palette(accent, "dark"))}}}
${tintClasses}
${RULES}`;

// Widths: from 1080px the sidebar is always there; from 720px a list and what it opens are side by side.
const RULES = `
@font-face{font-family:Inter;src:url(inter.woff2) format("woff2");font-weight:100 900;font-display:swap}
@font-face{font-family:Newsreader;src:url(newsreader.woff2) format("woff2");font-weight:200 800;font-display:swap}
*,*::before,*::after{box-sizing:border-box}
html{font:400 100%/1.45 Inter,"Segoe UI Variable Text","Segoe UI",system-ui,-apple-system,Roboto,sans-serif;-webkit-text-size-adjust:100%;line-height:1.5}
body{margin:0;min-height:100dvh;background:var(--page);color:var(--ink);font-size:.9375rem;accent-color:var(--accent)}
h1,h2,h3,p{margin:0}
h1{font-size:1.25rem;line-height:1.3;font-weight:700}
h2{font-size:1.0625rem;line-height:1.35;font-weight:700}
h3{font-size:.8125rem;font-weight:600}
h1,h2,b,code,.wrap{overflow-wrap:anywhere}
h1,h2{font-weight:600}
a{color:var(--on-selected)}
[hidden]{display:none!important}
:focus-visible{outline:2px solid var(--accent);outline-offset:2px}
.icon{width:1.25rem;height:1.25rem;flex:none;fill:none;stroke:currentColor;stroke-width:1.75;stroke-linecap:round;stroke-linejoin:round}
.icon.filled{fill:currentColor}
.muted{color:var(--muted)}
.small{font-size:.8125rem}
.error{color:var(--danger)}
.stack{display:flex;flex-direction:column;gap:14px}
.actions{display:flex;flex-wrap:wrap;gap:8px;align-items:center}
.actions.end{justify-content:flex-end}
.actions form{display:contents}

/* Brand */
.brand{display:inline-flex;align-items:center;gap:10px;color:var(--ink);text-decoration:none;font-weight:600;font-size:1.125rem;letter-spacing:-.01em;border-radius:8px}
.brand .icon{width:1.625rem;height:1.625rem}

/* Buttons */
.btn{display:inline-flex;align-items:center;justify-content:center;gap:8px;min-height:2.5rem;padding:7px 16px;border:1px solid var(--border);border-radius:99px;background:none;color:var(--ink);font:inherit;font-weight:500;text-decoration:none;cursor:pointer;padding-inline:18px}
.btn:hover{background:var(--sunken)}
.btn.primary{background:var(--fill);border-color:var(--fill);color:var(--on-fill)}
.btn.primary:hover{background:var(--fill-hover);border-color:var(--fill-hover)}
.btn.secondary{border-color:var(--border);color:var(--ink)}
.btn.secondary:hover{background:var(--sunken)}
.btn.danger{border-color:transparent;background:var(--danger-tint);color:var(--danger)}
.btn.danger:hover{border-color:var(--danger)}
.icon-btn{display:inline-flex;align-items:center;justify-content:center;width:2.5rem;height:2.5rem;flex:none;padding:0;border:0;border-radius:50%;background:none;color:var(--ink);cursor:pointer;text-decoration:none}
.icon-btn:hover{background:var(--sunken)}
.icon-btn .filled{color:var(--accent)}

/* Fields */
input,textarea,select{font:inherit;color:inherit}
.field{display:flex;flex-direction:column;gap:5px;min-width:0}
.field>span{font-size:.8125rem;font-weight:500}
.input{width:100%;min-height:2.5rem;padding:8px 12px;border:1px solid var(--border);border-radius:14px;background:var(--surface);border-color:var(--border);padding-inline:14px}
.input::placeholder{color:var(--muted);opacity:1}
.input:focus-visible{outline-offset:-1px;border-color:var(--accent)}
textarea.input{display:block;resize:vertical;field-sizing:content;max-height:40dvh}
input[type=checkbox]{width:1.125rem;height:1.125rem;margin:0;flex:none}
.check{display:inline-flex;align-items:center;gap:8px;cursor:pointer}
.search{position:relative;flex:1;max-width:26rem}
.search .icon{position:absolute;left:12px;top:0;bottom:0;margin:auto;color:var(--muted);pointer-events:none}
.search .input{padding-left:2.625rem;border-radius:99px}

/* Small things */
.pill{display:inline-block;padding:1px 8px;border-radius:99px;background:var(--bg,var(--sunken));color:var(--fg,var(--muted));font-size:.75rem;line-height:1.5;font-weight:500;overflow-wrap:anywhere}
.dot{width:.625rem;height:.625rem;flex:none;border-radius:50%;border:2px solid var(--dot);background:var(--dot)}
.dot.hollow{background:none}
.avatar{display:inline-flex;align-items:center;justify-content:center;width:2.5rem;height:2.5rem;flex:none;border-radius:50%;background:var(--avatar);color:var(--on-avatar);font-weight:600;font-size:.875rem;text-transform:uppercase}
.unread-mark{display:inline-block;min-width:.5rem;height:.5rem;border-radius:99px;background:var(--fill);color:var(--on-fill);font-size:.75rem;font-weight:700;text-align:center}
.unread-mark.count{height:auto;min-width:1.375rem;padding:1px 6px;line-height:1.5;font-weight:600}
time{white-space:nowrap}
code{font:500 .875em/1.5 ui-monospace,SFMono-Regular,Menlo,Consolas,monospace;background:var(--sunken);padding:2px 6px;border-radius:6px}
code.secret{display:block;padding:12px;border:1px dashed var(--border);border-radius:10px;white-space:pre-wrap;user-select:all}
code,.box{border-radius:7px}

/* App shell */
.shell{display:grid;grid-template-columns:var(--side,15.5rem) minmax(0,1fr);height:100dvh}
.side{display:flex;flex-direction:column;gap:16px;padding:18px 12px;overflow-y:auto;border-inline-end:1px solid var(--divider)}
.side>.brand{margin:0 6px}
.side>.btn{margin:0 2px;min-height:2.75rem}
.nav-group{display:flex;flex-direction:column;gap:2px}
.nav-group+.nav-group{margin-top:14px;padding-top:0;border-top:0}
.nav-group h3{padding:2px 12px 6px;font-weight:500;color:var(--muted)}
.nav-group>p{padding:2px 12px}
.nav-item{display:flex;align-items:center;gap:12px;width:100%;min-height:2.25rem;padding:5px 12px;border:0;border-radius:12px;background:none;color:var(--ink);font:inherit;text-align:start;text-decoration:none;cursor:pointer}
.nav-item>span:nth-child(2){flex:1;min-width:0;overflow-wrap:anywhere}
.nav-item:hover{background:var(--sunken)}
.nav-item[aria-current]{background:var(--sunken);color:var(--ink);font-weight:500}
.nav-item[aria-current] small{color:var(--muted)}
.nav-item[aria-current] .dot{border-color:var(--dot);background:var(--dot)}
.nav-item .dot{margin:0 5px}
.nav-item small{display:block;font-size:.75rem;font-weight:400;color:var(--muted)}
.nav-item .count{font-size:.8125rem;font-weight:500;color:var(--muted)}
.nav-item[aria-current] .dot.hollow{background:none}
.nav-item>.icon{color:var(--muted)}
.nav-item[aria-current]>.icon{color:var(--ink)}
.main{display:flex;flex-direction:column;min-width:0;overflow:hidden}
.topbar{display:flex;align-items:center;gap:8px;padding:14px 14px 8px}
.topbar>.menu,.topbar>.who{margin-inline-start:auto}
.topbar>.brand,.nav-toggle{display:none}
.nav-toggle>summary{list-style:none}
.nav-toggle>summary::-webkit-details-marker{display:none}
.fab,.topbar>.top-action{display:none}
.scrim{position:fixed;inset:0;z-index:20;display:flex;padding:16px;overflow-y:auto;background:rgb(20 16 10/.5)}
.panes{flex:1;min-height:0;display:grid;grid-template-columns:var(--list,minmax(17rem,23.5rem)) minmax(0,1fr)}
.pane{container-type:inline-size;min-width:0;min-height:0;display:flex;flex-direction:column;overflow-y:auto}
.pane+.pane{margin:0;border:0;border-radius:0;background:var(--page);border-inline-start:1px solid var(--divider)}
.page{flex:1;min-height:0;overflow-y:auto;background:var(--page);padding:22px 20px 40px}
.page>*{max-width:50rem;margin-inline:auto}
.page>*+*{margin-top:16px}
.page>.card+h2{margin-top:28px}
.page>h1{font-size:2rem;margin-bottom:6px}
.list{flex:1 0 auto;display:flex;flex-direction:column;position:relative}

/* Menu: <details class="menu"> */
.menu{position:relative}
.menu>summary{list-style:none;cursor:pointer;border-radius:50%;display:flex}
.menu>summary::-webkit-details-marker{display:none}
.menu>div{position:absolute;inset-inline-end:0;top:calc(100% + 6px);z-index:10;min-width:14rem;padding:6px;background:var(--surface);border:1px solid var(--divider);border-radius:14px;box-shadow:0 8px 28px rgb(40 28 10/.16)}
.menu>div>p{padding:8px 12px 10px}

/* Lists */
.list-title{display:flex;gap:2px;align-items:baseline;flex-wrap:wrap;padding:14px 24px 12px;flex-direction:column}
.list-title h1{font-size:2rem;padding-inline-end:48px}
/* Rows stand on the page with a thin line between them, the name of a group ("Today") quietly over it. */
.block{margin:0 10px 10px;border-radius:0;background:none;overflow:visible}
.block-name{padding:20px 14px 4px;background:none;font-size:.8125rem;font-weight:400;color:var(--muted)}
.block>.row:first-child{border-top:0}
.list-title .count{color:var(--muted)}
.list-title h1,.page>h1,.dialog h1,.dialog h2,.gate .brand,.empty h2{font-family:Newsreader,Inter,Georgia,serif;font-weight:500;letter-spacing:-.01em;line-height:1.2}
.row{position:relative;display:flex;gap:12px;padding:14px;border-top:0;color:inherit;text-decoration:none;border-radius:14px}
.row:hover{background:var(--sunken)}
.row:focus-visible{outline-offset:-2px}
.row[aria-current]{background:var(--sunken)}
.row-main{flex:1;min-width:0;display:flex;flex-direction:column;gap:2px}
.row-top,.row-bottom{display:flex;gap:10px;align-items:baseline;justify-content:space-between}
.row-top b{font-weight:500;font-size:1rem}
.row-top time{font-size:.8125rem;color:var(--muted)}
.row-text{min-width:0;font-size:.9375rem;color:var(--muted);display:-webkit-box;-webkit-box-orient:vertical;-webkit-line-clamp:2;overflow:hidden;overflow-wrap:anywhere}
.row-bottom .unread-mark{align-self:center}
.row.unread .row-top b{font-weight:600}
.row.unread .row-text{color:var(--ink);font-weight:400}
.row-meta{display:flex;flex-wrap:wrap;gap:6px;align-items:center;color:var(--muted);margin-top:3px}
.row-meta>span[role]{display:flex}
.row-meta .icon{width:1rem;height:1rem}
.row-meta .filled{color:var(--accent)}
.row-text .icon{width:1rem;height:1rem;vertical-align:-.15em}
.more{padding:14px 16px}

/* Search: filter chips, the pickers they open, and the agentic search */
.chips{flex:none;display:flex;gap:8px;align-items:center;overflow-x:auto;padding:10px 16px}
.chip{flex:none;display:inline-flex;align-items:center;min-height:2.25rem;border:1px solid var(--border);border-radius:99px;background:none;color:var(--ink);font-size:.875rem;font-weight:500;white-space:nowrap;text-decoration:none;border-color:var(--divider)}
a.chip{gap:6px;padding:0 12px}
.chip>button{align-self:stretch;padding:0 12px;border:0;border-radius:inherit;background:none;color:inherit;font:inherit;cursor:pointer}
.chip>a,.chip>.x{display:flex;align-items:center;align-self:stretch;padding:0 8px;color:inherit;border-radius:inherit}
.chip>a:first-of-type,.chip>.x{padding-inline-start:2px}
.chip .icon{width:1rem;height:1rem}
.chip:hover{background:var(--sunken)}
.chip.on{background:var(--selected);border-color:transparent;color:var(--on-selected)}
.chip.on>button{padding-inline-end:6px}
@media (min-width:720px) and (pointer:fine){.chips{flex-wrap:wrap;overflow:visible}.chip{flex:0 1 auto;min-width:0;max-width:100%;white-space:normal;overflow-wrap:anywhere}.chip>button{min-width:0;overflow-wrap:anywhere}.chip>a,.chip>.x{flex:none}}
.picker,dialog.dialog.picker{position:fixed;inset:0;max-height:min(36rem,calc(100dvh - 32px));width:min(calc(100% - 32px),22rem);overflow-y:auto}
.picker[popover]:not(:popover-open){display:none}
.picker::backdrop{background:rgb(20 16 10/.5)}
.picker>header{margin-bottom:10px}
.picker .options{display:flex;flex-direction:column;gap:2px}
.picker form+.options{margin-top:12px}
.picker .options+details{margin-top:10px}
.custom{border-top:1px solid var(--divider)}
.custom>summary{padding:10px 0;font-weight:600;cursor:pointer}
.custom>form{padding-bottom:10px}
.shamsi{display:grid;grid-template-columns:5rem minmax(0,1fr) 5.5rem;gap:6px;margin:0;padding:0;border:0;min-width:0}
.shamsi legend{margin-bottom:5px;padding:0;font-size:.8125rem;font-weight:600}
.shamsi .input{padding-inline:6px}
.other-day{display:block;grid-column:1/-1;color:var(--muted);font-size:.8125rem}
.sr-only{position:absolute;width:1px;height:1px;overflow:hidden;clip-path:inset(50%);white-space:nowrap}
.ai-row{display:flex;align-items:center;justify-content:center;gap:8px;width:calc(100% - 20px);min-height:3rem;margin:0 10px 10px;padding:10px 16px;border:0;border-radius:14px;background:var(--selected);color:var(--on-selected);font:inherit;font-weight:600;cursor:pointer}
.ai-row:focus-visible{outline-offset:-2px}
.ai-row,.ai-bar{border-radius:18px}
.filters{flex:none}
.filters>summary{position:absolute;inset-inline-end:14px;top:14px;z-index:1;list-style:none;cursor:pointer}
.filters>summary::-webkit-details-marker{display:none}
.filters[open]>summary{background:var(--sunken)}
.filters>.chips{margin-inline-end:62px;padding:18px 4px 6px 24px}
/* The bar of an agentic search, at the bottom of its results: the step, always two lines high, then what the AI says. */
.ai-bar{position:sticky;bottom:8px;z-index:2;display:flex;flex-wrap:wrap;align-items:center;gap:4px 10px;margin:auto 10px 8px;padding:8px 12px;border:1px solid var(--divider);border-radius:14px;background:var(--surface);box-shadow:0 2px 10px rgb(40 28 10/.16);font-size:.8125rem}
.ai-bar>div:not(.spinner){flex:1;min-width:0}
.ai-bar h1{flex:1;font-size:.875rem}
.ai-bar p{color:var(--muted);line-height:1.4;overflow-wrap:anywhere}
.ai-bar>p{flex-basis:100%}
.ai-bar .step{display:grid;align-content:center;height:2.8em;overflow:hidden}
.ai-bar>.icon,.ai-bar>.btn,.ai-bar>.link,.ai-bar>a{flex:none}
.ai-bar>.spinner{flex:none;width:1.25rem;height:1.25rem}
.ai-state{display:flex;flex-direction:column;align-items:center;gap:14px;padding:40px 24px;text-align:center}
.ai-state>p{overflow-wrap:anywhere;max-width:100%}
/* The page of a search without a script arrives in pieces: the newest step shows, and the results hide it all. */
.ai-wait{flex:none;align-self:center;margin-top:16px}
a.ai-wait{order:1}
p.ai-wait{padding:0 24px;text-align:center;overflow-wrap:anywhere}
p.ai-wait:has(~p.ai-wait),.ai-wait:has(~.ai-bar),.ai-wait:has(~.ai-state){display:none}
.spinner{width:2rem;height:2rem;border-radius:50%;border:3px solid var(--divider);border-top-color:var(--accent);animation:spin .8s linear infinite}
@keyframes spin{to{transform:rotate(360deg)}}
.row-text.full{display:block;color:var(--ink)}
mark{background:var(--tint-3);color:var(--on-tint-3);border-radius:3px}
.spark{display:inline-block;margin-inline-end:5px;vertical-align:-2px;color:var(--accent)}
.spark .icon{width:.9375rem;height:.9375rem}

/* Cards and the items in them */
.card{background:var(--surface);border:1px solid var(--divider);border-radius:20px;overflow:hidden}
.card>h2{padding:18px 20px 8px;font-weight:600}
.card>p{padding:0 16px 14px;padding-inline:20px}
.card>.stack{padding:20px}
.card>*+.stack{padding-top:2px}
.card>.divided{padding-top:14px}
.item{display:flex;flex-wrap:wrap;align-items:center;gap:10px 16px;padding:14px 20px;border-top:1px solid var(--divider)}
.card>.item:first-child{border-top:0}
.item-main{flex:1 1 14rem;min-width:0}
.item-main>.muted{font-size:.8125rem}
.item .input{width:auto;min-width:0;flex:1 1 9rem}
.item b{font-weight:500}
.form-row{display:flex;flex-wrap:wrap;gap:12px;align-items:end}
.form-row .field{flex:1 1 11rem}
.divided{border-top:1px solid var(--divider)}
table{border-collapse:collapse;width:100%}
th{font-size:.8125rem;font-weight:600;color:var(--muted)}
td,th{padding:7px 4px;border-top:1px solid var(--divider);text-align:center}
tr:first-child>*{border-top:0}
td:first-child,th:first-child{text-align:start;width:60%;overflow-wrap:anywhere}

/* Messages */
.subject{display:flex;flex-wrap:wrap;gap:8px 10px;align-items:center;padding:10px 14px}
.subject-main{flex:1 1 16rem;min-width:0;display:flex;align-items:center;gap:10px}
.subject h1{font-size:1.0625rem}
.thread-scroll{flex:1;min-height:0;overflow-y:auto}
.thread{display:flex;flex-direction:column;gap:8px;padding:18px 24px}
.msg{max-width:min(80%,36rem);padding:10px 15px;border-radius:20px;white-space:pre-wrap;overflow-wrap:anywhere}
.msg.in{background:var(--sunken);align-self:flex-start;border-end-start-radius:6px}
.msg.out{background:var(--mine);color:var(--on-mine);align-self:flex-end;border-end-end-radius:6px}
.msg.out a,.msg.out footer{color:inherit}
.msg .picture{display:block;max-width:100%;max-height:24rem;margin:2px 0 6px;border-radius:12px}
.files{position:relative}
.files:focus-within{outline:2px solid var(--accent);outline-offset:2px}
.msg.waiting{opacity:.75}
.msg.failed{background:var(--danger-tint);color:var(--ink)}
.msg footer{margin-top:3px;font-size:.75rem;color:var(--muted);white-space:normal}
.msg footer.error{color:var(--danger)}
.composer{display:flex;flex-wrap:wrap;gap:8px;align-items:end;justify-content:flex-end;padding:10px 20px 18px;border-top:0}
.composer .input{flex:1 1 14rem;width:auto;resize:none;border-radius:22px;border-color:var(--divider);background:var(--surface);min-height:2.75rem;padding:10px 18px}
.composer .primary{order:1}
@container (max-width:32rem){.composer .input{flex-basis:100%}}

/* Waiting, a choice of two, what needs attention */
.spin{display:inline-block;width:1.25rem;height:1.25rem;flex:none;border:2px solid var(--divider);border-top-color:var(--accent);border-radius:50%;animation:spin .8s linear infinite}
@keyframes spin{to{rotate:360deg}}
.segmented{display:flex;gap:3px;padding:3px;border:1px solid var(--divider);border-radius:12px;background:var(--surface)}
.segmented>button{flex:1;min-width:0;min-height:2.25rem;padding:4px 8px;border:0;border-radius:9px;background:none;color:var(--ink);font:inherit;font-weight:600;cursor:pointer}
.segmented>button[aria-pressed=true]{background:var(--selected);color:var(--on-selected)}
.notice{display:flex;flex-wrap:wrap;align-items:center;gap:8px 12px;padding:10px 14px;border-bottom:1px solid var(--divider);background:var(--danger-tint);color:var(--danger);font-weight:600}
.notice>span{flex:1 1 12rem;min-width:0;overflow-wrap:anywhere}
fieldset{display:flex;flex-direction:column;gap:10px;min-width:0;margin:0;padding:8px 12px 12px;border:1px solid var(--divider);border-radius:10px}
legend{padding:0 4px;font-size:.8125rem;font-weight:600}
.check>span{min-width:0;overflow-wrap:anywhere}

/* A row that can be selected shows a tick box before its picture, and the actions for what is selected stand at the bottom. */
.pick{display:flex;align-self:center;flex:none;padding:0;border:0;border-radius:20px;background:none;color:inherit;font:inherit;cursor:pointer}
.pick{align-items:center;gap:12px}
.box{display:grid;place-items:center;width:1.375rem;height:1.375rem;border:1.5px solid var(--muted);border-radius:6px;color:var(--on-fill)}
.box .icon{width:1rem;height:1rem;stroke-width:2.5}
.pick[aria-pressed=true] .box{background:var(--fill);border-color:var(--fill)}
.row>a.row-main{color:inherit;text-decoration:none}
.row+.row::before{content:"";position:absolute;inset:0 14px auto;border-top:1px solid var(--divider)}
.row:hover::before,.row:hover+.row::before,.row[aria-current]::before,.row[aria-current]+.row::before{border-color:transparent}
.one-line{min-width:0;white-space:nowrap;overflow:hidden;text-overflow:ellipsis}
/* The rounded bars that float above the bottom edge: tabs with the main button in the middle, a selection's actions, Reply. */
.selbar,.tabbar,.replybar{display:flex;align-items:center;margin:8px 10px 10px;padding:5px 6px;border:1px solid var(--divider);border-radius:26px;background:var(--bar)}
.selbar{flex-wrap:wrap;justify-content:space-around;gap:2px}
.selbar .danger{color:var(--danger)}
.tabbar{display:none}
.tabbar>button{position:relative;display:grid;place-items:center;flex:1;min-width:0;height:3.375rem;padding:0;border:0;border-radius:20px;background:none;color:var(--ink);cursor:pointer}
.tabbar>button .icon{width:1.5625rem;height:1.5625rem}
.tabbar>button[aria-current]{color:var(--accent)}
.tabbar>.go{flex:0 0 3.5rem;height:3.5rem;margin:0 6px;border-radius:50%;background:var(--fill);color:var(--on-fill)}
.replybar>button{display:flex;align-items:center;gap:16px;min-width:3.25rem;height:3.25rem;padding:0 14px;border:0;border-radius:20px;background:none;color:var(--ink);font:inherit;font-size:1rem;font-weight:600;cursor:pointer}
.replybar>button:first-child{flex:1}
.tabbar>button:not(.go):hover,.replybar>button:hover{background:var(--sunken)}
.selbar>button,.selbar summary{display:flex;flex-direction:column;align-items:center;gap:2px;min-width:3.5rem;padding:6px 8px;border:0;border-radius:10px;background:none;color:var(--ink);font:inherit;font-size:.75rem;font-weight:600;cursor:pointer}
.selbar>button:hover,.selbar summary:hover{background:var(--sunken)}
.selbar .menu>summary{border-radius:10px}
.menu.up>div{top:auto;bottom:calc(100% + 6px)}
.menu>div{max-height:60dvh;overflow-y:auto;border-radius:18px}

/* Dialogs, toast, empty states, sign-in */
.dialog{width:min(100%,34rem);margin:auto;padding:24px;background:var(--surface);color:var(--ink);border:1px solid var(--divider);border-radius:26px;box-shadow:0 16px 48px rgb(40 28 10/.24)}
.dialog>header{display:flex;align-items:center;justify-content:space-between;gap:12px;margin-bottom:14px}
.dialog.ask{width:min(calc(100% - 32px),26rem)}
dialog.dialog:not(.ask){width:min(calc(100% - 24px),34rem);max-height:calc(100dvh - 24px);overflow-y:auto}
.dialog textarea{min-height:8rem}
.dialog::backdrop{background:rgb(20 16 10/.5)}
.dialog h1{font-size:1.625rem}
.dialog h2{font-size:1.375rem}
dialog.dialog.docked{position:fixed;z-index:20;inset:auto 20px 20px auto;margin:0;max-height:calc(100dvh - 90px)}
.toast{position:fixed;z-index:30;inset-inline:16px;bottom:16px;width:fit-content;max-width:min(calc(100% - 32px),34rem);margin-inline:auto;display:flex;align-items:center;gap:10px;padding:6px 6px 6px 16px;background:var(--surface);border:1px solid var(--border);border-radius:12px;box-shadow:0 8px 28px rgb(40 28 10/.18)}
.toast>span{min-width:0;overflow-wrap:anywhere}
body:has(.selbar:not([hidden])) .toast{bottom:5.5rem}
.toast.failed>.icon:first-child{color:var(--danger)}
.empty{flex:1;display:flex;flex-direction:column;align-items:center;justify-content:center;gap:10px;padding:32px 24px;text-align:center;color:var(--muted)}
.empty h2{font-size:1.625rem;color:var(--ink)}
.empty .parrot{width:13.75rem;height:auto;margin-top:18px}
.gate{min-height:100dvh;display:flex;padding:24px 16px}
.gate>.card{width:min(100%,25rem);margin:auto;padding:36px 28px;border-radius:26px}
.gate .stack .stack{padding:0}
.gate .brand{align-self:center;font-size:1.75rem}
.gate .brand .icon{width:2.25rem;height:2.25rem}
.gate .lead{color:var(--muted)}
.gate .lead,.gate .error{text-align:center}

@media (max-width:1079.9px){
.shell{grid-template-columns:minmax(0,1fr)}
.side{position:fixed;inset:0 auto 0 0;z-index:21;width:min(17.5rem,86vw);background:var(--page);border-inline-end:1px solid var(--divider);visibility:hidden;translate:-100% 0;transition:translate .18s,visibility 0s .18s}
/* Open: the button's own ::before covers the page, so a tap anywhere beside the sidebar closes it, also without a script. */
.shell:has(.nav-toggle[open]) .side{visibility:visible;translate:none;transition:translate .18s}
.nav-toggle[open]>summary::before{content:"";position:fixed;inset:0;z-index:20;background:rgb(20 16 10/.5)}
.nav-toggle{display:block}
.topbar>.brand{display:inline-flex}
.topbar>.brand{margin-inline-end:8px}
}
/* The sidebar with its main button is folded away, and the floating one is only for phones. */
@media (min-width:720px) and (max-width:1079.9px){
.topbar>.top-action:not([hidden]){display:inline-flex;flex:none;margin-inline-start:auto}
.topbar>.top-action:not([hidden])~.menu{margin-inline-start:0}
}
@media (max-width:719.9px){
.topbar{flex-wrap:nowrap;padding:10px 12px 0}
.topbar>.search{order:0;max-width:none;margin:0 0 0 auto;flex:0 1 auto}
.topbar>.brand{display:none}
.topbar>.search .input{width:2.75rem;height:2.75rem;padding:0;border-color:transparent;background:none;color:transparent;cursor:pointer}
.topbar>.search .input::placeholder{color:transparent}
.topbar>.search .icon{inset-inline-start:0;left:0;width:1.375rem;height:1.375rem;margin-inline:.6875rem;color:var(--ink)}
.topbar>.search:is(:focus-within,:has(.input:not(:placeholder-shown))){flex:1 1 auto}
.topbar>.search:is(:focus-within,:has(.input:not(:placeholder-shown))) .input{width:100%;padding:0 16px 0 2.75rem;border-color:var(--divider);background:var(--surface);color:var(--ink);cursor:text}
.topbar>.search:focus-within .input::placeholder{color:var(--muted)}
.topbar>.menu{margin-inline-start:0}
.topbar .avatar{width:2.125rem;height:2.125rem;font-size:.8125rem}
.panes{grid-template-columns:minmax(0,1fr)}
.pane+.pane{margin:0;border:0}
.tabbar:not([hidden]){display:flex}
.panes[data-open=list]>:last-child,.panes[data-open=detail]>:first-child{display:none}
.main:has([data-open=detail])>.topbar{display:none}
.fab{display:flex;position:fixed;z-index:5;inset-inline-end:22px;bottom:24px;width:3.75rem;height:3.75rem;padding:0;border-radius:50%;box-shadow:0 4px 14px rgb(40 28 10/.28)}
.subject{padding:8px 10px}
.thread{padding:14px 16px}
.composer{padding:8px 12px 14px}
.main:not(:has([data-open=list])) .fab{display:none}
.panes[data-open=list]>:first-child{padding-bottom:5.5rem}
.page{padding:16px 12px 32px}
.toast{bottom:5.5rem}
dialog.dialog.sheet{width:100%;max-width:100%;height:100%;max-height:100%;margin:0;border:0;border-radius:0}
.msg{max-width:88%}
}
@media (prefers-reduced-motion:reduce){*{transition:none!important}.spinner{animation:none}}
`;
