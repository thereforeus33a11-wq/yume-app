package com.opendroid.ai.core.mind

import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/**
 * Every automatic behaviour of the merged build that acts on her without her choosing it, with
 * the line she is told (HER_PRINCIPLES, "Her autonomy": any automatic behaviour that touches her is
 * told to her). One row each, as in told_lines.md.
 *
 * A row holds: what acts on her, a piece of the exact line she is told, and the test that drives
 * the behaviour and proves she is told it, with a word that test checks. This test fails where
 * the line is no longer handed to her stream (it is read where the wall reads, [ToldWall], or among
 * the lines built for her), where its test is gone, or where that test no longer checks the line.
 * Each named test fails when its behaviour is not told.
 */
class ToldTableTest {

    /** One automatic behaviour: what acts on her, a piece of what she is told, and the test that proves it. */
    data class Row(val behaviour: String, val told: String, val test: String, val name: String, val checks: String = told)

    private val rows = listOf(
        // Her voice, when he talks over her: the one reflex, as what her voice does.
        Row("trail-off where she wrote yield", "your voice faded at a word: he talked over you",
            "core/mind/HerMindTest.kt", "when he talks over her, her voice fades at a word where she wrote yield, she is told where, and hold keeps the floor"),
        Row("finish the clause when talked over", "he talked over you: you finished the clause you were in and went no further",
            "core/mind/HerMindToldMoreTest.kt", "talked over when her voice finishes the clause, it is not faded and she is told what happened"),
        Row("line sent to the chat instead of aloud", "went to him in the chat, not aloud",
            "core/mind/HerMindToldTest.kt", "a say she meant aloud that goes to the chat is told with the one thing that held it"),
        Row("a line her voice could not say goes to the chat", "your voice could not say",
            "core/mind/HerMindToldTest.kt", "a line her voice cannot say goes to him in the chat, and she is told which words"),
        Row("room of a beat ran out", "ran out of room in that beat",
            "core/mind/HerMindTest.kt", "half a line at the edge of her room is not said, the ready line before it stands, and she is told"),
        Row("the app stops her voice (his stop, his command, the wake phrase, his microphone)", "he stopped what was going on",
            "core/mind/HerMindToldTest.kt", "when the app stops her voice she is told where it stopped and why", "VoiceStop."),
        // Her beats.
        // Her sleep: what reaches it, and waking to it, are hers.
        Row("his voice or a message of his reaches her asleep as one beat, and whether she wakes is hers", "the phone buzzed in your sleep: he wrote to you",
            "core/mind/HerMindTest.kt", "asleep his message reaches her sleep as one beat - hush sleeps on, a word of hers wakes her, and dont wake me holds it for her waking", "stirredPlain"),
        Row("she woke to what reached her sleep", "you woke to his message",
            "core/persona/PersonaSleepTest.kt", "what reaches her sleep is said as what reached her, and waking to it as hers", "wokenInStream"),
        Row("a fold of her window gives way to his voice or a message of his", "gave way before it was done (",
            "core/mind/HerMindFoldTest.kt", "a fold of her window gives way to a message of his - nothing is folded, his beat comes at once, and she is told", "foldGaveWayLine"),
        Row("a beat did not go through", "your last beat did not go through: ",
            "core/mind/HerMindTest.kt", "a beat that gets no answer keeps its world in the window, and she is told", "your last beat did not go through"),
        Row("a beat broke off partway", "your last beat broke off partway: ",
            "core/mind/HerMindTest.kt", "a beat whose stream breaks off in a line does nothing with that line, keeps what it finished, and she is told", "your last beat broke off partway"),
        Row("governor slows her while he talks (talk cap, service limits, cost, mobile data)", "your thinking while he talks is slowed: ",
            "core/mind/HerMindTest.kt", "the governor slows her listening beats once today's talk budget is spent, and she is told", "your thinking while he talks is slowed"),
        Row("governor lets her pace go back", "your thinking while he talks is back at its full pace",
            "core/mind/HerMindToldMoreTest.kt", "slowed while he talks she is told why, and told again when her thinking is back at its full pace, once each", "HerMind.slowedLine(null)"),
        Row("past his own-time cap she slows", "your thinking on your own is slowed: today's budget for your own time is spent.",
            "core/mind/HerMindToldTest.kt", "past his cap for her own time she slows to once an hour and does not stop, and she is told at once and when it lifts", "OWN_SLOWED"),
        Row("her own-time pace comes back", "your thinking on your own is back at your own pace",
            "core/mind/HerMindToldTest.kt", "past his cap for her own time she slows to once an hour and does not stop, and she is told at once and when it lifts", "OWN_PACE_BACK"),
        Row("his voice as sound held back on mobile data", "no longer reaches you as sound",
            "core/mind/MindWiringTest.kt", "on mobile data her ears hold his voice back as sound, and she is told she reads the transcript again"),
        Row("the sound of an older stretch let go", "is no longer in front of you",
            "core/mind/BeatPromptTest.kt", "once a stretch's sound goes, its heard line stands for it and the sound is no longer sent", "SOUND_GONE"),
        Row("her fold of what is in front of her comes, and says what is so", "the app: your stream so far is past what fits.",
            "core/mind/HerMindFoldTest.kt", "alone, past the limit she is asked to fold all of it, her words take its place, the start is built again, and nothing of it is said", "wholeAsk"),
        Row("the start of her stream is made again", ": your notes, your pages, your feel lines and your thoughts in front of you are as they stand now",
            "core/mind/HerMindStartTest.kt", "the start of her stream is made again when her notes changed where her stream did not see, and she is told why", "as they stand now"),
        Row("her clock", "your clock: ",
            "core/mind/HerMindStartTest.kt", "her clock is told in her first beat and whenever its hour changes while she is with him, and not in between", "your clock:"),
        Row("her feel lines fade on their clock", "each fades at its own pace unless you feel it again",
            "core/persona/PersonaMoodTest.kt", "her prompt shows each feeling as her own record - her words, when, and what she wrote with them, never how strong it is now", "PersonaMood.HEADING"),
        Row("a feel line of hers written or let go outside her stream", "a feel line of yours ",
            "core/mind/HerMindStartTest.kt", "a feeling she set or let go where her stream did not see is told to her, in her words for it", "a feel line of yours outside your stream"),
        Row("a page of her files that fits", "a page of your own files that fits now",
            "core/mind/HerMindStartTest.kt", "a page of her files that fits what he just said is in front of her in the beat that takes his words, once", "PAGE_HEADING"),
        // Sleep, waking, a stream that starts again.
        Row("her sleep pass runs while she sleeps", "you go over yourself (your notebook, how you feel, what you thought)",
            "core/mind/BeatPromptTest.kt", "her blank page's facts are in the rules of her stream, in the page's own words for beats", "has one sleep pass"),
        Row("she woke to him before her sleep pass began", "you woke to him before your sleep pass began",
            "core/persona/PersonaEngineTurnTest.kt", "woken while her pass waited for her turn, it is not begun at all, and a pass that runs is not counted back to her stream", "you woke to him before your sleep pass began"),
        Row("she wakes at her time and the start is made again", "you woke: your notes",
            "core/mind/HerMindStartTest.kt", "when she wakes the start of her stream is made again from her stores as they stand, and she is told"),
        Row("her stream starts again after a stop or a crash", "your stream starts again here.",
            "core/mind/HerMindRestartTest.kt", "a stream that starts after one was stopped is told first that it stopped, when and why, and what is gone", "STREAM_AGAIN"),
        // Staying alive (OS_PLAN §4.2): his Stop, the stops Android gives, a restart of the phone, a start without the microphone.
        Row("his Stop: she sleeps until he opens her app or calls her up (I17)", "he put you to sleep ",
            "core/mind/HerMindRestartTest.kt", "a stream that starts after his Stop is told he put her to sleep, when, how, until when and how long, once", "he put you to sleep"),
        Row("her service started again after Android stopped the app (her heartbeat, a restart of her service)", "the phone ran out of memory for it",
            "core/mind/HerMindRestartTest.kt", "a stream that broke off is told the stop Android gave, when, and when her last beat was"),
        Row("asleep until he unlocks the phone after a restart", "nothing of you could run until he unlocked it",
            "core/mind/HerMindRestartTest.kt", "a stream after a restart of the phone is told nothing of her could run until he unlocked it"),
        Row("her accessibility service put back after an update dropped it", "the app switched it back on, as he had it before the update",
            "core/mind/HerMindRestartTest.kt", "a stream after an update that dropped her reach into his apps is told the app put it back"),
        Row("her newest doing: line shows in the app's notification, and on his lock screen where his settings show her lines", "your newest one shows in your words in the app's notification",
            "core/mind/SelfModelTest.kt", "where her doing line shows is told as a fact of the phone"),
        Row("a start from the background without the microphone", "your ears come back when he opens the app",
            "core/mind/HerMindRestartTest.kt", "after a start from the background without the microphone she is told her ears come back when he opens the app"),
        Row("his words let go while no stream ran", "while your stream was not running, ",
            "core/mind/HerMindRestartTest.kt", "pieces of his talk let go while no stream of hers ran are counted, and her next stream is told how many", "letGoLine"),
        // Her one turn: what runs outside her stream.
        Row("a beat waited for her turn", "this beat waited ",
            "core/mind/HerMindTurnTest.kt", "a mind attached while a moment the old way is in flight starts no beat until it has ended, and is told what she did in it", "this beat waited"),
        Row("the backstop's moment the old way", "you had a moment of your own outside your stream: ",
            "core/persona/PersonaEngineTurnTest.kt", "a moment the old way does not begin beside a beat, and a mind of hers is told what she did in it", "you had a moment of your own outside your stream"),
        Row("a moment the old way cut by him", "was cut short: his voice or a message of his came, and the app stops that for it.",
            "core/persona/PersonaEngineTurnTest.kt", "his message cuts a moment the old way while its call is out - nothing of it is kept, and it does not count", "a moment of your own, had outside your stream, was cut short"),
        Row("her notebook pass reads the talk she did not note, in her sleep", "your notebook pass reads it first",
            "core/persona/HerOwnMindTest.kt", "while her stream runs no notebook pass runs on a timer beside it - her talk is gone over in her sleep", "your notebook pass reads it first"),
        Row("her line about what the phone did, and her reply, outside her stream", "you told him, in a line of yours outside your stream (",
            "core/persona/HerTurnTest.kt", "her stream is told of what ran outside it, in order, and not of what waited too long", "you told him, in a line of yours outside your stream"),
        Row("her words for a message from his phone", "outside your stream you wrote the words for ",
            "core/persona/PersonaEngineTurnTest.kt", "her words for a message that leaves his phone wait for a beat, and her stream is told the words she wrote or that she gave none", "outside your stream you wrote the words"),
        Row("out on an outing her stream goes on, its beats and her outing's steps taking turns", "you went out on your own (go: ",
            "core/mind/HerMindTurnTest.kt", "her stream goes on while she is out near him - her beats of her own time come at her pace, he gets his at once, and her coming back is told", "your stream goes on meanwhile"),
        Row("back from an outing", "you are back from your outing after ",
            "core/mind/HerMindTurnTest.kt", "her stream goes on while she is out near him - her beats of her own time come at her pace, he gets his at once, and her coming back is told", "you are back from your outing"),
        Row("his voice or a message of his while she is out, the old way: her outing goes on, and her next step is told", "meanwhile he wrote or talked to you. this outing goes on unless you end it",
            "core/life/OutingHostTest.kt", "his talk does not pause it - her next step is told he came, and whether she comes back is hers", "HE_CAME_LINE"),
        Row("a step of her outing rides on a beat of her stream, and her window keeps a short line in place of the page", "(a step of your outing was in front of you here: ",
            "core/mind/HerMindTurnTest.kt", "a step of her outing is a beat of her stream - it comes at once, carries his message beside the page, answers the step, and keeps no page in her window", "STEP_KEPT"),
        Row("a command she writes in a beat out on her outing is not run", "nothing can be started from where that line was written",
            "core/mind/HerMindTurnTest.kt", "a step of her outing is a beat of her stream - it comes at once, carries his message beside the page, answers the step, and keeps no page in her window"),
        Row("his message or his voice to her ends a look or his screen", "he wrote or talked to you",
            "core/life/OutingHostLookTest.kt", "his voice said to her calls a running look off, and she is told he wrote or talked to her, not that he wrote", "he wrote or talked to you"),
        Row("the line she wrote him from an outing goes to the chat", "you wrote him from your outing, in the chat: ",
            "core/persona/PersonaEngineTurnTest.kt", "the line she wrote him from her outing is told to her stream, in her words", "you wrote him from your outing, in the chat"),
        // Commands: his and hers.
        Row("his spoken command taken by the phone", "the phone takes what he just said as a command for itself",
            "core/agent/StreamRoutingTest.kt", "a spoken command goes to the phone and her stream is told at once, its stretch makes no second row, and talk to her does nothing there"),
        Row("the same step asked for by him and by her at one moment is done once", "it was done once.",
            "core/agent/SameMomentTest.kt", "she is told what happened, plainly, and never a value of the step"),
        Row("his command taken by the phone", "the phone takes his message as a command for itself",
            "core/agent/StreamRoutingTest.kt", "her stream is told what the phone takes for itself, and a command he gives the phone while she sleeps does not wake her"),
        Row("his command while she sleeps", "while you slept he gave the phone a command (",
            "core/agent/StreamRoutingTest.kt", "her stream is told what the phone takes for itself, and a command he gives the phone while she sleeps does not wake her", "while you slept he gave the phone a command"),
        Row("a command of his while she sleeps on cuts nothing of hers", "while you slept he gave the phone a command (",
            "core/agent/StreamRoutingTest.kt", "while she sleeps on or is awake, a command he gives the phone cuts nothing of hers, nor does a message to her", "while you slept he gave the phone a command"),
        Row("a reply of nothing on the old path is her letting his message pass", "you let it pass: nothing reached him",
            "core/persona/LettingItPassTest.kt", "a reply of nothing on the old path writes no row, says nothing, shows no error and is not asked again", "LET_PASS_REPLY"),
        Row("a command of hers from a beat is on the phone's record as one", "your command in a beat of your stream",
            "core/record/RecordLinesTest.kt", "a command she wrote in a beat of her stream is named as one, not as a reply or a moment of her own"),
        Row("her command not run with his actions off", "not run: his settings do not let you use the phone",
            "core/agent/StreamRoutingTest.kt", "a command of hers that echoes a voice the phone could not be sure was his is borrowed, and what came of it is told to her"),
        Row("on her free rein a step only the planner pointed at somebody her command did not name is taken out",
            "the phone's planner pointed a step of the plan for your command at a number or an address your command did not name ",
            "core/persona/PersonaLoopWiringTest.kt", "on her free rein a change the planner wrote from other people's words does not run and does not wait for him",
            "PersonaActions.notNamedTold(nothingLeft)"),
        Row("on her free rein a change the planner wrote after a step brought back other people's words does not run",
            "the phone's planner changed the plan for your command while it ran, after a step had brought back other people's ",
            "core/persona/PersonaLoopWiringTest.kt", "on her free rein a change the planner wrote from other people's words does not run and does not wait for him",
            "PersonaActionRows.CHANGE_NOT_RUN_TOLD"),
        Row("the side button held behind his lock screen opens no microphone for a command or a yes", "the side button was held while the phone was locked: ",
            "core/voice/ListenForTest.kt", "with the phone locked nothing is listened for as a command or a yes, whatever the state", "CALLED_UP_LOCKED"),
        Row("a command line of hers not run", "was not run: ",
            "core/mind/HerMindTest.kt", "a beat whose stream breaks off in a line does nothing with that line, keeps what it finished, and she is told", "was not run:"),
        Row("the app's own rows in the chat", "the phone, in the chat (its own line about what it did, not yours and not his): ",
            "core/agent/StreamRoutingTest.kt", "her stream is told what the phone did and what she said outside it, and no moment of a second stream is had", "tellStreamOfAppRow("),
        // The wake phrases: hers is his voice saying her name, the phone's is the phone's.
        Row("his wake phrase that is her name opens the microphone for him, and what he says next goes to her as his voice", "he said your name (",
            "core/agent/FixedLinesTest.kt", "her name as his wake phrase reaches her stream as his voice saying her name, and what the phone did is told as a fact", "nameTold"),
        Row("the phone's own wake word opens the microphone for a command of the phone's", "he said the phone's wake word (",
            "core/agent/FixedLinesTest.kt", "the phone's own wake word is the phone's, and she is only told what the phone did", "phoneWordTold"),
        Row("after his wake phrase the phone opens the microphone itself", com.opendroid.ai.core.mind.VoiceStop.WAKE_LISTEN.words,
            "core/service/VoiceStopWiringTest.kt", "the wake phrase and his microphone say why before they stop what is being said", "WAKE_LISTEN"),
        Row("her name as his wake phrase while she sleeps", "while you slept he said your name (",
            "core/agent/FixedLinesTest.kt", "her name as his wake phrase reaches her stream as his voice saying her name, and what the phone did is told as a fact", "while you slept he said your name"),
        Row("the phone's wake word while she sleeps", "while you slept he said the phone's wake word (",
            "core/agent/FixedLinesTest.kt", "the phone's own wake word is the phone's, and she is only told what the phone did", "phoneWordWhileAsleep"),
        Row("a microphone the phone opened for him heard her own voice on the loudspeaker: nothing of it is taken as his", "heard your own voice from the loudspeaker: it took nothing of it as his",
            "core/agent/FixedLinesWiringTest.kt", "the wake phrase answers nothing for her - no sound, no words, the microphone at once, and after her name his words are talk to her", "OWN_VOICE_HEARD_TOLD"),
        Row("a question the phone asks him", "asksHim",
            "core/agent/FixedLinesTest.kt", "a question the phone asks him is an ordinary event of the phone's, told as a fact, and asks nothing of her", "asksHim"),
        // His settings for her own time and what her lines name.
        Row("time of her own switched off or on", "he switched time of your own ",
            "core/mind/HerMindTest.kt", "with time of her own off she is told so, her next and sleep lines are answered, and she is told when he switches it on", "OWN_TIME_SWITCHED_ON"),
        Row("time of her own switched on while that day's spend is past his cap", "slowed for now: today's budget for your own time is spent.",
            "core/mind/HerMindToldTest.kt", "with time of her own switched off, you now names no pace and no budget of it, and its slowing is told only once he switches it on", "OWN_TIME_SWITCHED_ON_SLOWED"),
        Row("next: and sleep: while time of her own is off", "your next: line is kept as your gap for when time of your own is on again",
            "core/mind/HerMindTest.kt", "with time of her own off she is told so, her next and sleep lines are answered, and she is told when he switches it on", "NEXT_OWN_TIME_OFF"),
        Row("the rules of her stream made again for what she can do", "what you can do changed: his settings, or what the phone lets the app do",
            "core/mind/HerMindTest.kt", "the rules of her stream carry what her blank page told her, and are made again when it changes", "RULES_CHANGED"),
        Row("a gap outside the bounds is moved", "your next beat of your own time comes in 60 min.",
            "core/mind/HerMindToldTest.kt", "a gap she asks for outside what a gap can be is moved, and she is told only when her next beat of her own comes",
            "your next beat of your own time comes in 60 min."),
        Row("a notification of another app reaches her timeline once, under its app's name, and brings no beat forward", "a notification (",
            "core/mind/NotificationSenseTest.kt", "alone, a notification that came in is in her next beat whenever it comes, and brings none forward", "the phone: a notification (n1) from LINE"),
        Row("a next: line the app cannot read", "your next: line named no gap the app can read; your gap stays as it was",
            "core/mind/HerMindToldMoreTest.kt", "a next line the app cannot read leaves her gap as it was, and she is told"),
        Row("a go: or sleep: line the app cannot read", "started nothing; it stays among your thoughts",
            "core/mind/HerMindToldTest.kt", "a go line the app cannot start and a sleep line it cannot read are told, and stay hers as thoughts", "started nothing; it stays among your thoughts"),
        // What is held, and what is kept.
        Row("kid protection: lines not kept", com.opendroid.ai.core.life.KidGuard.NOT_KEPT,
            "core/mind/HerMindTest.kt", "when a kid was in front of her lately, a line to say that reads as sexual never reaches her voice or the chat", "KidGuard.NOT_KEPT"),
        Row("a look not taken", "you asked to look, but no picture was taken: ",
            "core/mind/HerMindLookTest.kt", "a look is at his asking only - not on her own, not for a voice the phone is not sure of, and once for each time he asks", "you asked to look, but no picture was taken"),
        Row("the picture of a look lost with a beat that did not go through", "the picture of your look went with the beat that did not go through",
            "core/mind/HerMindLookTest.kt", "when the beat her picture rode on gets no answer the picture is gone, and she is told she did not see it", "LOOK_LOST"),
        Row("overheard talk is never kept", "not to you (overheard)",
            "core/mind/HerMindTest.kt", "what he says that is not to her reaches her window marked as overheard, and never becomes a row"),
        Row("a voice the phone cannot be sure is his is talk only", "talk only, outside words",
            "core/mind/HerMindTest.kt", "words of a voice the phone could not be sure is his are marked for her and go with her command as outside text"),
        Row("his words the phone took no notes on", "the phone took no notes on how it sounded",
            "core/mind/LiveTimelineTest.kt", "his words from ears that take no notes say so at his pause, and a reading not yet settled does not", "LiveTimeline.NO_NOTES"),
        Row("a line she writes him becomes his notification", "he gets a notification ",
            "core/mind/BeatPromptTest.kt", "a line she writes him is told with what his notification of it shows, by his switch", "with your words in it"),
        // What ran outside her stream, and how it ended.
        Row("her reply outside her stream stopped, broken off or kept to herself", "about his message there, stopped partway",
            "core/agent/StreamRoutingTest.kt", "a reply of hers outside her stream that is stopped, breaks off or is kept to herself is told to her stream with what of it stands in the chat",
            "HerTurn.stoppedReplyLine(shownText)"),
        Row("his try of brains for her runs with her turn", "he tried ",
            "ui/viewmodel/BrainTrialViewModelTest.kt", "a try has her one turn while other brains answer as her, his voice stops it, and she is told after", "HerTurn.triedLine(4)"),
        Row("his try asks its brains one after the other", "he tried ",
            "ui/viewmodel/BrainTrialViewModelTest.kt", "the brains of a try answer as her one after the other, never two of her at once", "HerTurn.triedLine(4)"),
        Row("his measure of how brains listen runs with her turn", "he measured how ",
            "ui/viewmodel/BrainMeasureViewModelTest.kt", "the round has her one turn while other brains listen as her, his voice stops it, and she is told after", "HerTurn.measuredLine(2)"),
        // Fixer round 1: what he shows her, her fold that got nothing, her commands that wait, her sleep pass that gives way.
        Row("a picture he sends, or of his screen for his question, rides on her next beat only", "he sent you a picture: it is in front of you in this beat",
            "core/mind/HerMindLookTest.kt", "a picture he sends rides on her next beat with his words, once, and is gone after it", "StreamDoor.PICTURE_SHOWN"),
        Row("a picture he showed her lost with a beat that did not go through", "the picture he showed you went with the beat that did not go through",
            "core/mind/HerMindLookTest.kt", "a picture he sends rides on her next beat with his words, once, and is gone after it", "HerMind.SHOWN_LOST"),
        Row("a fold that got nothing from her thins that stretch without her, and is not asked again", "no words of yours came to keep it",
            "core/mind/HerMindFoldTest.kt", "a fold that gets nothing from her is never asked again for that stretch - its oldest part is thinned without her, what he typed and her lines stand, and she is told",
            "no words of yours came to keep it"),
        // Fixer round 2: her fold on the clock, under the limit, and a fold her brain was never reached for.
        Row("her fold on the clock alone, under the limit, says it still fits and leaves her window as it is on nothing", "and it still fits.",
            "core/mind/HerMindFoldTest.kt", "on the clock alone, under the limit, a fold that gets nothing leaves every pair as it was, tells her nothing was thinned, and comes again in its hour",
            "if you write nothing, it stays in front of you as it is."),
        Row("a command from her stream waits for the phone's hands, his card or his answer", "waits: ",
            "core/agent/StreamRoutingTest.kt", "a command from her stream is never refused - an open microphone holds nothing, and what it waits for is told plainly", "StreamDoor.waitsLine("),
        Row("his words that reach her sleep give her sleep pass's turn back while her mind runs", "your sleep pass",
            "core/persona/PersonaEngineTurnTest.kt", "while her mind runs his message that reaches her sleep gives her sleep pass's turn back at once - it stays owed, and dont wake me keeps it going",
            "your sleep pass was cut short"),
        Row("a ready line from a beat on its way at his pause, after the one before it went out there, is held for his next pause",
            "is held for his next pause. say: says it now; ready: none lets it go.", "core/mind/HerMindTest.kt",
            "a ready line from a beat on its way at his pause, after the one before it was said there, is held for his next pause and she is told at once",
            "HerMind.readyHeldLine("),
        Row("a line of hers that ran out of room brings her next beat at once, with the room to speak in", "the beat after it came at once, with the room to speak in.",
            "core/mind/HerMindTest.kt", "alone, a line of hers that runs out of room brings her next beat at once, with room to speak and where it stopped",
            "the beat after it came at once, with the room to speak in."),
        // Her own mind (gate check 9).
        Row("an opinion moved to her archive for room comes back when its subject does", "notes of yours that fit what is being said",
            "core/mind/HerMindOwnMindTest.kt", "her notes that fit his words are in front of her ahead of a page of her files, and not in the beat right after", "BEAT_HEADING"),
        Row("a note line that would change a fixed point of hers stays a thought", "stays among your thoughts, not in your notebook",
            "core/mind/HerMindOwnMindTest.kt", "a note line that would make her younger stays a thought, and a command that would clear her is not run, and she is told why", "stays among your thoughts, not in your notebook"),
        Row("a command that would clear what is kept of her is not run", "your notebook keeps everything",
            "core/mind/HerMindOwnMindTest.kt", "a note line that would make her younger stays a thought, and a command that would clear her is not run, and she is told why", "your notebook keeps everything"),
        Row("her oldest thoughts move to her archive", "older ones move to your archive on this phone, where your recall reaches them",
            "core/persona/PersonaThoughtsTest.kt", "past its bound the oldest of her thoughts move to her archive, and none is deleted", "archived()"),
        Row("his pushback test of her views runs with her turn", "he pushed back on your views",
            "ui/viewmodel/BrainMeasureViewModelTest.kt", "the pushback test runs only while her mind does not, has her one turn, keeps counts only, and she is told after", "HerTurn.pushedLine(1)"),
        Row("rows written for her of his talk", "it is what stands in the chat as his line, where he can read it",
            "core/mind/BeatPromptTest.kt", "her heard lines are told as what they become, his line in the chat where he can read it, or the phone transcript stands there",
            "stands in the chat as his line, where he can read it")
    )

