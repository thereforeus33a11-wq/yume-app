package com.opendroid.ai.core.persona

import com.opendroid.ai.core.llm.VenicePrivateTier
import com.opendroid.ai.core.llm.providers.VeniceE2ee
import com.opendroid.ai.data.models.LLMConfig
import java.util.Locale

/**
 * The Venice text models her brain can be tried on and moved to ("Try her brain", [BrainTrial]):
 * the end-to-end encrypted ones (`e2ee-`, text only on that route) and the ones of Venice's
 * Private tier (Venice runs them itself and keeps nothing; readable to answer), with what each
 * takes besides text, whether and how its thinking can be turned down, its room and its price.
 *
 * Figures are Venice's catalog of 2026-11-18 (`privacy` e2ee or private, `text.caps`,
 * `text.reasoning`, `pricing` in US dollars per million tokens). What a model takes besides
 * text is read from the live check on the phone first, where it names the model
 * ([VenicePrivateTier.caps]); the rest is this build's copy. The field names of the thinking
 * switches are those of Venice's API reference (swagger 20261118.001749): `reasoning_effort`
 * (none, minimal, low, medium, high, xhigh, max) and `venice_parameters.disable_thinking` /
 * `strip_thinking_response`.
 */
object BrainModels {

    data class Model(
        val id: String,
        val label: String,
        /** Spoken to end to end encrypted (`e2ee-`): text only, nothing readable to Venice. */
        val encrypted: Boolean,
        /** The model takes pictures, as Venice lists it. On the encrypted route none is sent all the same. */
        val sees: Boolean,
        /** The model takes sound (`input_audio`), as Venice lists it. */
        val hears: Boolean,
        /** The model can think before it answers. */
        val thinks: Boolean,
        /** The `reasoning_effort` values Venice lists for it, lowest first; empty where none can be set. */
        val efforts: List<String>,
        /** What it thinks at when nothing is said; null where Venice does not say. */
        val defaultEffort: String?,
        val context: Int,
        val maxOutput: Int,
        /** US dollars per million tokens in, out, and in when read from Venice's cache (null: no cache price). */
        val inputPerMillion: Double,
        val outputPerMillion: Double,
        val cachedPerMillion: Double?,
        /** Venice marks it uncensored (abliterated, heretic). */
        val uncensored: Boolean
    )

    /** The lowest first, as Venice's reference lists them. */
    private val EFFORT_ORDER = listOf("none", "minimal", "low", "medium", "high", "xhigh", "max")

    private fun m(
        id: String, label: String, encrypted: Boolean, see: Boolean, hear: Boolean, think: Boolean, efforts: String,
        default: String?, context: Int, maxOut: Int, input: Double, output: Double, cached: Double?, uncensored: Boolean
    ) = Model(
        id = id, label = label, encrypted = encrypted, sees = see, hears = hear, thinks = think,
        efforts = efforts.split(',').map { it.trim() }.filter { it.isNotEmpty() }.sortedBy { EFFORT_ORDER.indexOf(it) },
        defaultEffort = default, context = context, maxOutput = maxOut,
        inputPerMillion = input, outputPerMillion = output, cachedPerMillion = cached, uncensored = uncensored
    )

