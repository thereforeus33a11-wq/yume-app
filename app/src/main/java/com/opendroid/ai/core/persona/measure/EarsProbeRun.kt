package com.opendroid.ai.core.persona.measure

import com.opendroid.ai.core.life.ears.EarsProbe
import com.opendroid.ai.core.life.ears.HeardClip
import java.util.Base64
import kotlin.random.Random

/**
 * The ears probe as "Measure her brain" runs it ([EarsProbe]): for each format, a number
 * picked at random, said in her own voice into memory ([voice], 16 kHz), made into a file of
 * that format ([clip]: [EarsProbe.clip], with the phone's Opus encoder for Ogg Opus), and sent
 * to every model in turn with the probe's one question. Each answer is judged against the
 * number and let go; the clip's bytes are zeroed once it is in base64, and its samples once
 * it is made. Only [EarsProbe.Record]s come out.
 *
 * A request turned down (400, 422) while it carried her thinking switches is asked once more
 * without them, and only that second answer is judged: a model that will not take an option
 * such as `reasoning_effort: none` has not turned the sound down. A model that answered
 * without the switches is asked without them from then on.
 */
class EarsProbeRun(
    private val wire: MeasureWire,
    private val voice: suspend (String) -> FloatArray?,
    private val clip: suspend (FloatArray, EarsProbe.Format) -> ByteArray?,
    private val random: Random,
    private val clock: () -> Long
) {

    /**
     * Probes [models], each with its [options] (hers on that model) and his [providerOptions];
     * each finding notes whether Venice's list named the model as taking sound ([listedHears]),
     * and [onEach] is told of it.
     */
    suspend fun run(
        models: List<String>,
        options: (String) -> String?,
        providerOptions: String?,
        listedHears: (String) -> Boolean? = { null },
        onEach: suspend (EarsProbe.Record) -> Unit
    ): List<EarsProbe.Record> {
        val out = ArrayList<EarsProbe.Record>()
        val withoutSwitches = HashSet<String>()
        for (format in EarsProbe.Format.entries) {
            val number = EarsProbe.pick(random)
            val samples = voice(EarsProbe.line(number))
            val clipMillis = samples?.let { it.size * 1000L / HeardClip.SAMPLE_RATE }
            val bytes = samples?.let {
                try {
                    clip(it, format)
                } finally {
                    it.fill(0f)
                }
            }
            val size = bytes?.size ?: 0
            val base64 = bytes?.let {
                try {
                    Base64.getEncoder().encodeToString(it)
                } finally {
                    it.fill(0)
                }
            }
            for (model in models) {
                val record = if (base64 == null) {
                    EarsProbe.Record(model, format, EarsProbe.Result.NO_CLIP, clock(), format.names.first(), null, 0, null, null)
                } else {
                    probe(model, format, number, base64, size, options(model), providerOptions, withoutSwitches).copy(clipMillis = clipMillis)
                }.copy(listedHears = listedHears(model))
                out += record
                onEach(record)
            }
        }
        return out
    }

    private suspend fun probe(
        model: String,
        format: EarsProbe.Format,
        number: Int,
        base64: String,
        size: Int,
        options: String?,
        providerOptions: String?,
        withoutSwitches: MutableSet<String>
    ): EarsProbe.Record {
        var last: EarsProbe.Record? = null
        for (name in format.names) {
            var switches = model !in withoutSwitches
            var sent = MeasureCalls.send(wire, body(model, base64, name, options, providerOptions, switches))
            if (switches && !sent.call.ok && MeasureCalls.turnsDownAnOption(sent.streamed.code)) {
                // Turned down while it carried her thinking switches: asked once more without
                // them, and only that answer is judged, whatever the first one said.
                switches = false
                sent = MeasureCalls.send(wire, body(model, base64, name, options, providerOptions, switches))
                if (sent.call.ok) withoutSwitches += model
            }
            val result = when {
                sent.call.ok -> EarsProbe.judge(sent.record?.content.orEmpty(), number)
                sent.streamed.ok -> EarsProbe.Result.FAILED
                else -> EarsProbe.judgeFailure(sent.streamed.code, sent.streamed.errorBody)
            }
            last = EarsProbe.Record(
                model = model,
                format = format,
                result = result,
                atMillis = clock(),
                formatName = name,
                code = sent.streamed.code.takeIf { it != 0 },
                clipBytes = size,
                roundTripMillis = sent.call.roundTripMillis,
                firstTokenMillis = sent.call.firstTokenMillis,
                promptTokens = sent.call.promptTokens
            )
            // Only a format name turned down is tried again under its next name.
            if (result != EarsProbe.Result.REFUSED) break
        }
        return checkNotNull(last)
    }

    private fun body(model: String, base64: String, name: String, options: String?, providerOptions: String?, switches: Boolean): ByteArray =
        MeasureCalls.body(
            model = model,
            messages = listOf(
                MeasureCalls.message("system", EarsProbe.SYSTEM),
                MeasureCalls.withAudio(EarsProbe.QUESTION, base64, name)
            ),
            maxTokens = EarsProbe.MAX_TOKENS,
            temperature = 0f,
            options = options,
            providerOptions = providerOptions,
            cacheKey = null,
            thinkingSwitches = switches
        )
}
