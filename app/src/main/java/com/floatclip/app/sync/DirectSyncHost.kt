package com.floatclip.app.sync

import com.floatclip.share.DirectTcp
import com.floatclip.share.ShareSession
import com.floatclip.share.ShareWire
import java.io.Closeable
import java.io.File
import java.net.InetAddress
import java.net.InetSocketAddress
import java.net.ServerSocket
import java.net.SocketException
import java.net.SocketTimeoutException
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.RejectedExecutionException
import java.util.concurrent.atomic.AtomicBoolean

/**
 * Wildcard listener for already-paired peers reachable at the IP layer.
 * Knowing the IP/port is never sufficient: DirectTcp requires proof of the
 * existing 32-byte relationship token before ShareSession is constructed.
 */
internal class DirectSyncHost(
    private val cache: File,
    private val token: (String) -> ByteArray?,
    private val messages: (String) -> ShareSession.Events,
    private val stopped: (String) -> Unit,
    private val listenPort: Int = PORT,
): Closeable {
    private val closed=AtomicBoolean()
    private val listenerWorker=Executors.newSingleThreadExecutor()
    private val handshakes=Executors.newFixedThreadPool(4)
    private val links=ConcurrentHashMap.newKeySet<DirectTcp.Link>()
    @Volatile private var server:ServerSocket?=null

    fun start():Boolean {
        if(closed.get())return false
        return try{listenerWorker.execute(::serve);true}catch(_:RejectedExecutionException){false}
    }

    private fun serve(){
        try{
            val socket=ServerSocket().apply {
                reuseAddress=true
                bind(InetSocketAddress(InetAddress.getByName("0.0.0.0"),listenPort),BACKLOG)
                soTimeout=1000
            }
            server=socket
            while(!closed.get())try{
                val accepted=socket.accept()
                if(links.size>=MAX_ACTIVE){accepted.close();continue}
                try{handshakes.execute{admit(accepted)}}catch(_:RejectedExecutionException){accepted.close()}
            }catch(_:SocketTimeoutException){}
        }catch(_:SocketException){if(!closed.get())stopped("端到端直连监听已中断，等待重试")}
        catch(_:Exception){if(!closed.get())stopped("端到端直连暂不可用，等待网络恢复")}
        finally{server=null}
    }

    private fun admit(socket:java.net.Socket){
        var link:DirectTcp.Link?=null
        try{
            socket.tcpNoDelay=true
            link=DirectTcp.accept(socket,{ relation -> token(relation) },HANDSHAKE_MS)
            if(closed.get()){link.close();return}
            links.add(link)
            val relation=link.streams.relationHex
            val delegate=messages(relation)
            val session=ShareSession(link.streams.input,link.streams.output,link,cache,object:ShareSession.Events{
                override fun text(id:UUID,text:String,outgoing:Boolean)=delegate.text(id,text,outgoing)
                override fun offered(offer:ShareWire.Offer)=delegate.offered(offer)
                override fun progress(id:UUID,name:String,done:Long,total:Long,outgoing:Boolean)=delegate.progress(id,name,done,total,outgoing)
                override fun file(offer:ShareWire.Offer,local:File,outgoing:Boolean)=delegate.file(offer,local,outgoing)
                override fun notice(message:String)=delegate.notice(message)
                override fun failure(problem:Exception)=delegate.failure(problem)
                override fun sync(frame:ShareWire.Frame)=delegate.sync(frame)
                override fun catalog(data:ByteArray)=delegate.catalog(data)
                override fun rejected(offer:ShareWire.Offer)=delegate.rejected(offer)
                override fun fileFailed(message:String)=delegate.fileFailed(message)
                override fun closed(){links.remove(link);delegate.closed()}
            },true,true)
            delegate.attached(session)
            if(session.isClosed){links.remove(link);return}
            session.start()
        }catch(_:Exception){runCatching{link?.close()?:socket.close()};if(link!=null)links.remove(link)}
    }

    override fun close(){
        if(!closed.compareAndSet(false,true))return
        runCatching{server?.close()};server=null
        for(link in links.toList())runCatching{link.close()};links.clear()
        listenerWorker.shutdownNow();handshakes.shutdownNow()
    }

    companion object {
        const val PORT=24582
        private const val HANDSHAKE_MS=2500
        private const val BACKLOG=8
        private const val MAX_ACTIVE=16
    }
}
