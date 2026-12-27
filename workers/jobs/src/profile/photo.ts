// The owner's photo for CVs: a JPEG in R2, named by its content, so that taking a change back finds the old one again. Only the
// owner gets the file; it is on the CVs that ask for it and never on the website.
import { sha256Hex } from "@coco/worker-kit";
import type { Caller } from "../caller";
import { edit } from "../change";
import { filesOf, HttpError, type AppEnv } from "../lib";
import { basicsTarget, getBasics } from "./basics";

/** It goes into every PDF as it is, and forms often refuse large files. */
export const PHOTO_MAX = 2 * 1024 * 1024;
/** On a CV it is printed 2.5 cm wide: with fewer pixels it looks blurred. */
const NARROWEST = 300;

const keyOf = (hash: string) => `photos/${hash}.jpg`;

/** Of a JPEG file; null when it is none. */
export function jpegSize(file: Uint8Array): { width: number; height: number } | null {
	const at = new DataView(file.buffer, file.byteOffset, file.byteLength);
	if (file.length < 4 || at.getUint16(0) !== 0xffd8) return null;
	for (let i = 2; i + 9 < file.length; ) {
		if (file[i] !== 0xff) return null;
		const marker = file[i + 1];
		// The frame, of any kind of coding; C4, C8 and CC are tables.
		if (marker >= 0xc0 && marker <= 0xcf && ![0xc4, 0xc8, 0xcc].includes(marker)) return { height: at.getUint16(i + 5), width: at.getUint16(i + 7) };
		i += marker === 0xff ? 1 : 2 + at.getUint16(i + 2);
	}
	return null;
}

export async function setPhoto(env: AppEnv, caller: Caller, file: ArrayBuffer): Promise<{ photo: string }> {
	const size = jpegSize(new Uint8Array(file));
	if (!size) throw new HttpError(400, "The photo must be a JPEG file (.jpg)");
	if (Math.min(size.width, size.height) < NARROWEST) throw new HttpError(400, `The photo is too small: it needs at least ${NARROWEST} pixels on each side`);
	const photo = await sha256Hex(new Uint8Array(file));
	await filesOf(env).put(keyOf(photo), file, { httpMetadata: { contentType: "image/jpeg" } });
	const before = (await getBasics(env)).photo;
	await edit(env, caller, basicsTarget, "1", { photo: before }, { photo }, { summary: before ? "Changed the photo for CVs" : "Added a photo for CVs" });
	return { photo };
}

/** Its file stays, so that undo has something to bring back. */
export const removePhoto = async (env: AppEnv, caller: Caller): Promise<void> =>
	edit(env, caller, basicsTarget, "1", { photo: (await getBasics(env)).photo }, { photo: "" }, { summary: "Took the photo for CVs away" });

export async function readPhoto(env: AppEnv, photo: string): Promise<ArrayBuffer> {
	const file = photo && (await env.FILES?.get(keyOf(photo)));
	if (!file) throw new HttpError(404, "There is no photo");
	return file.arrayBuffer();
}

export const photoFile = async (env: AppEnv): Promise<Response> =>
	new Response(await readPhoto(env, (await getBasics(env)).photo), { headers: { "Content-Type": "image/jpeg", "Cache-Control": "private, no-cache", "X-Content-Type-Options": "nosniff" } });