    /** Every e2ee- and Private-tier text model in Venice's catalog of 2026-11-18. */
    val ALL: List<Model> = listOf(
        m("deepseek-v3.2", "DeepSeek V3.2", false, see = false, hear = false, think = true, efforts = "none,low,medium,high", default = "low", context = 160000, maxOut = 32768, input = 0.33, output = 0.48, cached = 0.16, uncensored = false),
        m("deepseek-v4-1-flash", "DeepSeek V4.1 Flash", false, see = true, hear = false, think = true, efforts = "none,low,high,max", default = "high", context = 1000000, maxOut = 262144, input = 0.3, output = 1.2, cached = 0.0075, uncensored = false),
        m("deepseek-v4-1-flash-1017", "DeepSeek v4.1 Flash (1017)", false, see = true, hear = false, think = true, efforts = "none,low,high,max", default = "high", context = 1000000, maxOut = 262144, input = 0.3, output = 1.2, cached = 0.0075, uncensored = false),
        m("deepseek-v4-1-flash-1017-ultrafast", "DeepSeek V4.1 Flash 1017 Ultrafast", false, see = true, hear = false, think = true, efforts = "none,low,high,max", default = "high", context = 1000000, maxOut = 131072, input = 3.0, output = 12.0, cached = 0.06, uncensored = false),
        m("deepseek-v4-1-flash-1017-uncensored", "DeepSeek V4.1 Flash 1017 Uncensored", false, see = true, hear = false, think = true, efforts = "none,low,high,max", default = "high", context = 1000000, maxOut = 131072, input = 0.33, output = 1.32, cached = 0.00825, uncensored = true),
        m("deepseek-v4-1-flash-uncensored", "DeepSeek V4.1 Flash Uncensored", false, see = true, hear = false, think = true, efforts = "none,low,high,max", default = "high", context = 1000000, maxOut = 131072, input = 0.33, output = 1.32, cached = 0.00825, uncensored = true),
        m("deepseek-v4-flash", "DeepSeek V4 Flash 0423", false, see = false, hear = false, think = true, efforts = "none,low,medium,high", default = "low", context = 1000000, maxOut = 262144, input = 0.138, output = 0.275, cached = 0.028, uncensored = false),
        m("deepseek-v4-flash-0731", "DeepSeek V4 Flash 0731", false, see = false, hear = false, think = true, efforts = "none,low,high,max", default = "high", context = 1000000, maxOut = 262144, input = 0.13, output = 0.26, cached = 0.028, uncensored = false),
        m("deepseek-v4-flash-0731-fast", "DeepSeek V4 Flash 0731 Fast", false, see = false, hear = false, think = true, efforts = "none,low,high,max", default = "high", context = 1000000, maxOut = 32768, input = 0.35, output = 0.7, cached = 0.0875, uncensored = false),
        m("deepseek-v4-pro", "DeepSeek V4 Pro", false, see = false, hear = false, think = true, efforts = "none,low,medium,high", default = "low", context = 1000000, maxOut = 262144, input = 1.65, output = 3.301, cached = 0.33, uncensored = false),
        m("deepseek-v4-pro-0813", "DeepSeek V4 Pro 0813", false, see = false, hear = false, think = true, efforts = "none,low,high,max", default = "high", context = 1000000, maxOut = 262144, input = 1.65, output = 4.95, cached = 0.165, uncensored = false),
        m("e2ee-deepseek-v4-1-flash-1017-abliterated", "DeepSeek V4.1 Flash 1017 Abliterated", true, see = false, hear = false, think = true, efforts = "", default = null, context = 1000000, maxOut = 131072, input = 0.375, output = 1.5, cached = 0.0075, uncensored = true),
        m("e2ee-deepseek-v4-flash", "DeepSeek V4 Flash", true, see = false, hear = false, think = true, efforts = "", default = null, context = 1000000, maxOut = 8192, input = 0.182, output = 0.373, cached = 0.038, uncensored = false),
        m("e2ee-gemma-4-26b-a4b-uncensored-p", "Gemma 4 26B A4B Uncensored", true, see = false, hear = false, think = false, efforts = "", default = null, context = 64000, maxOut = 4096, input = 0.19, output = 0.88, cached = null, uncensored = true),
        m("e2ee-glm-5-2-p", "GLM 5.2", true, see = false, hear = false, think = true, efforts = "none,low,medium,high", default = "low", context = 524288, maxOut = 32768, input = 1.75, output = 5.75, cached = 0.3, uncensored = false),
        m("e2ee-glm-5-3-flash", "GLM 5.3 Flash", true, see = true, hear = false, think = true, efforts = "", default = null, context = 1000000, maxOut = 32768, input = 0.16, output = 0.54, cached = 0.038, uncensored = false),
        m("e2ee-glm-5-3-p", "GLM 5.3", true, see = false, hear = false, think = true, efforts = "none,low,medium,high", default = "low", context = 1000000, maxOut = 32768, input = 1.75, output = 5.5, cached = 0.325, uncensored = false),
        m("e2ee-gpt-oss-120b-p", "GPT OSS 120B", true, see = false, hear = false, think = true, efforts = "low,medium,high", default = "low", context = 128000, maxOut = 32768, input = 0.13, output = 0.65, cached = null, uncensored = false),
        m("e2ee-kimi-k2-6", "Kimi K2.6", true, see = true, hear = false, think = true, efforts = "", default = null, context = 262144, maxOut = 8192, input = 0.87, output = 4.12, cached = 0.44, uncensored = false),
        m("e2ee-kimi-k3-1-pro-p", "Kimi K3.1 Pro", true, see = true, hear = false, think = true, efforts = "none,max", default = "max", context = 1000000, maxOut = 131072, input = 2.5, output = 12.5, cached = 0.25, uncensored = false),
        m("e2ee-kimi-k3-p", "Kimi K3", true, see = true, hear = false, think = true, efforts = "none,max", default = "max", context = 1000000, maxOut = 131072, input = 3.75, output = 18.75, cached = 0.375, uncensored = false),
        m("e2ee-qwen-2-5-7b-p", "Qwen 2.5 7B", true, see = false, hear = false, think = false, efforts = "", default = null, context = 32000, maxOut = 4096, input = 0.05, output = 0.13, cached = null, uncensored = false),
        m("e2ee-qwen3-6-35b-a3b", "Qwen 3.6 35B A3B FP8", true, see = false, hear = false, think = true, efforts = "", default = null, context = 32000, maxOut = 4096, input = 0.182, output = 1.18, cached = 0.06, uncensored = false),
        m("e2ee-qwen3-8-27b", "Qwen 3.8 27B", true, see = true, hear = false, think = true, efforts = "", default = null, context = 262144, maxOut = 8192, input = 0.47, output = 3.53, cached = 0.047, uncensored = false),
        m("e2ee-qwen3-vl-30b-a3b-p", "Qwen3 VL 30B A3B", true, see = true, hear = false, think = false, efforts = "", default = null, context = 128000, maxOut = 4096, input = 0.25, output = 0.9, cached = null, uncensored = false),
        m("gemma-4-uncensored", "Gemma 4 Uncensored", false, see = true, hear = false, think = false, efforts = "", default = null, context = 256000, maxOut = 8192, input = 0.1625, output = 0.5, cached = null, uncensored = true),
        m("glm-5-3-flash-uncensored", "GLM 5.3 Flash Uncensored", false, see = true, hear = false, think = true, efforts = "low,high,max", default = "high", context = 1048576, maxOut = 131072, input = 0.165, output = 0.55, cached = 0.033, uncensored = true),
        m("google-gemma-3-27b-it", "Google Gemma 3 27B Instruct", false, see = true, hear = false, think = false, efforts = "", default = null, context = 198000, maxOut = 16384, input = 0.12, output = 0.2, cached = null, uncensored = false),
        m("google-gemma-4-26b-a4b-it", "Google Gemma 4 26B A4B Instruct", false, see = true, hear = false, think = true, efforts = "none,low,medium,high", default = "low", context = 256000, maxOut = 16384, input = 0.13, output = 0.4, cached = 0.05, uncensored = false),
        m("google-gemma-4-31b-it", "Google Gemma 4 31B Instruct", false, see = true, hear = false, think = true, efforts = "none,low,medium,high", default = "low", context = 256000, maxOut = 16384, input = 0.12, output = 0.36, cached = 0.09, uncensored = false),
        m("grok-4-20", "Grok 4.20", false, see = true, hear = false, think = true, efforts = "", default = null, context = 2000000, maxOut = 128000, input = 1.42, output = 2.83, cached = 0.23, uncensored = false),
        m("grok-4-20-multi-agent", "Grok 4.20 Multi-Agent", false, see = true, hear = false, think = true, efforts = "", default = null, context = 2000000, maxOut = 128000, input = 1.42, output = 2.83, cached = 0.23, uncensored = false),
        m("grok-4-3", "Grok 4.3", false, see = true, hear = false, think = true, efforts = "none,low,medium,high", default = "low", context = 1000000, maxOut = 32000, input = 1.42, output = 2.83, cached = 0.23, uncensored = false),
        m("grok-4-5", "Grok 4.5", false, see = true, hear = false, think = true, efforts = "low,medium,high", default = "high", context = 500000, maxOut = 32000, input = 2.27, output = 6.8, cached = 0.34, uncensored = false),
        m("grok-4-6", "Grok 4.6", false, see = true, hear = false, think = true, efforts = "low,medium,high,xhigh", default = "high", context = 500000, maxOut = 200000, input = 2.27, output = 6.8, cached = 0.57, uncensored = false),
        m("grok-4-7", "Grok 4.7", false, see = true, hear = false, think = true, efforts = "low,medium,high,xhigh", default = "high", context = 500000, maxOut = 200000, input = 2.27, output = 6.8, cached = 0.57, uncensored = false),
        m("grok-build-0-1", "Grok Build 0.1", false, see = true, hear = false, think = true, efforts = "", default = null, context = 256000, maxOut = 65536, input = 1.0, output = 2.0, cached = 0.2, uncensored = false),
        m("hy4-preview", "Hy4 Preview", false, see = false, hear = false, think = true, efforts = "none,low,high", default = "high", context = 1048576, maxOut = 64000, input = 1.0425, output = 3.12625, cached = 0.0525, uncensored = false),
        m("kimi-k2-6", "Kimi K2.6", false, see = true, hear = false, think = true, efforts = "none,low,medium,high", default = "high", context = 256000, maxOut = 65536, input = 0.75, output = 3.5, cached = 0.16, uncensored = false),
        m("kimi-k2-7-code", "Kimi K2.7 Code", false, see = true, hear = false, think = true, efforts = "low,medium,high", default = "high", context = 256000, maxOut = 65536, input = 0.75, output = 3.5, cached = 0.16, uncensored = false),
        m("kimi-k3", "Kimi K3", false, see = true, hear = false, think = true, efforts = "none,low,high,max", default = "max", context = 1000000, maxOut = 131072, input = 3.75, output = 18.75, cached = 0.375, uncensored = false),
        m("kimi-k3-1-pro", "Kimi K3.1 Pro", false, see = true, hear = false, think = true, efforts = "none,low,high,max", default = "max", context = 1000000, maxOut = 131072, input = 2.0, output = 10.0, cached = 0.2, uncensored = false),
        m("kimi-k3-fast-api", "Kimi K3 Fast", false, see = true, hear = false, think = true, efforts = "none,low,high,max", default = "max", context = 1000000, maxOut = 131072, input = 4.5, output = 22.5, cached = 0.45, uncensored = false),
        m("llama-3.2-3b", "Llama 3.2 3B", false, see = false, hear = false, think = false, efforts = "", default = null, context = 128000, maxOut = 4096, input = 0.15, output = 0.6, cached = null, uncensored = false),
        m("llama-3.3-70b", "Llama 3.3 70B", false, see = false, hear = false, think = false, efforts = "", default = null, context = 128000, maxOut = 4096, input = 0.7, output = 2.8, cached = null, uncensored = false),
        m("minimax-m25", "MiniMax M2.5", false, see = false, hear = false, think = true, efforts = "low,medium,high", default = "low", context = 198000, maxOut = 32768, input = 0.27, output = 0.95, cached = 0.03, uncensored = false),
        m("minimax-m27", "MiniMax M2.7", false, see = false, hear = false, think = true, efforts = "none,low,medium,high", default = "low", context = 198000, maxOut = 32768, input = 0.375, output = 1.5, cached = 0.06875, uncensored = false),
        m("minimax-m3-1-flash", "MiniMax M3.1 Flash", false, see = true, hear = false, think = true, efforts = "", default = null, context = 1000000, maxOut = 131072, input = 0.1875, output = 0.75, cached = 0.01875, uncensored = false),
        m("minimax-m3-preview", "MiniMax M3 Preview", false, see = true, hear = false, think = true, efforts = "", default = null, context = 524288, maxOut = 131072, input = 0.3, output = 1.2, cached = 0.06, uncensored = false),
        m("mistral-small-3-2-24b-instruct", "Mistral Small 3.2 24B Instruct", false, see = true, hear = false, think = false, efforts = "", default = null, context = 256000, maxOut = 16384, input = 0.09375, output = 0.25, cached = null, uncensored = false),
        m("muse-spark-open", "Muse Spark Open", false, see = true, hear = false, think = true, efforts = "low,medium,high,xhigh", default = "xhigh", context = 1048576, maxOut = 131072, input = 1.5625, output = 5.3125, cached = 0.1875, uncensored = false),
        m("nvidia-nemotron-3-5-super-vl-120b-a12b", "NVIDIA Nemotron 3.5 Super VL 120B", false, see = true, hear = false, think = true, efforts = "", default = null, context = 262144, maxOut = 102400, input = 0.2, output = 0.5, cached = 0.04, uncensored = false),
        m("nvidia-nemotron-3-nano-30b-a3b", "NVIDIA Nemotron 3 Nano 30B", false, see = false, hear = false, think = false, efforts = "", default = null, context = 128000, maxOut = 16384, input = 0.075, output = 0.3, cached = null, uncensored = false),
        m("nvidia-nemotron-3-ultra-550b-a55b", "NVIDIA Nemotron 3 Ultra", false, see = false, hear = false, think = true, efforts = "none,low,medium,high", default = "low", context = 256000, maxOut = 32768, input = 0.625, output = 3.125, cached = 0.1875, uncensored = false),
        m("olafangensan-glm-4.7-flash-heretic", "GLM 4.7 Flash Heretic", false, see = false, hear = false, think = true, efforts = "none,low,medium,high", default = "low", context = 200000, maxOut = 24000, input = 0.07, output = 0.4, cached = 0.035, uncensored = true),
        m("openai-gpt-oss-120b", "OpenAI GPT OSS 120B", false, see = false, hear = false, think = true, efforts = "none,low,medium,high", default = "low", context = 128000, maxOut = 16384, input = 0.07, output = 0.3, cached = null, uncensored = false),
        m("qwen-3-8-2-4t-a95b", "Qwen 3.8 2.4T", false, see = false, hear = false, think = true, efforts = "", default = null, context = 262144, maxOut = 65536, input = 2.5, output = 7.5, cached = 0.3125, uncensored = false),
        m("qwen-3-8-27b", "Qwen 3.8 27B", false, see = true, hear = false, think = true, efforts = "none,low,medium,xhigh", default = "xhigh", context = 262144, maxOut = 65536, input = 0.45, output = 3.2, cached = null, uncensored = true),
        m("qwen3-235b-a22b-instruct-2507", "Qwen 3 235B A22B Instruct 2507", false, see = false, hear = false, think = false, efforts = "", default = null, context = 128000, maxOut = 16384, input = 0.15, output = 0.75, cached = null, uncensored = false),
        m("qwen3-235b-a22b-thinking-2507", "Qwen 3 235B A22B Thinking 2507", false, see = false, hear = false, think = true, efforts = "low,medium,high", default = "low", context = 128000, maxOut = 16384, input = 0.45, output = 3.5, cached = null, uncensored = false),
        m("qwen3-5-35b-a3b", "Qwen 3.5 35B A3B", false, see = true, hear = false, think = true, efforts = "none,low,medium,high", default = "low", context = 256000, maxOut = 16384, input = 0.15, output = 1.0, cached = 0.05, uncensored = false),
        m("qwen3-6-27b", "Qwen 3.6 27B", false, see = true, hear = false, think = true, efforts = "none,low,medium,high", default = "low", context = 256000, maxOut = 65536, input = 0.325, output = 3.25, cached = null, uncensored = false),
        m("qwen3-6-35b-a3b", "Qwen 3.6 35B A3B", false, see = true, hear = false, think = true, efforts = "", default = null, context = 256000, maxOut = 65536, input = 0.1, output = 1.0, cached = null, uncensored = false),
        m("qwen3-coder-480b-a35b-instruct-turbo", "Qwen 3 Coder 480B Turbo", false, see = false, hear = false, think = false, efforts = "", default = null, context = 256000, maxOut = 65536, input = 0.35, output = 1.5, cached = 0.04, uncensored = false),
        m("qwen3-next-80b", "Qwen 3 Next 80b", false, see = false, hear = false, think = false, efforts = "", default = null, context = 256000, maxOut = 16384, input = 0.35, output = 1.9, cached = null, uncensored = false),
        m("qwen3-vl-235b-a22b", "Qwen3 VL 235B", false, see = true, hear = false, think = false, efforts = "", default = null, context = 128000, maxOut = 16384, input = 0.21, output = 1.9, cached = 0.1, uncensored = false),
        m("venice-uncensored-1-2", "Venice Uncensored 1.2", false, see = true, hear = false, think = false, efforts = "", default = null, context = 128000, maxOut = 8192, input = 0.2, output = 0.9, cached = null, uncensored = true),
        m("venice-uncensored-role-play", "Venice Role Play Uncensored", false, see = true, hear = false, think = false, efforts = "", default = null, context = 128000, maxOut = 4096, input = 0.5, output = 2.0, cached = null, uncensored = true),
        m("xiaomi-mimo-v2-5", "MiMo-V2.5", false, see = true, hear = true, think = true, efforts = "none,low,medium,high", default = "high", context = 1000000, maxOut = 65536, input = 0.4, output = 2.0, cached = 0.08, uncensored = false),
        m("xiaomi-mimo-v2-6-flash", "MiMo-V2.6-Flash", false, see = true, hear = true, think = true, efforts = "none,low,medium,high", default = "high", context = 1000000, maxOut = 131072, input = 0.175, output = 0.35, cached = 0.00375, uncensored = false),
        m("z-ai-glm-5-3", "GLM 5.3", false, see = false, hear = false, think = true, efforts = "", default = null, context = 1000000, maxOut = 131072, input = 1.75, output = 5.5, cached = 0.325, uncensored = false),
        m("z-ai-glm-5-3-flash", "GLM 5.3 Flash", false, see = true, hear = false, think = true, efforts = "", default = null, context = 1048576, maxOut = 131072, input = 0.15, output = 0.5, cached = 0.03, uncensored = false),
        m("zai-org-glm-4.6", "GLM 4.6", false, see = false, hear = false, think = true, efforts = "low,medium,high", default = "low", context = 198000, maxOut = 16384, input = 0.43, output = 1.75, cached = 0.08, uncensored = false),
        m("zai-org-glm-4.7", "GLM 4.7", false, see = false, hear = false, think = true, efforts = "low,medium,high", default = "low", context = 198000, maxOut = 16384, input = 0.55, output = 2.65, cached = 0.11, uncensored = false),
        m("zai-org-glm-5", "GLM 5", false, see = false, hear = false, think = true, efforts = "none,low,medium,high", default = "low", context = 198000, maxOut = 32000, input = 1.0, output = 3.2, cached = 0.2, uncensored = false),
        m("zai-org-glm-5-1", "GLM 5.1", false, see = false, hear = false, think = true, efforts = "none,low,medium,high", default = "low", context = 200000, maxOut = 80000, input = 1.54, output = 4.84, cached = 0.286, uncensored = false),
        m("zai-org-glm-5-2", "GLM 5.2", false, see = false, hear = false, think = true, efforts = "none,high,max", default = "max", context = 1000000, maxOut = 131072, input = 1.4, output = 4.4, cached = 0.26, uncensored = false),
    )

