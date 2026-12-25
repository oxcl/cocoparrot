/** The JSON events of a server-sent event stream. */
export async function* events(body: ReadableStream<Uint8Array>): AsyncGenerator<any> {
	const decoder = new TextDecoder();
	let buffer = "";
	for await (const chunk of body) {
		buffer = (buffer + decoder.decode(chunk, { stream: true })).replaceAll("\r\n", "\n");
		for (let end = buffer.indexOf("\n\n"); end >= 0; end = buffer.indexOf("\n\n")) {
			const data = buffer.slice(0, end).split("\n").filter((l) => l.startsWith("data:")).map((l) => l.slice(5).trim()).join("\n");
			buffer = buffer.slice(end + 2);
			if (data && data !== "[DONE]") yield JSON.parse(data);
		}
	}
}
