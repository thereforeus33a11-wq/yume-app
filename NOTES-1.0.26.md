# Yume 1.0.26 notes

## 1. The five clips (voice-ref/, analysis in voice-analysis/)

| Clip | Length | Language | Pitch (f0 median, p10-p90) | Rate | Nonverbal | Whose voice |
|---|---|---|---|---|---|---|
| Yume 2.mp3 | 9.9 s | none (one scream) | 674 Hz, 475-771 | n/a | scream only | n/a |
| Yume 4.m4a (really mp3) | 30.3 s | Japanese | 250 Hz, 164-420 (16 st) | 4.8 morae/s (pauses included) | a weak breath, nothing clean | female; same voice as 44700 (0.98) |
| Yume 5.mp3 | 21.6 s | Japanese | voiced parts at 60-115 Hz | n/a | panting, grunts, sighs | leans male (embedding nearest the male presets); not used |
| Yume 6.mp3 | 17.5 s | Japanese | 185 Hz, 101-512 (mixed) | 4.3 morae/s | none | mostly male (0.81-0.87 to the male presets) |
| 44700.mp3 | 727.6 s | Japanese | 263 Hz, 106-496 | 5.5 morae/s | 22 sigh and 77 breath windows; one small laugh (フフッ, 592.3 s) | female; same voice as Yume 4 |
| Her current voice (bundled) | test lines | Japanese | 229 Hz, 205-266 (4.5 st) | 5.9 morae/s | her own breath bank | her voice actress |

How it was measured: whisper small for language and text, pyin for pitch, morae from Open JTalk, AudioSet AST for laughs, sighs, breaths and screams (1 s windows), WavLM-base-plus-sv for speaker similarity.

Speaker similarity (cosine):
- Her current voice against Yume 4 / 44700: 0.87 / 0.85. That is right at this model's same-speaker line, so I can't tell whether the clip voice is her voice actress.
- Supertonic preset 0 against her current voice / Yume 4 / 44700: 0.91 / 0.90 / 0.90.

Do the clips fit her better? Yume 4 and 44700 have a brighter, more animated voice than her bundled one:
- higher median pitch (250-263 Hz against 229)
- a much wider range (16-27 semitones against 4.5)
- a bit slower (5.5 against 5.9 morae/s)

That fits the bold, loud gyaru better than her current, flatter delivery. But 44700 is a reel of anime/game lines (fantasy terms, many characters' scripts), which looks like a professional voice actress's work. Yume 2, 5 and 6 are a scream and mostly other (male) voices. I would not swap her voice for the clips without knowing whose voice it is and that she agrees.

## 2. Nonverbal cuts (voice-analysis/cut_nonverbal.py)

The cuts come from 44700, where digital silence between lines gives clean edges. They are in voice-ref/nonverbal/ (44.1 kHz wavs):
- breath_catch, breath_soft, breath_quick, breath_deep
- sigh_1, sigh_2
- laugh_1 (0.7 s), laugh_2 (1.3 s, a double puff)

There are no other laughs in any clip.

Cuts from Yume 5 are kept aside in voice-ref/nonverbal/from_yume5 and are not used, because that voice leans male.

In the app, the cuts are used only by the optional voice pack:
- the four breaths are its breath bank (assets/supertonic/breaths)
- laugh_1 and sigh_1 play where her line ends in a laugh or starts with a sigh (assets/supertonic/nonverbal)

Her own voice keeps her actress's own breaths. Mixing another speaker's breath into her VITS voice would sound like two people. These assets are gitignored like own_voice. They are in the APK but not in the patch or bundle.

## 3. Supertonic 3 voice pack (optional, downloaded on demand)

- **What it is.** sherpa-onnx int8 export, 2026-05-11. Six files, about 145 MB, pinned to Hugging Face revision cca5a0e6 with sha256 checks.
  - Downloaded only when he taps GET in Settings > Persona, under her own-voice switch. It waits for Wi-Fi unless he taps for mobile data.
  - It resumes after interruption, lives in no-backup storage, and can be deleted.
  - Code license MIT, model license OpenRAIL-M.
- **Switch.** personaVoicePack, off by default. It works only while her own voice is on.
  - If the pack is missing, fails to load, or the switch is off, her own voice speaks.
  - The system TTS never speaks her lines (PackOrOwn).
- **Cloning.** Supertonic's public release has no voice cloning: no reference-audio input and no style encoder. Supertone's Voice Builder is a separate paid service. So the clips could not be used as her reference.
  - Even if they could, OpenRAIL-M forbids impersonating someone without their consent, and the clip voice's owner is unknown.
  - So the clips steer the pack. They are not cloned.
- **Her style.**
  - Preset 0 is the one nearest both her own voice and the clips. It is extracted as a one-speaker style file (assets/supertonic/her_style.bin, 51,760 bytes).
  - Settings in her_voice.json:
    - pitch +1 semitone. Each semitone of this resampling shift costs about 0.03 of similarity to her voice, so it stops at one.
    - pace 0.86, to get from preset 0's 6.9 morae/s to about 5.9.
    - level 0.8, near her own voice's loudness.
    - 8 steps.
- **Accent.** Her English goes through her own katakana reading and the gyaru sentence ends, and is said as Japanese. The model's native English would drop her accent.
  - Spaces between katakana words are removed, because the model reads them as noise.
  - Setting `"english": "native"` in her_voice.json gives the model's own English instead.
- **Laugh and sigh.** A typed laugh at the end of a line (haha, www) or a sigh at the start (haa..., はぁ) plays the cut sound. Without the cuts it falls back to the model's tags.
- **Breaths.** The pack voice uses the cut breaths.

## 4. Prosody and identity (committed earlier in this version)

- **GyaruProsody** (own voice, katakana path):
  - じゃん, くない, でしょ, っしょ and じゃね at the end of a sentence rise.
  - A sentence ending in ね, よ, よね or ねえ is drawn out and stays a statement.
  - Everything else falls: confident, no up-talk.
- **Card lines (first person):** gyaru who drifts around Tokyo; confident and bold; dropout; changed hard around when she dropped out; her accented English and its intonation.
- **HerSelf.WHO:** the same facts in her self-model, placed first in the preamble.
- **Nothing sexual or content-related was added.** Content handling is unchanged. No sex-work or parasite material.

## Questions

1. **College or academy?** Her files say she left a private girls' academy (high school) in autumn 2025 and never sat the university test. The card says "dropout" to match that. Should it be "college dropout" instead? That would contradict her history.
2. **Whose voice is in 44700 and Yume 4?** Is it her voice actress, and has she agreed to her laugh, sighs and breaths being played in the app? Until that's answered they are used only in the optional pack, which is off by default.
3. **Pitch.** +1 semitone is conservative. The clips sit about +6 semitones above preset 0, but resampling that far makes her sound like a different, smaller person.
