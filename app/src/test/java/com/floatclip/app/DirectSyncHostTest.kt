package com.floatclip.app

import com.floatclip.app.sync.DirectSyncHost
import com.floatclip.share.DirectTcp
import com.floatclip.share.ShareSession
import com.floatclip.share.ShareWire
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.security.SecureRandom
import java.util.UUID
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

class DirectSyncHostTest {
    private fun events(attached:CountDownLatch)=object:ShareSession.Events {
        override fun text(id:UUID,text:String,outgoing:Boolean){}
        override fun offered(offer:ShareWire.Offer){}
        override fun progress(id:UUID,name:String,done:Long,total:Long,outgoing:Boolean){}
        override fun file(offer:ShareWire.Offer,local:File,outgoing:Boolean){}
        override fun notice(message:String){}
        override fun closed(){}
        override fun attached(session:ShareSession){attached.countDown()}
    }

    @Test fun directHostAdmitsOnlyExistingTrustedRelation() {
        val port=ServerSocket(0,1,InetAddress.getLoopbackAddress()).use{it.localPort}
        val cache=createTempDir(prefix="floatclip-direct-host-")
        val token=ByteArray(32).also(SecureRandom()::nextBytes)
        val relation=com.floatclip.app.sync.TrustedPeerStore.hash(token)
        val attached=CountDownLatch(1)
        val host=DirectSyncHost(cache,{key->if(key==relation)token else null},{events(attached)},{},port)
        assertTrue(host.start())
        try {
            val endpoint=InetSocketAddress(InetAddress.getLoopbackAddress(),port)
            var trusted:DirectTcp.Link?=null
            val deadline=System.nanoTime()+TimeUnit.SECONDS.toNanos(3)
            while(trusted==null&&System.nanoTime()<deadline)try{trusted=DirectTcp.connect(endpoint,token,500)}catch(_:Exception){Thread.sleep(25)}
            assertNotNull("trusted direct connection did not authenticate",trusted)
            assertTrue("authenticated session was not attached",attached.await(2,TimeUnit.SECONDS))
            trusted!!.close()

            val wrong=token.clone().also{it[0]=(it[0].toInt() xor 1).toByte()}
            try { DirectTcp.connect(endpoint,wrong,800).use{};fail("unknown relation was admitted") }
            catch(expected:java.io.IOException) { /* rejected before ShareSession */ }
        } finally {host.close();cache.deleteRecursively()}
    }
}
