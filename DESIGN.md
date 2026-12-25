# Design principles

How every Coco Android app looks and behaves. Read this before building or changing a screen. Each rule names the shared
component (`android/core/ui`) that implements it: use it, and when it doesn't fit, improve it there for every app instead
of writing a variant in one app.

## Paper: the look every app gets

The owner chose it in December 2026 over the Gruvbox blocks described under "The look" below. **Coco Messenger has it, in the
app and on the website; the other apps follow once it feels right there.** An app takes it with `Look.Paper` in its
`CocoBrand` and `"paper"` in `webAssets`. When the last one has moved, `Look.Blocks`, `PAPER_RULES` as a file of its own and the
old section go. Until then a shared component draws both (`CocoTheme.colors.paper`), and where the two differ, this section holds:

- **Soft near-white paper, or a calm near-black.** No yellow, no brown, no pure black or white.
- **Text stands on the page, not in boxes.** Lists are rows with room around them and a thin line between them; the days are
  quiet words. Only what is typed into, settings and windows are cards.
- **Newsreader, a book face, for large titles** (the open list, sign-in); Inter for everything else. Little is bold: a name,
  a bit more so when it is unread.
- **One accent, used rarely**: the main button, the unread dot, a link, one's own messages (a soft tint). What is open or
  selected in a sidebar is a quiet grey field.
- Buttons, chips and the search field are pills; the button that makes something new is round, at the bottom right.
- **Show less.** No initials beside conversations. Filters wait behind search in the app, and behind a button beside the title on
  the web. One's own number is said only when there is more than one line.
- **Search is a button at the top right**, not a tab. It takes the list's place with the keyboard up; Back ends it and the
  list is where it was. A selection's actions still come up at the bottom.

| | Light | Dark | Where |
|---|---|---|---|
| Page, sidebar | `#FAF8F3` | `#1F1E1C` | `colorScheme.background` |
| Cards, fields | `#FFFEFB` | `#2A2926` | `CocoTheme.colors.card` |
| Their messages, the open item | `#F0EDE5` | `#33312D` | `CocoTheme.colors.quiet` |
| Lines | `#E9E5DB` | `#32302C` | `CocoTheme.colors.divider` |
| Text | `#26241F` | `#ECE9E2` | `colorScheme.onSurface` |
| Quiet text | `#6B665E` | `#A8A297` | `colorScheme.onSurfaceVariant` |
| Main button | the accent's `ink`, near-white on it | its `fill`, near-black on it | `CocoTheme.colors.fill`, `onFill` |

## The look

![Coco Mail on a phone and on a desktop, dark and light](design/coco-mail.webp)

[`design/coco-mail.webp`](design/coco-mail.webp) is the visual reference, for Mail and in spirit for every other app. Look
at it before designing a screen. What it shows:

- **Gruvbox Material**: warm dark greys, cream and muted colours. No pure black or white anywhere.
- **Lighter things lie on a darker page.** The page is the darkest cream or grey; lists, cards and the open item are
  rounded blocks one step lighter. Depth comes from that step and a thin line, not from shadows (only floating things have one).
- **Lists are rounded blocks by day**: "Today", "Yesterday", "Last week", "Older", each with its name in a strip at the top
  of its block.
- **Bars float**: tabs, a selection's actions and an open item's are rounded bars just above the bottom edge, with a soft
  shadow. What is on the screen (a list, a mail) goes on behind the bar down to the edge, and its end can be scrolled above
  it. A phone app whose main act is making something has that button in the middle of the tabs, as a filled rounded square.
- One accent colour per app, for its main button, the selected item and what is switched on: orange for Mail, red for
  Messenger, green for Pills and Crocodiler, blue for the rest. A selected place in the sidebar is filled with it.
- People are initials on one quiet colour, the same for everyone, where a face helps to find someone (conversations,
  birthdays). Mail has none: most senders are companies. Colour belongs to labels: small muted pills.
- An app is a **plain line icon beside its name**, nothing more.
- **The parrot has one place: "All done"**, asleep on its branch, when an inbox or a to-do list has been emptied
  (`AllDone`). Never in a logo, a top bar, a sign-in page, an icon or any other empty state.

It is a picture of the style, not a list of features to build. Where it and a rule below disagree, the rule wins.

### In code

An app says its name, its icon and **one accent** (`CocoBrand`). `CocoTheme(brand)` derives everything else, so no screen
names a colour of its own. The accents are `Accents.Orange`, `Red`, `Green` and `Blue`; each has a `fill` (the strong
colour of a button, always under dark text) and a text colour for light and for dark. Text needs 4.5:1 against what it
stands on; `ThemeTest` checks every role for each accent, in light and dark.

The web has the same design: `packages/web-ui/src/theme.ts` holds the same accents, neutrals and label tints, and
`TokensTest` fails when the two differ. Change a colour in both places.

