// Reads the text of the PDFs the worker makes, in the order it is written in the file: what an application system sees.

export interface Printed {
	page: number;
	/** From the foot of the page. */
	y: number;
	text: string;
}

async function inflate(bytes: Uint8Array<ArrayBuffer>): Promise<string> {
	const stream = new Blob([bytes]).stream().pipeThrough(new DecompressionStream("deflate"));
	return new TextDecoder("latin1").decode(await new Response(stream).arrayBuffer());
}

export async function readPdf(file: Uint8Array<ArrayBuffer>): Promise<{ printed: Printed[]; text: string; pages: number; links: string[]; raw: string }> {
	const raw = new TextDecoder("latin1").decode(file);
	const objects = new Map([...raw.matchAll(/(?:^|\n)(\d+) 0 obj\n([\s\S]*?)\nendobj/g)].map((m) => [m[1], { body: m[2], at: m.index + m[0].indexOf(m[2]) }]));
	const body = (id: string) => objects.get(id)!.body;
	const ref = (id: string, name: string) => new RegExp(`/${name} (\\d+) 0 R`).exec(body(id))![1];
	const stream = (id: string) => {
		const { body: b, at } = objects.get(id)!;
		const start = at + b.indexOf("stream\n") + 7;
		return inflate(file.slice(start, start + Number(/\/Length (\d+)/.exec(b)![1])));
	};
	const letters = async (font: string) => {
		const map = await stream(ref(font, "ToUnicode"));
		return new Map(
			[...map.matchAll(/<(\w{4})> <\w{4}> \[([^\]]*)\]/g)].flatMap(([, first, all]) =>
				[...all.matchAll(/<([\w ]*)>/g)].map(([, code], i) => [parseInt(first, 16) + i, String.fromCharCode(...code.replaceAll(" ", "").match(/.{4}/g)!.map((h) => parseInt(h, 16)))] as const),
			),
		);
	};
	const pages = [...body(ref([...objects.keys()].find((id) => body(id).includes("/Type /Catalog"))!, "Pages")).matchAll(/(\d+) 0 R/g)].map((m) => m[1]);
	const printed: Printed[] = [];
	for (const [i, page] of pages.entries()) {
		const fonts = new Map<string, Map<number, string>>();
		for (const [, name, id] of body(ref(page, "Resources")).matchAll(/\/(F\d+) (\d+) 0 R/g)) fonts.set(name, await letters(id));
		for (const [, y, font, glyphs] of (await stream(ref(page, "Contents"))).matchAll(/BT\n1 0 0 1 [\d.]+ ([\d.]+) Tm\n\/(F\d+) [\d.]+ Tf\n(?:[^\n]+\n)*?\[(.*)\] TJ/g)) {
			const text = [...glyphs.matchAll(/<(\w+)>/g)].flatMap(([, hex]) => hex.match(/.{4}/g)!.map((h) => fonts.get(font)!.get(parseInt(h, 16)))).join("");
			printed.push({ page: i, y: Number(y), text });
		}
	}
	return { printed, text: printed.map((p) => p.text).join("\n"), pages: pages.length, links: [...raw.matchAll(/\/URI \(([^)]*)\)/g)].map((m) => m[1]), raw };
}
