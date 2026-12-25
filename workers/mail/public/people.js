// Who a From or To field names.

/** The address in "Name <address>" or "address (Name)": the last <…>, as a name may hold a false one. Same as Android's emailOf. */
export const senderEmail = (from) => {
	const s = (from ?? "").split("<").at(-1).split(">")[0].trim();
	return (s.split(" ").find((w) => w.includes("@")) ?? s).toLowerCase();
};

/** The name, or the address when there is none. */
export const senderName = (from) => (from ?? "").replace(/<[^<>]*>\s*$/, "").trim().replace(/^"(.*)"$/, "$1") || senderEmail(from);
