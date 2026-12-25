/**
 * The look every app gets (DESIGN.md, "Paper"), laid over the rules in styles.ts: text on the page itself, large titles in a
 * book face, one accent. When the last app has moved, these rules go into styles.ts in place of the ones they change.
 */
export const PAPER_RULES = `
@font-face{font-family:Inter;src:url(/inter.woff2) format("woff2");font-weight:100 900;font-display:swap}
@font-face{font-family:Newsreader;src:url(/newsreader.woff2) format("woff2");font-weight:200 800;font-display:swap}
html{line-height:1.5}
h1,h2{font-weight:600}
.brand{font-weight:600}
.list-title h1,.page>h1,.dialog h1,.dialog h2,.gate .brand,.empty h2{font-family:Newsreader,Inter,Georgia,serif;font-weight:500;letter-spacing:-.01em;line-height:1.2}

/* Buttons and fields */
.btn{border-radius:99px;font-weight:500;background:none;padding-inline:18px}
.btn.secondary{border-color:var(--border);color:var(--ink)}
.btn.secondary:hover{background:var(--sunken)}
.icon-btn{border-radius:50%}
.input{border-radius:14px;border-color:var(--divider);padding-inline:14px}
.search .input{border-radius:99px}
.pill{font-weight:500;border-radius:99px}
code,.box{border-radius:7px}

/* Sidebar: the open place is a quiet field, the accent is for what is to be done. */
.side{border-inline-end:1px solid var(--divider);gap:16px}
.nav-item{border-radius:12px}
.nav-item[aria-current]{background:var(--sunken);color:var(--ink);font-weight:500}
.nav-item[aria-current] small{color:var(--muted)}
.nav-item[aria-current] .dot{border-color:var(--dot);background:var(--dot)}
.nav-item[aria-current] .dot.hollow{background:none}
.nav-item>.icon{color:var(--muted)}
.nav-item[aria-current]>.icon{color:var(--ink)}
.nav-item .count{font-weight:500;color:var(--muted)}
.nav-group+.nav-group{border-top:0;margin-top:14px;padding-top:0}
.nav-group h3{font-weight:500;color:var(--muted)}
.menu>div{border-radius:18px}

/* Lists: rows on the page, thin lines between them */
.list{position:relative}
.list-title{padding:14px 24px 12px;flex-direction:column;gap:2px}
.list-title h1{font-size:2rem;padding-inline-end:48px}
.block{margin:0 10px 10px;border-radius:0;background:none;overflow:visible}
.block-name{padding:20px 14px 4px;background:none;font-size:.8125rem;font-weight:400;color:var(--muted)}
.row{padding:14px;border-top:0;border-radius:14px}
.row+.row::before{content:"";position:absolute;inset:0 14px auto;border-top:1px solid var(--divider)}
.row:hover::before,.row:hover+.row::before,.row[aria-current]::before,.row[aria-current]+.row::before{border-color:transparent}
.row[aria-current]{background:var(--sunken)}
.row-top b{font-weight:500;font-size:1rem}
.row.unread .row-top b{font-weight:600}
.row.unread .row-text{font-weight:400}
.row-text{font-size:.9375rem}
.unread-mark{min-width:.5rem;height:.5rem}
.unread-mark.count{font-weight:600}
.ai-row,.ai-bar{border-radius:18px}

/* The filters wait behind their button, at the end of the title */
.filters{flex:none}
.filters>summary{position:absolute;inset-inline-end:14px;top:14px;z-index:1;list-style:none;cursor:pointer}
.filters>summary::-webkit-details-marker{display:none}
.filters[open]>summary{background:var(--sunken)}
.filters>.chips{margin-inline-end:62px;padding:18px 4px 6px 24px}
.chip{border-radius:99px;border-color:var(--divider);background:none;font-weight:500}

/* What is open */
.pane+.pane{margin:0;border:0;border-inline-start:1px solid var(--divider);border-radius:0;background:var(--page)}
.subject{border-bottom-color:transparent}
.subject h1{font-size:1.0625rem}
.thread{padding:18px 24px}
.msg{padding:10px 15px;border-radius:20px}
.msg.in{border-end-start-radius:6px}
.msg.out{border-end-end-radius:6px}
.composer{border-top:0;padding:10px 20px 18px}
.composer .input{resize:none;border-radius:22px;border-color:var(--divider);background:var(--surface);min-height:2.75rem;padding:10px 18px}

/* Cards, settings, windows */
.card{border-radius:20px}
.card>h2{font-weight:600;padding:18px 20px 8px}
.card>p{padding-inline:20px}
.card>.stack{padding:20px}
.item{padding:14px 20px}
.item b{font-weight:500}
.field>span{font-weight:500}
.dialog{border-radius:26px;padding:24px}
.page>h1{font-size:2rem;margin-bottom:6px}
.dialog h1{font-size:1.625rem}
.dialog h2{font-size:1.375rem}
.gate>.card{border-radius:26px;padding:36px 28px}
.gate .brand{font-size:1.75rem}

@media (max-width:719.9px){
.topbar{padding:10px 12px 0;flex-wrap:nowrap}
.topbar>.brand{display:none}
/* Search is a button until it is used. */
.topbar>.search{order:0;flex:0 1 auto;margin:0 0 0 auto}
.topbar>.search .input{width:2.75rem;height:2.75rem;padding:0;border-color:transparent;background:none;color:transparent;cursor:pointer}
.topbar>.search .input::placeholder{color:transparent}
.topbar>.search .icon{inset-inline-start:0;left:0;width:1.375rem;height:1.375rem;margin-inline:.6875rem;color:var(--ink)}
.topbar>.search:is(:focus-within,:has(.input:not(:placeholder-shown))){flex:1 1 auto}
.topbar>.search:is(:focus-within,:has(.input:not(:placeholder-shown))) .input{width:100%;padding:0 16px 0 2.75rem;border-color:var(--divider);background:var(--surface);color:var(--ink);cursor:text}
.topbar>.search:focus-within .input::placeholder{color:var(--muted)}
.topbar>.menu{margin-inline-start:0}
.topbar .avatar{width:2.125rem;height:2.125rem;font-size:.8125rem}
.pane+.pane{margin:0;border:0}
.fab{border-radius:50%;width:3.75rem;height:3.75rem;padding:0;inset-inline-end:22px;bottom:24px}
.subject{padding:8px 10px}
.thread{padding:14px 16px}
.composer{padding:8px 12px 14px}
}
`;
