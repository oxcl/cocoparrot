// Who a From or To field names.

/** The address in "Name <address>" or "address (Name)": the last <…>, as a name may hold a false one. Same as Android's emailOf. */
export const senderEmail = (from) => {
	const s = (from ?? "").split("<").at(-1).split(">")[0].trim();
	return (s.split(" ").find((w) => w.includes("@")) ?? s).toLowerCase();
};

/** The people a To field holds, one by one: a comma inside a quoted name belongs to the name. */
export const everyone = (field) => ((field ?? "").match(/(?:"(?:[^"\\]|\\.)*"|[^,])+/g) ?? []).map((x) => x.trim()).filter(Boolean);

/** The name, or the address when there is none. */
export const senderName = (from) => (from ?? "").replace(/<[^<>]*>\s*$/, "").trim().replace(/^"(.*)"$/, "$1") || senderEmail(from);
