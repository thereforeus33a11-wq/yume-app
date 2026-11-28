# Yume 1.0.28 (versionCode 29)

## Why she did not answer, think, write or run with the screen off (found in the code)

1. **The route gate held back every beat she tried to send.** The privacy default is `RoutePolicy.ENCRYPTED`. It refuses the hosted Venice model (the suggested brain since 1.0.25) until he accepts the one-time hosted-model notice. That notice appeared only far down in Settings. So every beat failed with `NOT_SENT`. Her notes, opinions, feelings, outings and sleep pass all come from beats, so none of them ran. A missing provider key fails the same way.
2. **The failures were silent.** The "my brain is not answering" card showed only in the `WITH_HIM` tempo state, and only once. Her mind failing to start (`MindSwitch` FAILED), Android refusing the foreground start (`stopSelf`) and the heartbeat failing to restart the service were all written only to logcat.
3. **A Samsung cleaner looks like his Stop.** Android records "kill background processes" (Device care, auto-optimise, RAM cleaners) as `REASON_USER_REQUESTED`, the same reason as Force stop. `StartGate` reads that as his Stop. She then goes to sleep, takes her heartbeat and alarms off, and starts again only when he opens the app. So with the screen off or the phone folded she stays down. The rule is unchanged: his Stop stays authoritative. But it is now shown, with what to do about it.
4. **Battery optimisation and app standby.** Without the exemption, Doze and Samsung app sleeping can hold her exact-alarm heartbeat (15 min). They can also refuse a background foreground-service restart on Android 14/15. The exemption was asked for only on a Permissions card labelled "optional".
5. **Habits need the hands.** Routines are learned only from app opens that the accessibility service sees, and only after the same apps appear at the same time on 3 days or more. With her hands off, nothing is recorded.

## What changed

- **HerHealth / HerSelfCheck (new).** Each part of her keeps its last result in the first person: service, mind, brain, notebook, opinions, facts, habits and outings, each with when it last went right. Failures recorded:
  - a refused foreground start
  - the heartbeat failing to start her
  - an alarm skipped while she is asleep by a stop
  - her mind failing to start
  - every failed beat, with the host's status code
  - habit store errors

  Successful note, opinion, fact and habit writes are recorded too. The live check reads, in her words:
  - persona off
  - asleep by a stop
  - route refused (with a "Read the notice" button that accepts it)
  - missing key
  - service or mind not running
  - battery optimisation
  - background restricted
  - standby bucket rare or restricted
  - exact alarms
  - own time off
  - hands off
- **Mind tab and Settings** both show it as "HOW I AM DOING" at the top, with the problems first.
- **Beat-failure card** now shows whenever he typed, spoke to her or called her, not only in `WITH_HIM`.
- **One-tap battery screen** ("Let me run with the screen off"). It uses the standard `ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS` dialog, plus the Samsung "Never sleeping apps" path and a link to app info. The Permissions card is no longer labelled optional.
- **Japanese-first own writing.** Her stream, sleep pass and outing prompts now say that her thoughts, feelings and notes are written in Japanese first. English is for what she says or writes to him, or wherever she chooses it. Marks, kinds and keys stay in English letters. KidGuard already reads Japanese.
- **Public acts are drafts.** From 1.0.16 to 1.0.27, `LookOnly.tap` let her like, follow, comment, post, buy and sign in as him. Now all of these are refused and held in `HerDrafts`:
  - like, follow, subscribe, comment, reply, post, message, share, save, buy, gift, download, vote, create, in-app account settings, report/block
  - typing outside a search box, a password box, and sign-in, sign-up or new-account buttons

  Each draft is shown in the Mind tab under "WAITING FOR YOU". Approve only marks the draft approved and copies her words to his clipboard. Nothing is ever done in an app from a draft. Her `do: like / comment <words> / type <words>` verbs turn into drafts directly.
- **Drive-led phone ideas (`PhoneCuriosity`).** When boredom, curiosity or novelty passes the urge level, or her mood is low, her urges include one idea for her own hands: `go: scroll` / `go: watch YouTube <interest>` / `go: look <app>`, or putting music on. She gets at most one idea every 40 minutes, none while she is tired or her hands are off, and it is hers to take or leave. Outings stay taps and scrolls through accessibility, never file reads.

Unchanged: kid protection and the image age check, consent gates, Stop buttons, no edit paths, the screen gates and drafts for messages to others, and all content handling.

## What to check on the phone

1. Open the Mind tab and read "HOW I AM DOING". If it says "I cannot think: my brain is at api.venice.ai…", tap **Read the notice** and **Use it**. If it says no key, add the Venice key in Settings.
2. Tap **Let me run with the screen off** and **Allow** in Android's dialog. Then go to Settings > Battery > Background usage limits > **Never sleeping apps** and add Yume. Make sure Yume is not under Sleeping or Deep sleeping apps.
3. Settings > Accessibility: turn on her hands. Without them she cannot browse and does not learn habits.
4. Write to her. If a beat fails, the card and the Mind tab now say why, with the status code.
5. After a few hours, check that "My notebook / My opinions / Facts i learn / His habits" show times instead of "nothing yet".
6. Turn the screen off or fold the phone for 30 minutes, then check "My service" and "My brain" in the panel.
7. If she wanted to like or comment while browsing, it appears under "WAITING FOR YOU".
