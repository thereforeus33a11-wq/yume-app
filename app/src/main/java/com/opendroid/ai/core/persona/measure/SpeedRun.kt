package com.opendroid.ai.core.persona.measure

/**
 * Her brain's speed and cache on one model (D37, D38): [CALLS] calls the size of a listening
 * beat (about [PREFIX_TOKENS] tokens in, at most [MAX_TOKENS] out, thinking off as her replies
 * ask it on that model), one in flight and no closer together than her beats would come
 * ([MeasureMaths.BEAT_MILLIS]), each with the stable prefix first and the window growing by
 * one pair a call, append-only, as her beats will grow it (§2.4). The first call meets the
 * prefix new, so it shows a cold start; the rest show what the cache does.
 *
 * The prefix is a test text this build makes ([prefix]): numbered lines of plain words from
 * a fixed list, opened by the run's own id so that no earlier run's cache is met. Nothing of
 * his and nothing of hers is in it, and what the model writes is counted and dropped (I8).
 */
class SpeedRun(
    private val wire: MeasureWire,
    private val pause: suspend (Long) -> Unit
) {

    /** What one model's run came to: every call's numbers, and why it stopped early, where it did. */
    class Outcome(
        val model: String,
        val calls: List<MeasureMaths.Call>,
        /** The model turned down her thinking switches, so the rest went without them. */
        val switchesTurnedDown: Boolean,
        val stoppedBecause: String?,
        /** What the last answer's headers said is left of his limits; null where none said. */
        val limits: RateLimits.Headers?
    )

    /** Measures [model] with her [options] for it and his [providerOptions]; [onCall] is told of each call as it ends. */
    suspend fun run(
        model: String,
        runId: String,
        options: String?,
        providerOptions: String?,
        onCall: suspend (Int, MeasureMaths.Call) -> Unit
    ): Outcome {
        val prefix = prefix(runId, PREFIX_TOKENS)
        val calls = ArrayList<MeasureMaths.Call>()
        var switches = true
        var turnedDown = false
        var failuresInARow = 0
        var stopped: String? = null
        var limits: RateLimits.Headers? = null
        var lastStart = Long.MIN_VALUE
        var call = 0
        while (call < CALLS) {
            if (lastStart != Long.MIN_VALUE) {
                val wait = MeasureMaths.BEAT_MILLIS - (wire.nanos() - lastStart) / 1_000_000
                if (wait > 0) pause(wait)
            }
            lastStart = wire.nanos()
            val body = MeasureCalls.body(
                model = model,
                messages = messages(prefix, call),
                maxTokens = MAX_TOKENS,
                temperature = TEMPERATURE,
                options = options,
                providerOptions = providerOptions,
                cacheKey = cacheKey(runId, model),
                thinkingSwitches = switches
            )
            val sent = MeasureCalls.send(wire, body)
            sent.streamed.limits?.let { limits = it }
            if (!sent.call.ok && call == 0 && switches && MeasureCalls.turnsDownAnOption(sent.streamed.code)) {
                // Turned down at the first call: asked again once without her thinking switches.
                switches = false
                turnedDown = true
                continue
            }
            calls += sent.call
            onCall(call, sent.call)
            call++
            if (sent.call.ok) {
                failuresInARow = 0
            } else {
                failuresInARow++
                if (MeasureCalls.stopsTheRun(sent.streamed.code) || failuresInARow >= MAX_FAILURES_IN_A_ROW) {
                    stopped = "stopped at call $call of $CALLS: " + MeasureCalls.failureWords(sent)
                    break
                }
            }
        }
        return Outcome(model, calls, turnedDown, stopped, limits)
    }

    companion object {
        /** Calls a model is measured with: twenty, as D38 asks. */
        const val CALLS = 20

        /** About as large as a listening beat's prompt (§2.4). */
        const val PREFIX_TOKENS = 25_000

        /** About as much as a listening beat writes. */
        const val MAX_TOKENS = 60

        const val TEMPERATURE = 0.8f

        private const val MAX_FAILURES_IN_A_ROW = 3

        /** The cache key of a run: its own id and the model, nothing of anyone. */
        fun cacheKey(runId: String, model: String): String = "measure-$runId-$model"

        /** What each call asks: one short paragraph, so that it writes until its room runs out. */
        fun ask(call: Int): String =
            "[beat ${call + 1}] A test of speed. Write one short paragraph of about fifty plain words about the weather. Nothing else."

        /** What stands in the window for an earlier call's answer: a fixed line, so the window grows the same way every run. */
        fun answered(call: Int): String = "(beat ${call + 1}: answered)"

        /** The messages of call [call]: the prefix, every earlier call's pair, then this call's ask. */
        fun messages(prefix: String, call: Int): List<Map<String, Any>> = buildList {
            add(MeasureCalls.message("system", prefix))
            for (earlier in 0 until call) {
                add(MeasureCalls.message("user", ask(earlier)))
                add(MeasureCalls.message("assistant", answered(earlier)))
            }
            add(MeasureCalls.message("user", ask(call)))
        }

        private val WORDS = (
            "amber apple arch autumn bark basket beach bell bench berry birch bird blanket boat bottle branch bread bridge " +
                "brook brush bucket cabin candle canyon card carpet castle cedar chair chalk cherry chimney cliff clock cloud " +
                "coast coat comet copper corn cotton creek crystal cup curtain daisy dawn desk dew door dune dust eagle ember " +
                "fable feather fence fern field flag flame flint flower fog forest fountain fox garden gate glass glove grain " +
                "grass gravel harbor harvest hat hazel hill hive horizon island ivy jar kettle key kite ladder lake lamp lantern " +
                "leaf ledge lemon letter light lily linen map maple market meadow mill mirror mist moon moss mountain needle " +
                "nest night oak oar ocean orchard owl paddle paper path pearl pebble pencil pepper pier pillow pine plank plum " +
                "pond porch quilt rain reed ribbon ridge river road rock roof rope rose saddle sail salt sand shell shelf shore " +
                "silk silver sky slate snow spoon spring spruce star stone storm stream street sun swan table thread tide " +
                "timber tower trail tree tulip valley vase velvet village vine violet wagon wall water wave wheat wheel willow " +
                "window wind wing winter wood wool yard"
            ).split(' ')

        /** What a line of the prefix costs besides its words: its number, the colon, the stop and the line break. */
        private const val LINE_TOKENS = 6

        /** What the opening line costs. */
        private const val OPENING_TOKENS = 24

        /**
         * About how many tokens [prefix] is: each word of the fixed list is one token in the
         * tokenizers of today's models, and each line costs [LINE_TOKENS] besides. Venice's own
         * count comes back with every call and is the one shown.
         */
        fun approxTokens(prefix: String): Int = prefix.lines().drop(1).filter { it.isNotBlank() }
            .sumOf { line -> line.substringAfter(':').trim().removeSuffix(".").split(' ').count { it.isNotEmpty() } + LINE_TOKENS } + OPENING_TOKENS

        /**
         * The test prefix of a run: a line naming [runId] and saying what this is, then
         * numbered lines of eight to sixteen words from a fixed list in an order drawn from
         * [runId], until it comes to about [tokens] tokens ([approxTokens]). The same id gives
         * the same text.
         */
        fun prefix(runId: String, tokens: Int): String {
            val out = StringBuilder()
            out.append("Test text for a measure of speed, run ").append(runId)
                .append(". It means nothing: numbered lines of plain words.\n")
            var count = OPENING_TOKENS
            var seed = runId.hashCode().toLong() and 0xFFFF_FFFFL
            fun next(bound: Int): Int {
                seed = (seed * 6364136223846793005L + 1442695040888963407L)
                return ((seed ushr 33) % bound).toInt()
            }
            var line = 1
            while (count < tokens) {
                out.append("Line ").append(line).append(':')
                val words = 8 + next(9)
                repeat(words) { out.append(' ').append(WORDS[next(WORDS.size)]) }
                out.append(".\n")
                count += words + LINE_TOKENS
                line++
            }
            return out.toString()
        }
    }
}
