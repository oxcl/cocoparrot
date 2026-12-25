// Sign-in goes through this site's /auth/login (Coco Auth behind it). The session lives in HttpOnly cookies; this page
// never sees a token. With two-step verification on, a second step asks for the code.
const { h } = coco;

const post = async (path, body) => {
	const r = await fetch(path, { method: "POST", headers: { "Content-Type": "application/json" }, body: JSON.stringify(body) });
	return { ok: r.ok, ...(await r.json().catch(() => ({}))) };
};

const field = (label, attrs) => h("label", { class: "field" }, h("span", {}, label), h("input", { class: "input", required: true, ...attrs }));

/** The one card of a signed-out page. */
function gate(lead, error, submit, run, ...fields) {
	const button = h("button", { class: "btn primary" }, submit);
	const problem = h("p", { class: "error", role: "alert", hidden: !error }, error);
	const form = h(
		"form",
		{
			class: "stack",
			onsubmit: async (e) => {
				e.preventDefault();
				problem.hidden = true;
				button.disabled = true;
				try {
					await run(new FormData(form));
				} catch {
					problem.textContent = "Can't reach the server. Try again.";
					problem.hidden = false;
				}
				button.disabled = false;
			},
		},
		problem,
		fields,
		button,
	);
	const brand = h("span", { class: "brand" }, coco.icon("mail"), "Coco Mail");
	document.getElementById("app").replaceChildren(h("main", { class: "gate" }, h("div", { class: "card stack" }, brand, h("p", { class: "lead" }, lead), form)));
	form.querySelector("input").focus();
}

/** Goes on with what the server said to a step. */
function answer(r, retry) {
	if (r.ok && r.mfaRequired) return codeStep(r.mfaToken);
	if (r.ok) return void (location.href = "/");
	if (r.code === "mfa_expired") return passwordStep(r.error);
	retry(r.error ?? "That didn't work. Try again.");
}

function passwordStep(error, username = "") {
	gate(
		"Sign in with your Coco account",
		error,
		"Sign in",
		async (data) => {
			const name = data.get("username").trim();
			answer(await post("/auth/login", { username: name, password: data.get("password") }), (e) => passwordStep(e, name));
		},
		field("Username", { name: "username", autocomplete: "username", autocapitalize: "none", value: username }),
		field("Password", { name: "password", type: "password", autocomplete: "current-password" }),
	);
}

function codeStep(mfaToken, error) {
	gate(
		"Enter the 6-digit code from your authenticator app, or a recovery code.",
		error,
		"Verify",
		async (data) => answer(await post("/auth/login/mfa", { mfaToken, code: data.get("code").trim() }), (e) => codeStep(mfaToken, e)),
		field("Code", { name: "code", autocomplete: "one-time-code", autocapitalize: "none" }),
	);
}

const status = await fetch("/auth/status").then((r) => r.json()).catch(() => ({}));
if (status.loggedIn) location.href = "/";
else passwordStep();
