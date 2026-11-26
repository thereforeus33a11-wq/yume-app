package com.opendroid.ai.core.persona.measure

import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test
import java.io.File

/** Which brains can be measured: read from Venice's own list at run time, never from a list in this build. */
class MeasureModelsTest {

    private fun model(id: String, privacy: String? = "private", audio: Boolean = false, offline: Boolean = false, type: String = "text", pricing: String? = null) = """
        {"id":"$id","type":"$type","object":"model","model_spec":{
          ${privacy?.let { "\"privacy\":\"$it\"," } ?: ""}
          "offline":$offline,"availableContextTokens":1000000,
          "capabilities":{"supportsVision":true,"supportsAudioInput":$audio},
          ${pricing ?: "\"pricing\":{\"input\":{\"usd\":0.2,\"diem\":0.2},\"output\":{\"usd\":0.9,\"diem\":0.9}}"}
        }}
    """.trimIndent()

    private val list = """{"object":"list","data":[
        ${model("zeta-new-brain")},
        ${model("glm-5-3-flash-uncensored")},
        ${model("xiaomi-mimo-v2-6-flash", audio = true, pricing = "\"pricing\":{\"input\":{\"usd\":0.175},\"output\":{\"usd\":0.35},\"cache_input\":{\"usd\":0.00375}}")},
        ${model("xiaomi-mimo-v2-5", audio = true)},
        ${model("e2ee-deepseek-v4-1-flash-1017-abliterated")},
        ${model("anonymized-one", privacy = "anonymized")},
        ${model("retired-one", offline = true)},
        ${model("unsaid-tier", privacy = null)},
        ${model("an-image-model", type = "image")},
        ${model("glm-5-3-flash-uncensored")},
        {"id":"BAD ID!","type":"text"},
        "not a model"
    ]}"""

    @Test
    fun `Venice's list is read for each text model, its tier, its ears, and its prices`() {
        val listed = MeasureModels.parse(list)!!
        assertEquals(
            listOf("zeta-new-brain", "glm-5-3-flash-uncensored", "xiaomi-mimo-v2-6-flash", "xiaomi-mimo-v2-5", "e2ee-deepseek-v4-1-flash-1017-abliterated", "anonymized-one", "retired-one", "unsaid-tier"),
            listed.map { it.id }
        )
        val mimo = listed.first { it.id == "xiaomi-mimo-v2-6-flash" }
        assertEquals(true, mimo.private)
        assertTrue(mimo.hears)
        assertTrue(mimo.sees)
        assertEquals(1_000_000, mimo.contextTokens)
        assertEquals(MeasureMaths.Prices(0.175, 0.35, 0.00375), mimo.prices)
        assertEquals(MeasureMaths.Prices(0.2, 0.9, null), listed.first { it.id == "zeta-new-brain" }.prices)
        assertEquals(false, listed.first { it.id == "anonymized-one" }.private)
        assertNull(listed.first { it.id == "unsaid-tier" }.private)
        assertTrue(listed.first { it.id == "retired-one" }.offline)
        assertTrue(listed.first { it.id.startsWith("e2ee-") }.encrypted)
        assertNull(MeasureModels.parse("not json"))
        assertNull(MeasureModels.parse("""{"data":"nope"}"""))
        assertEquals(emptyList<MeasureModels.Listed>(), MeasureModels.parse("""{"data":[]}"""))
    }

    @Test
    fun `the measurable are the online Private-tier ones, the plan's three first, and the plan's are ticked only where listed`() {
        val measurable = MeasureModels.measurable(MeasureModels.parse(list)!!)
        assertEquals(listOf("xiaomi-mimo-v2-6-flash", "glm-5-3-flash-uncensored", "xiaomi-mimo-v2-5", "zeta-new-brain"), measurable.map { it.id })
        assertEquals("deepseek is not listed today, so it is not ticked", setOf("xiaomi-mimo-v2-6-flash", "glm-5-3-flash-uncensored"), MeasureModels.ticked(measurable))
        assertEquals(listOf("xiaomi-mimo-v2-6-flash", "xiaomi-mimo-v2-5"), MeasureModels.hearing(measurable).map { it.id })
        assertEquals(listOf("xiaomi-mimo-v2-6-flash", "glm-5-3-flash-uncensored", "deepseek-v4-1-flash-1017-uncensored"), MeasureModels.DEFAULTS)
    }

    @Test
    fun `the ears probe goes to every ticked brain, and to every one the list or the catalog names as hearing`() {
        val measurable = MeasureModels.measurable(MeasureModels.parse(list)!!)
        assertEquals(listOf("xiaomi-mimo-v2-6-flash", "glm-5-3-flash-uncensored", "xiaomi-mimo-v2-5"),
            MeasureModels.earsProbeTargets(measurable, setOf("xiaomi-mimo-v2-6-flash", "glm-5-3-flash-uncensored")))
        assertEquals("nothing ticked: the ones that take sound", listOf("xiaomi-mimo-v2-6-flash", "xiaomi-mimo-v2-5"), MeasureModels.earsProbeTargets(measurable, emptySet()))
        // Venice's MiMo listing names no audio (D39): the build's catalog says it hears, so it is probed all the same.
        val noAudio = """{"data":[${model("xiaomi-mimo-v2-6-flash")},${model("zeta-new-brain")}]}"""
        val listedDeaf = MeasureModels.measurable(MeasureModels.parse(noAudio)!!)
        assertEquals(emptyList<MeasureModels.Listed>(), MeasureModels.hearing(listedDeaf))
        assertEquals(listOf("xiaomi-mimo-v2-6-flash"), MeasureModels.earsProbeTargets(listedDeaf, emptySet()))
        assertEquals(listOf("xiaomi-mimo-v2-6-flash", "zeta-new-brain"), MeasureModels.earsProbeTargets(listedDeaf, setOf("zeta-new-brain")))
    }

    @Test
    fun `prices come from the list, else from this build's copy of the catalog`() {
        assertEquals(MeasureMaths.Prices(0.33, 1.32, 0.00825), MeasureModels.prices("deepseek-v4-1-flash-1017-uncensored", null))
        assertNull(MeasureModels.prices("a-model-nobody-knows", null))
        val listed = MeasureModels.parse(list)!!.first { it.id == "zeta-new-brain" }
        assertEquals(listed.prices, MeasureModels.prices("zeta-new-brain", listed))
    }

    @Test
    fun `the candidates are never a list written into the build`() {
        val source = File("src/main/java/com/opendroid/ai/core/persona/measure/MeasureModels.kt").readText()
        // The only ids in it are the three ticked to start with.
        val ids = Regex(""""([a-z0-9][a-z0-9.-]+-[a-z0-9.-]+)"""").findAll(source).map { it.groupValues[1] }.toSet()
        assertEquals(MeasureModels.DEFAULTS.toSet(), ids)
        assertTrue(File("src/main/java/com/opendroid/ai/ui/viewmodel/BrainMeasureViewModel.kt").readText().contains("MeasureModels.parse(answer.body)"))
    }
}
