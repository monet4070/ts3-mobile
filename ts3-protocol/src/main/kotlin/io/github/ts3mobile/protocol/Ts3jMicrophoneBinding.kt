package io.github.ts3mobile.protocol

import com.github.manevolent.ts3j.audio.Microphone
import com.github.manevolent.ts3j.protocol.socket.client.LocalTeamspeakClientSocket
import java.lang.reflect.Method

/** Bridges the optional maintained-fork sender while keeping the pinned dependency usable. */
internal class Ts3jMicrophoneBinding(private val socket: LocalTeamspeakClientSocket) : AutoCloseable {
    private var observation: AutoCloseable? = null
    private var closed = false

    @Synchronized
    fun bind(microphone: Microphone?) {
        if (closed) return
        releaseObservation()
        if (setOnDemand == null || signalSender == null || microphone !is TalkspurtMicrophone) {
            socket.setMicrophone(microphone)
            return
        }
        val observed = microphone.observeVoiceAvailability { signalSender.invoke(socket) }
        if (observed == null) {
            socket.setMicrophone(microphone)
            return
        }
        try {
            setOnDemand.invoke(socket, microphone, true)
            observation = observed
        } catch (error: ReflectiveOperationException) {
            observed.close()
            System.err.println("TS3_AUDIO: optional sender unavailable: ${error.sanitizedFailureTypes()}")
            socket.setMicrophone(microphone)
        }
    }

    @Synchronized
    override fun close() {
        closed = true
        releaseObservation()
    }

    private fun releaseObservation() {
        observation?.close()
        observation = null
    }

    private companion object {
        val setOnDemand = method("setMicrophone", Microphone::class.java, Boolean::class.javaPrimitiveType!!)
        val signalSender = method("signalMicrophone")

        fun method(
            name: String,
            vararg parameters: Class<*>,
        ): Method? =
            try {
                LocalTeamspeakClientSocket::class.java.getMethod(name, *parameters)
            } catch (_: NoSuchMethodException) {
                null
            }
    }
}
