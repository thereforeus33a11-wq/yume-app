package com.opendroid.ai.core.mind

import com.opendroid.ai.core.llm.error.LLMError
import java.net.SocketTimeoutException
import org.junit.Assert.assertEquals
import org.junit.Test

/** No failure of her beats goes unshown in his chat (his phone, 25 Nov: no response and no card). */
class BeatFailedCardTest {
    @Test
    fun `a timeout of her brain gets a card, as a network failure`() {
        val failure = MindLinkException(MindLinkException.Kind.UNREACHED, null, SocketTimeoutException("timeout"))
        assertEquals(LLMError.Network, EngineMindSelf.cardCause(failure).error)
    }

    @Test
    fun `any other failure gets a card too`() {
        val failure = MindLinkException(MindLinkException.Kind.OTHER, null, IllegalStateException("x"))
        assertEquals(LLMError.Network, EngineMindSelf.cardCause(failure).error)
    }
}
