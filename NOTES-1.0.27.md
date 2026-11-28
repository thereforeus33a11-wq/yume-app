# Yume 1.0.27 notes

## Wording
"Academy dropout" stays. card.md (line 107: "I walked out of my academy in my third year, autumn 2025") and HerSelf.WHO ("a dropout who drifts around tokyo", "since around when i dropped out") both match her files. No file calls it college.

## The friend's clips in her own voice
The voice in Yume 4 and 44700 belongs to a friend of the owner's, who agreed to its use. The laugh, sighs and breaths cut from 44700 now play with her bundled voice as well as the pack.
- **Sounds:** `assets/supertonic/nonverbal/` (laugh, laugh2, sigh, sigh2) and `assets/supertonic/breaths/` (catch, soft, quick, deep). They are in the APK but gitignored, so they are not in the patch or bundle. Regenerate them with `voice-analysis/cut_nonverbal.py`.
  - Laugh 1 is 0.70 s and laugh 2 is 0.48 s, a shorter take of the same laugh.
  - The reel holds only one laugh, so the two takes are the same sound.
  - Sigh 1 is 0.60 s and sigh 2 is 0.52 s.
- **Laugh and sigh (`Nonverbal.kt`, `HerVoiceOut`):**
  - A laugh typed at the end of a line (haha, www, kusa) or a sigh at the start (haa..., はぁ) is played as the real sound in place of the typed one. The typed text is left out of what is read.
  - It plays only some of the time: 65% chance, and the same kind at most once per 30 s. Otherwise she says it as typed, as before.
  - Level is matched to her own words: the sigh sits at 0.6 and the laugh at 0.8 of the level of the line. A laugh or sigh on its own uses the level of her last words.
  - Both sit on the tape as non-voice pieces, so stopping, trailing off and "heard until" behave as with her breaths.
  - If the sounds are missing from the build, she says what she typed.
- **Breaths (`BreathBank`):** the friend's four breaths are alternates in her own breath bank. A third of the time a breath is drawn from them instead of her actress's. Breathing already sets each breath's level from her words, so they are matched in level. Her actress's breaths stay the default.
- **Pack voice:** uses the same sounds and the same gate. A laugh or sigh the gate holds back is dropped from the line, as it is for her own voice.

## Pack style, closer to the clips
Measured on six Japanese lines (her pace 0.86, preset 0):

| Setting | f0 median | f0 range (p10–p90) | Similarity to her bundled voice | Similarity to 44700 | Intelligibility error |
|---|---|---|---|---|---|
| +1 st (1.0.26) | 190 Hz | 16.7 st | 0.864 | 0.937 | 0.07 |
| +2 st (now) | 204 Hz | 18.4 st | 0.804 | 0.907 | 0.00 |
| +3 st | 215 Hz | 16.5 st | 0.742 | 0.869 | 0.01 |
| +4 st | 228 Hz | 18.1 st | 0.717 | 0.845 | 0.00 |

Intelligibility is the error rate of a Japanese transcription of the speech, and every setting is near zero.

- **Chosen: +2 semitones.** The clips' median is 250–263 Hz, so +4.8 semitones would be needed to match the pitch.
- **Tradeoff:** the speaker-similarity score drops with every semitone, to both her bundled voice and the clips, even though the pitch moves toward the clips. The shift is done by resampling, so it also moves the formants and the voice starts to sound smaller and younger. Intelligibility is unaffected up to +4.
- **Range:** the pack's range is already about 17 st, level with Yume 4's 16 st. 44700's 27 st is shouted, acted lines. Supertonic has no control over phrase-level pitch, so range can't be pushed further without a pitch-shifting step that doesn't run on the phone.
- **Blends:** I tried mixing preset 0 with presets 1 and 3 (30–70%). They gave no reliable range gain and cost similarity, so the style stays pure preset 0.
- **Not done:** matching the median pitch of the clips (+5 st). Past +3 the similarity falls below 0.87 and the voice no longer sounds like her.