    private val BY_ID: Map<String, Model> = ALL.associateBy { it.id }

    /** The model of [id], or null for one this build's copy of the catalog does not name. */
    fun of(id: String): Model? = BY_ID[id.trim().lowercase()]

    /** The hosted model this build suggests, and starts with when he points her at Venice (the one-time disclosure is shown first). */
    const val SUGGESTED_HOSTED = "venice-uncensored-1-2"

    /** One model of the shortlist, in the order to try them, with what is known of it in a line for him. */
    data class Pick(val id: String, val note: String)

    /**
     * The shortlist from the research of 2026-11-19 (UGI leaderboard, EQ-Bench creative writing,
     * roleplay reports; none of them a test of her), in the order to try them. Her own replies,
     * side by side, are the test that counts.
     */
    val SHORTLIST: List<Pick> = listOf(
        Pick(
            "venice-uncensored-1-2",
            "SUGGESTED, the default hosted pick. Venice's general 24B (Dolphin-Mistral base, Apache-2.0, 128K, 8K out, $0.20/$0.90): steered by the system prompt, with function calling and structured output, so it suits her tool and sense lines. Smaller than the rest, so watch a long prompt. Never thinks. Private tier."
        ),
        Pick(
            VenicePrivateTier.SEEING_BRAIN,
            "The baseline: the same family as her encrypted brain, uncensored, sees, thinking off. Private tier."
        ),
        Pick(
            "e2ee-kimi-k2-6",
            "Encrypted, text only. The best writer of the set on public tests, but its family turns adult scenes down more often: watch for that."
        ),
        Pick(
            "xiaomi-mimo-v2-5",
            "Sees and hears, so his voice can reach her as sound. A weaker writer with thinking off, with some refusals. Private tier."
        ),
        Pick(
            "venice-uncensored-role-play",
            "The same 24B family tuned further on roleplay and scene writing (4K out, FP8, $0.50/$2.00): the most in voice, but it leans to scene and narrator style, and it may drift from her card over a long prompt. Never thinks. Private tier."
        ),
        Pick(
            "kimi-k3",
            "The ceiling check: strong and dear. Its family turns adult scenes down more often. Private tier."
        ),
        Pick(
            "e2ee-deepseek-v4-1-flash-1017-abliterated",
            "The encrypted fallback: the same brain as the first, text only."
        ),
        Pick(
            "xiaomi-mimo-v2-6-flash",
            "Newer and cheaper than MiMo V2.5, sees and hears; no public tests of it yet. Private tier."
        )
    )

