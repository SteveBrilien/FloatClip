package com.floatclip.app.sync

import com.floatclip.share.DirectEndpoint
import com.floatclip.share.DirectTcp
import com.floatclip.share.ShareSession
import java.io.File

/**
 * Authenticated outbound Direct-Reachable connector for an already trusted peer.
 * The endpoint is routing input only; the 32-byte relation token authenticates it.
 */
internal object DirectSyncClient {
    data class Connected(val session: ShareSession,val handshakeMs:Long)

    fun connect(
        cache:File,
        endpoint:DirectEndpoint,
        token:ByteArray,
        events:ShareSession.Events,
        timeoutMs:Int=2500,
    ):Connected {
        require(token.size==32){"Invalid trusted credential"}
        val link=DirectTcp.connect(endpoint.socket(),token,timeoutMs)
        try {
            check(link.streams.relationHex==TrustedPeerStore.hash(token)){"Direct relation mismatch"}
            val session=ShareSession(link.streams.input,link.streams.output,link,cache,events,true,true)
            events.attached(session)
            if(session.isClosed)throw java.io.IOException("Direct session rejected")
            session.start()
            return Connected(session,link.handshakeMillis)
        } catch(e:Exception) {
            runCatching{link.close()}
            throw e
        }
    }
}