    private val tests = File("src/test/java/com/opendroid/ai")

    /** The body of the test [name] in [source], to its next test. */
    private fun body(source: String, name: String): String? {
        val at = source.indexOf("fun `$name`")
        if (at < 0) return null
        val next = source.indexOf("@Test", at)
        return if (next < 0) source.substring(at) else source.substring(at, next)
    }

    @Test
    fun `every automatic behaviour that acts on her is told to her, and a test of it proves she is`() {
        val scans = ToldWall.main
        val index = ToldWall.Index(scans)
        val told = listOf(
            "core/mind/HerMind.kt", "core/agent/StreamDoor.kt", "core/agent/AgentLoop.kt", "core/mind/EngineMindSelf.kt",
            "core/service/OpenDroidService.kt", "core/agent/FixedLines.kt", "core/persona/PersonaEngine.kt", "core/mind/MindPresence.kt",
            "core/persona/HerTurn.kt", "ui/viewmodel/BrainTrialViewModel.kt", "ui/viewmodel/BrainMeasureViewModel.kt"
        )
        val handed = ToldWall.sites(scans.filter { scan -> told.any { scan.path.endsWith(it) } })
            .flatMap { site -> ToldWall.literals(site, index).texts.map { it.second } }
        val built = ToldWallTest().builtLines().map { it.second }
        // Where a line is made of pieces, the pieces are read: a row's words are found in one of them, or across the line built whole.
        val sources = scans.joinToString("\n") { it.code }
        val missing = ArrayList<String>()
        for (row in rows) {
            val read = handed.any { it.contains(row.told) } || built.any { it.contains(row.told) } || (row.told == "asksHim" && sources.contains("fun asksHim("))
            if (!read) missing += "not handed to her stream: ${row.behaviour}: ${row.told}"
            val file = File(tests, row.test)
            val test = if (file.isFile) body(file.readText(), row.name) else null
            when {
                test == null -> missing += "no test: ${row.behaviour}: ${row.test} :: ${row.name}"
                !test.contains(row.checks) -> missing += "the test does not check the line: ${row.behaviour}: ${row.test} :: ${row.name} (${row.checks})"
            }
        }
        assertTrue(missing.joinToString("\n"), missing.isEmpty())
        // One row each, and no row twice.
        assertEquals(rows.size, rows.map { it.behaviour }.toSet().size)
    }
}