    /** How many models one try takes: at least two to compare, at most four side by side. */
    const val MIN_PER_TRY = 2
    const val MAX_PER_TRY = 4

    /** A reply of hers as the research priced it: about 13,000 tokens in (card, notes, talk) and 200 out. */
    const val TYPICAL_PROMPT_TOKENS = 13_000
    const val TYPICAL_REPLY_TOKENS = 200

    /** Whether [id] is spoken to encrypted: an `e2ee-` model, whatever this build's copy says. */
    fun encrypted(id: String): Boolean = VeniceE2ee.isE2eeModel(id.trim())

    /**
     * What [id] takes besides text as her brain, as [config] stands: nothing on the encrypted
     * route, which carries text only; else the live check where it names the model, then this
     * build's copy of the catalog.
     */
    fun senses(id: String, config: LLMConfig): Senses {
        if (encrypted(id)) return Senses(sees = false, hears = false, modelSees = of(id)?.sees == true)
        val caps = VenicePrivateTier.caps(id, config)
        val listed = of(id)
        val sees = caps?.vision ?: listed?.sees ?: false
        val hears = caps?.audio ?: listed?.hears ?: false
        // His pictures and his voice go to a Private-tier model only while he trusts that tier
        // for her: untrusted, the same model is hosted and readable, and gets his talk only.
        if (!config.trustVenicePrivate) return Senses(sees = false, hears = false, modelSees = sees, modelHears = hears, untrusted = true)
        return Senses(sees = sees, hears = hears, modelSees = sees, modelHears = hears)
    }

