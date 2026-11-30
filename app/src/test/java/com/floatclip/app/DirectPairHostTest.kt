package com.floatclip.app

import com.floatclip.probe.DirectPairHost
import com.floatclip.share.DirectPairing
import org.junit.Assert.*
import org.junit.Test
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.Socket
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicReference
import java.util.function.Consumer

class DirectPairHostTest {
    @Test fun directPairHostUsesHumanVerifiedEncryptedPairing() {
        val port=ServerSocket(0,1,InetAddress.getLoopbackAddress()).use{it.localPort}
        val paired=CountDownLatch(1)
        val serverCode=AtomicReference<String>()
        val serverToken=AtomicReference<ByteArray>()
        val host=DirectPairHost(object:DirectPairHost.Events{
            override fun pairingAllowed()=true
            override fun verify(code:String,answer:Consumer<Boolean>){serverCode.set(code);answer.accept(true)}
            override fun paired(token:ByteArray,remoteAddress:String){serverToken.set(token.clone());paired.countDown()}
            override fun stopped(message:String){fail(message)}
        },port)
        assertTrue(host.start())
        try {
            val clientCode=AtomicReference<String>()
            val clientToken=AtomicReference<ByteArray>()
            val returned=Socket().use { socket ->
                socket.connect(InetSocketAddress(InetAddress.getLoopbackAddress(),port),2000)
                socket.soTimeout=5000
                DirectPairing.connect(socket.getInputStream(),socket.getOutputStream(),
                    {code->clientCode.set(code);true},
                    {token->clientToken.set(token.clone())},
                    {})
            }
            assertTrue(paired.await(3,TimeUnit.SECONDS))
            assertEquals(serverCode.get(),clientCode.get())
            assertArrayEquals(returned,serverToken.get())
            assertArrayEquals(returned,clientToken.get())
            assertEquals(32,returned.size)
        } finally { host.close() }
    }
}
