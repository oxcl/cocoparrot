// The owner may mark words for the website: **words**, or **words**{hl}, {ul}, {circle} or {b} for how. It is kept and sent
// to the website as typed; everywhere else the words stand without the marks.
export const plainWords = (text: string): string => text.replace(/\*\*(.+?)\*\*(\{(hl|ul|circle|b)\})?/g, "$1");