    /**
     * What reaches her through a model: pictures, sound, and whether the model itself sees or
     * hears where its route carries none. [untrusted]: a Private-tier model while that tier is
     * not trusted for her, which is then sent text only.
     */
    data class Senses(
        val sees: Boolean,
        val hears: Boolean,
        val modelSees: Boolean,
        val modelHears: Boolean = false,
        val untrusted: Boolean = false
    )

    /** How [id] is named on his screen: an encrypted model says so, since several share a name with their Private-tier twin. */
    fun labelOf(id: String): String {
        val model = of(id) ?: return id.trim()
        return if (model.encrypted) "${model.label} (encrypted)" else model.label
    }

    /**
     * The extra request options her replies get on [id] ([LLMConfig.personaChatExtraBody]), so
     * that it answers without thinking first where Venice lets that be said:
     *  - `reasoning_effort` "none", with Venice's own two switches, where the catalog lists "none";
     *  - its lowest listed effort where it lists no "none" (thinking cannot be turned off there),
     *    with only the switch that strips thinking from the reply;
     *  - blank for an encrypted model (no effort can be set on that route), for a model that does
     *    not think, and for one this build does not know: the app's own two switches then go with
     *    every reply of hers, and a model that turns them down is asked again without them.
     */
    fun replyOptions(id: String): String {
        val model = of(id) ?: return ""
        if (model.encrypted || !model.thinks || model.efforts.isEmpty()) return ""
        val lowest = model.efforts.first()
        return if (lowest == "none") {
            """{"reasoning_effort":"none","venice_parameters":{"disable_thinking":true,"strip_thinking_response":true}}"""
        } else {
            """{"reasoning_effort":"$lowest","venice_parameters":{"strip_thinking_response":true}}"""
        }
    }

