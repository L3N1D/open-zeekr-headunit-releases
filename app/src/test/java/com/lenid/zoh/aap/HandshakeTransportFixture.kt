package com.lenid.zoh.aap

import android.content.Context
import org.mockito.Mockito.CALLS_REAL_METHODS
import org.mockito.kotlin.mock

/** A partial transport uses the default version request when no HUD companion is configured. */
internal fun handshakeTransport(ssl: AapSsl? = null): AapTransport {
    val transport = mock<AapTransport>(defaultAnswer = CALLS_REAL_METHODS)
    fun setField(name: String, value: Any) {
        AapTransport::class.java.getDeclaredField(name).apply { isAccessible = true }.set(transport, value)
    }
    // Partial mocks skip the constructor. Version negotiation consults the companion using this context.
    setField("context", mock<Context>())
    if (ssl != null) setField("ssl", ssl)
    return transport
}