| | Light | Dark | Where |
|---|---|---|---|
| Page, sidebar | `#F2E5BC` | `#282828` | `colorScheme.background` |
| Blocks, cards, fields, the open item | `#FBF1C7` | `#3C3836` | `CocoTheme.colors.card` |
| A block's heading strip | between card and page | `#403C39` | `CocoTheme.colors.strip` |
| Floating bars | the card's | `#45403D` | `CocoTheme.colors.bar` |
| Lines and card borders | `#E6D5A8` | `#504945` | `CocoTheme.colors.divider` |
| Text | `#3C3836` | `#EBDBB2` | `colorScheme.onSurface` |
| Quiet text | `#665C54` | `#BDAE93` | `colorScheme.onSurfaceVariant` |
| Initials | `#E3C79B` | `#6A5A54` | `CocoTheme.colors.avatar` |
| Main button, tick, dot of an unread item | the accent's `fill`, text on it `#282828` | the same | `CocoTheme.colors.fill` |
| Behind a destructive button | `#F3CDB5` | `#4C2F2D` | `colorScheme.errorContainer` |

- **Inter** is the font, bundled in `core/ui`; Armenian and Persian use the phone's own. Text runs in its own direction.
- Corners: 6 dp for labels, 10 dp for buttons and small things, 14 dp for blocks, cards and fields, 18 dp for floating
  bars and bubbles. Nothing is a full pill.
- Icons are outlined; a filled one means "on" (a star).

