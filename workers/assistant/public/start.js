// Starts the page (lab.js), and says so if that fails: otherwise it would stay empty.
const start = document.getElementById("start");
import("/lab.js").catch((e) => {
	console.error(e);
	const what = document.createElement("h1");
	what.textContent = "The page couldn't start";
	const why = document.createElement("p");
	why.textContent = e.message;
	const again = document.createElement("button");
	again.type = "button";
	again.className = "step";
	again.textContent = "Try again";
	again.addEventListener("click", () => location.reload());
	start.hidden = false;
	start.replaceChildren(what, why, again);
});
