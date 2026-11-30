package com.floatclip.app

import com.floatclip.app.sync.DirectSyncClient
import com.floatclip.app.sync.TrustedPeerStore
import com.floatclip.share.DirectEndpoint
import com.floatclip.share.DirectTcp
import com.floatclip.share.ShareSession
import com.floatclip.share.ShareWire
import org.junit.Assert.*
import org.junit.Test
import java.io.File
import java.net.InetAddress
import java.net.ServerSocket
import java.util.UUID
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit

class DirectSyncClientTest {
    private fun events()=object:ShareSession.Events{
        override fun text(id:UUID,text:String,outgoing:Boolean){}
        override fun offered(offer:ShareWire.Offer){}
        override fun progress(id:UUID,name:String,done:Long,total:Long,outgoing:Boolean){}
        override fun file(offer:ShareWire.Offer,local:File,outgoing:Boolean){}
        override fun notice(message:String){}
        override fun closed(){}
    }
    @Test fun outboundDirectRequiresTrustedTokenAndAuthenticatesRelation(){
        val token=ByteArray(32){(it*7+3).toByte()};val relation=TrustedPeerStore.hash(token)
        val worker=Executors.newSingleThreadExecutor();val cache=java.nio.file.Files.createTempDirectory("fc-direct-client-").toFile()
        try{ServerSocket(0,4,InetAddress.getLoopbackAddress()).use{server->
            val accepted=worker.submit<DirectTcp.Link>{DirectTcp.accept(server.accept(),{key->if(key==relation)token else null},2000)}
            val endpoint=DirectEndpoint(InetAddress.getLoopbackAddress(),server.localPort,DirectEndpoint.Path.P2P)
            val connected=DirectSyncClient.connect(cache,endpoint,token,events(),2000)
            val remote=accepted.get(3,TimeUnit.SECONDS)
            assertEquals(relation,remote.streams.relationHex);assertTrue(connected.handshakeMs>=0);assertFalse(connected.session.isClosed)
            connected.session.close();remote.close()
        }}finally{worker.shutdownNow();cache.deleteRecursively()}
    }
}