| For | Use |
|---|---|
| Top of an app's first screen | `BrandTopBar` (the app's icon and name), or `SidebarTopBar` (menu button and name) when there is a sidebar; `BrandName` elsewhere |
| Top of any other screen | `CocoTopBar(title, onBack, subtitle, avatar)`, `ListHeading` for the open list and its count |
| Drawer | `ServerDrawer`: filled selection, counts at the right, a coloured dot for a line or an importance |
| List | `CocoPagedList(group = …)` with `CocoListRow`, or `rowBlocks` inside a list of your own, `RowBlock` on a page that isn't a list; `CocoListRow(end = …, below = …)` for a label or a button on the row; `EmptyState` when there is nothing, `AllDone` when everything is done |
| The open item | `ListSheet`: a lighter rounded panel under the top bar |
| Tabs | `TabbedHome(action = …)`; `CocoScaffold` for the screens over which they float, `aboveBar` for a list of your own in one |
| What to do with the open item (a mail) | `ItemActionBar(primary, others)`, floating: the main act wide, its word beside the icon; the others with their word under it |
| A person | `CocoAvatar`: initials on the one quiet colour |
| A label | `LabelPill`, in one of the eight `Tones` picked by its name (Mail's importances have fixed ones); `Tones.Neutral` for one that is only information |
| Buttons | `PrimaryButton` (one per screen), `SecondaryButton`, `CocoFab`; for deleting, see below |
| Fields | `CocoTextField`, `MessageComposer`, `SearchInputBar`, `SwitchRow` |
| Things with a body of their own (a to-do, a job) | `ItemCard`s, lying apart on the page: `CocoPagedList(cards = true)` |
| The parts of a detail screen | `SectionHeading`, `PaddedCard`, `FactGroup` (label and value), `IconLine`, `Inset` for a quoted text |
| A choice in a form | `ChipChoice`, `ChoiceChip` for a few (`many` when several can be on); `MenuField` or `PickerField` for more; `RemovableChip` for what someone added |
| A date | `CalendarDateField` to enter one, `DateLeaf` to show one large |
| A small question with fields | `FormDialog` |
| A form in steps | `StepProgress` on top, `ActionBar` with Back and Next below; `ChipRow` of `ChoiceChip`s, `Stepper` for a number, `TimeDialog` |
| Something to know or fix | `NoticeCard` in one of the `Tones`, with the button that settles it |
| What to do with a form or a page of facts | `ActionBar` at the bottom |
| A block of its own | `CocoCard`; `ChoiceCard` for one of a few options (`unavailable` says why one can't be chosen) |
| Settings and forms | `FormScaffold` with `SettingsSection`s |
| The Coco account | In Settings only `CocoAccountRow` ("Signed in as …", `core/auth`); it opens `CocoAccountScreen`, a page with everything else |
| "Done", with undo | `CocoSnackbarHost`, `showUndo` |

### Destructive buttons

Red is also an app's accent, so colour alone doesn't say "this deletes". A button that deletes for good is
**filled with a pale red and has no outline** (`SecondaryButton(danger = true)`): unlike the filled main button and the
outlined ordinary ones, in every app. The question before it is `ConfirmDelete`, whose button looks the same.
A text action inside a row (Mail's account list) is in the error colour and asks with `ConfirmDelete` too.

### Faded things

Something that is offline or can't be chosen keeps readable text: it turns quiet (`onSurfaceVariant`, a card goes flat
on the page), and only its dot or icon is faded. Never fade a whole block with `alpha`.

## Text is shown whole

- **Never cut text the app writes itself**: names, dates, ages, counts, statuses, buttons, settings. If it doesn't fit,
  it wraps or the row gets taller. "19 December · 28…" is a bug, not a style. On `CocoListRow` use `wrap = true`.
- Only a *preview of long content* may end in "…": a message's text, a mail's sender, subject and snippet, a search
  excerpt. The whole thing is one tap away.
- Separate facts go on separate lines. Don't chain them on one line with dots until it overflows; a dot joins two short
  things that belong together ("14 July · 23 Tir").
- A screen's title (`CocoTopBar`) gets smaller letters before a word of a long name is broken in two.
- If the screen has room, show the information. A list of a few items with half its data hidden is wrong.
- Phones run large fonts. Check every screen at 1.3× font size and with a long name.

## Lists

- Items are rows (`CocoListRow`) between thin lines: a picture at the start if it helps, the title with the time or status on the
  first line, everything else below it.
- A list to run through quickly (mail) has `compact` rows without a picture: sender and time, subject and label, and small
  under them the mailbox it came to. Under a day's name the time says only what is missing: the clock today and yesterday,
  the weekday last week, then the date.
- Unread is a bold title and a mark: a dot for one (before the title in a compact row), the number for more.
- Rows of the same kind are equally tall (`snippetMinLines`), so a list doesn't jump when a text changes.
- The thing people toggle most (a star) is a button at the start of the row (`start = { StarButton(…) }`), tappable
  without opening the item. It changes at once and is put back if the server refuses.

## Selecting

The same everywhere (lists of conversations, messages, people…):

1. **Long-press** an item to select it. That starts selection mode; from then on a **tap** adds or removes items.
2. Every row shows a square tick box before its picture; a selected one is filled.
3. The title becomes "N selected", centred, with Back at the start and **Cancel** at the end.
4. **The actions appear at the bottom, in place of the tabs** (or of the composer), within the thumb's reach: icon and
   short label, all visible at once, "All" among them. Rare ones (`rare = true`) go under "More" when there are more
   than four. Never at the top, never in a menu on the row. Deleting is red.
5. An action applies to everything selected and ends selection mode. So do Back, Cancel and unticking the last item.
6. A toggle says what it will do: "Star" if any selected item isn't starred, else "Unstar".
7. Deleting for good asks first and says how many. Moving to a trash doesn't.

Code: `rememberListSelection(ids)` holds it (`toggle`, `tick`, `clear`, `allAction`), `SelectionTopBar` is the title,
`SelectionBar` with `SelectionAction`s the bottom; `TabbedHome(selectionActions = …)` swaps the tabs for it.

## Holding an address

Touching and holding an email address copies it, wherever it stands: the sidebar, settings, an open mail
(`Modifier.copyOnHold`, `rememberCopy` where it can also be tapped, `DrawerEntry(copies = …)`). Only in a list of mails does
holding a row select it.

## Getting around

- The main sections are **tabs at the bottom** (`TabbedHome`), settings included when there is a free place. Back goes to
  the first tab, then leaves.
- **Pulling a list down refreshes it**, and in the calendar the month, week and day, wherever they are touched. The agenda goes
  back into the past that way, so it has a button at the top.
- **A sideways swipe goes to the tab beside it**, in every app. So no row, card or button may use that gesture; only a
  screen that is itself turned like a page (the calendar's months, weeks and days) switches it off.
- The button in the middle of the tabs (Compose, Add) is not a tab: a swipe passes it by, and only a tap opens it.
- **A sidebar opens from the menu button (three lines) at the top left**, before the app's name (`SidebarTopBar`), like in
  Telegram. Nothing wider or louder, and never only a gesture.
- Main actions are at the bottom, each with its word: an icon alone leaves people guessing (Reply and Forward). The top is
  for the title and what is rarely done.

## Searching

- **The search field is at the top of its tab, the filters under it** as a row of chips (`SearchFilterBar`): date, contact, sent or received, unread,
  and the line or account when there is more than one. A chosen one is tinted and has an X. They are kept apart from the
  typed words, and clearing the field leaves them. Leaving search clears both, and any AI results.
- Ordinary search comes first. AI search starts only on a tap: a "Search with AI" row above the results
  (`AiSearchRow`), or the button under "Nothing found" (`NothingFound`). Its results take the list's place
  (`AgentResults`), with one tap back to the ordinary ones.
- Nothing stands above the AI's results, so they never move while it works. Its current step, and at the end what it says
  about them, are in small letters in a bar of steady height at the bottom, above the tabs.
- A preview the AI wrote itself carries a sparkle, so it is never read as the message's own text.

## Entering things

- Offer a choice (menu, chips, calendar) instead of a text field whenever the answers are known.
- Suggestions float over the content (`SearchSuggestField`), they never push it down. Text that can be long gets a
  multi-line field.
- Settings are saved as they are changed, with no Save button. Forms that make or edit an item have one.
- Every date is shown in Gregorian and Shamsi side by side, but the rows of Mail's lists: they are Gregorian only, and the
  open mail has both; there is no switch between them (docs/SHARED.md §7).
