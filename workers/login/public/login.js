import { back } from "./back.js";

const to = back(location.search);
history.replaceState(null, "", location.pathname);
if (to) {
	const go = document.getElementById("go");
	go.href = to;
	go.hidden = false;
	location.href = to;
} else {
	document.getElementById("title").textContent = "Nothing to do here";
	document.getElementById("text").textContent = "This page brings you back to a Coco app after signing in at Cloudflare. Start in the app.";
}