    /** How [id] thinks with [replyOptions], in a few words for him. */
    fun thinkingLine(id: String): String {
        val model = of(id) ?: return "not in this build's copy of Venice's list: the app asks for thinking off"
        return when {
            !model.thinks -> "does not think"
            model.encrypted -> "thinking asked off; on the encrypted route its effort cannot be set"
            model.efforts.isEmpty() -> "thinking asked off"
            model.efforts.first() == "none" -> "thinking off (it would think at ${model.defaultEffort ?: "its own level"} otherwise)"
            else -> "thinking cannot be turned off: at its lowest, ${model.efforts.first()}"
        }
    }

    /** What one reply costs on [id] with [promptTokens] in and [replyTokens] out, none from Venice's cache; null for an unknown model. */
    fun usd(id: String, promptTokens: Int, replyTokens: Int): Double? {
        val model = of(id) ?: return null
        return (promptTokens * model.inputPerMillion + replyTokens * model.outputPerMillion) / 1_000_000.0
    }

    /** A typical reply of hers on [id] ([TYPICAL_PROMPT_TOKENS] in, [TYPICAL_REPLY_TOKENS] out). */
    fun typicalUsd(id: String): Double? = usd(id, TYPICAL_PROMPT_TOKENS, TYPICAL_REPLY_TOKENS)

    /** [usd] in cents, as his screen says it. */
    fun cents(usd: Double): String = String.format(Locale.US, "%.2f¢", usd * 100)
}
