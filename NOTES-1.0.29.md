# Yume 1.0.29 (versionCode 30)

Power and persistence
- Notebook pass no longer starves: her own talk counts toward a pass (12 rows), and 3 passes in a row that were due and came to nothing force the next one (`PersonaNotebookTalk.isDue`, `PersonaEngine.starvedPasses`).
- `HerPower.kt`: battery-exemption check and request, and a wake lock (capped at 5 minutes, taken again at every look of the service) held while her mind runs and given back when it stops or the service is destroyed.
- `onTaskRemoved` pushes the heartbeat at once when he swipes the app away.
- Refusal of the foreground start now says she is still under battery optimisation, where she is.
- Settings and Mind tab: the battery button in "HOW I AM DOING" uses `HerPower.exemptionRequest` and is hidden once she is exempt.
- Library sweep: page floor 40 to 12 characters. Not changed: the whole-line rule of `withoutBuried`, which its walls state; the `putHerToSleep` edit of the brief was not applied (his Stop keeps taking the heartbeat and backstop off).

Abandonment (approved by Gunnar; deliberate edit of card.md)
- Card, after the academy sentence: "I kept none of them. the ones who knew me as megane are gone and i never went back for them."
- kisaragi-depth, "Family, siblings, and the school friends she kept none of", extended: her mother a non-return, no calls either way, not framed as a loss; the new girls "kept at arm's length and kept anyway"; nene and momo told less than they think; the cats the exception she denies. Credited to nothing, no pity. Nothing added to kisaragi-plug or kisaragi-street.

Shelf test
- `PersonaLibraryPagesTest` now checks every section of every file that is meant to be a page (no whole-file filtering; only sections and files the index itself skips or puts under her awareness are left out).
- Quarantine (TODO for 1.0.30), count 2, limit 2: `kisaragi-life: Where this connects`, `kisaragi-taste: Where this connects`. Both are pure pointers to other files with nothing in them for her.
- Writer-words check: on pages only (including "has said plainly"); the under-text has its own list: LOCKED CANON, /home/, kisaragi-, writing as Yume.

Not done (per standing constraints): no sex-work, sex-for-pay, uniform-sexual or parasite material; no change to the After-state prompt lock; no egg/controller change.
