package com.opendroid.ai.core.voice.own

import java.io.File
import java.util.jar.JarFile
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The sherpa-onnx native side calls the callback that takes her samples by name and
 * signature: invoke(float[]) returning Integer. A Kotlin lambda compiled the usual way
 * (invokedynamic) declares only the erased invoke(Object), so the native side would find
 * nothing to call and she would make no sound at all. Unit tests never load the native
 * library, so the compiled class itself is checked here.
 */
class OwnVoiceCallbackTest {

    @Test
    fun `the callback her voice hands to the native side declares invoke(float array) returning Integer`() {
        val outer = OwnVoice::class.java
        val prefix = outer.name.replace('.', '/') + "$"
        val location = File(outer.protectionDomain.codeSource.location.toURI())
        val entries = if (location.isDirectory) {
            location.walk().filter { it.isFile }.map { it.relativeTo(location).invariantSeparatorsPath }.toList()
        } else {
            JarFile(location).use { jar -> jar.entries().asSequence().map { it.name }.toList() }
        }
        val nested = entries.filter { it.startsWith(prefix) && it.endsWith(".class") }
            .map { Class.forName(it.removeSuffix(".class").replace('/', '.'), false, outer.classLoader) }
        val callbacks = nested.filter { cls ->
            val invoke = runCatching { cls.getDeclaredMethod("invoke", FloatArray::class.java) }.getOrNull()
            invoke != null && invoke.returnType == Int::class.javaObjectType &&
                kotlin.jvm.functions.Function1::class.java.isAssignableFrom(cls)
        }
        assertTrue("classes nested in OwnVoice: ${nested.map { it.name }}", callbacks.isNotEmpty())
    }
}
