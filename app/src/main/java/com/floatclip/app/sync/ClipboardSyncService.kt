package com.floatclip.app.sync

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.ClipboardManager
import android.content.Context
import android.content.Intent
import android.content.IntentFilter
import android.content.BroadcastReceiver
import android.net.ConnectivityManager
import android.net.Network
import android.net.NetworkCapabilities
import android.net.NetworkRequest
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.Build
import android.content.pm.PackageManager
import com.floatclip.app.R
import com.floatclip.app.files.FileRuntime
import com.floatclip.app.UnifiedActivity
import com.floatclip.app.clipboard.ClipStore
import com.floatclip.app.model.ClipEntry
import com.floatclip.app.notifications.FloatClipForeground
import com.floatclip.app.clipboard.ClipboardWrites
import com.floatclip.app.clipboard.DeviceIdentity
import com.floatclip.app.prefs.OverlayPreferences
import com.floatclip.probe.BluetoothPairHost
import com.floatclip.probe.DirectPairHost
import com.floatclip.probe.LanSyncHost
import com.floatclip.share.ClipboardSync
import com.floatclip.share.DirectEndpoint
import com.floatclip.share.DirectPairing
import com.floatclip.share.ClipboardImageTransfer
import com.floatclip.app.clipboard.ClipboardImageSyncEncoding
import com.floatclip.share.ShareSession
import com.floatclip.share.ShareWire
import org.json.JSONObject
import java.io.File
import java.net.Inet4Address
import java.net.InetSocketAddress
import java.net.Socket
import java.net.NetworkInterface
import java.security.MessageDigest
import java.util.Collections
import java.util.UUID
import java.util.concurrent.ConcurrentHashMap
import java.util.concurrent.Executors
import java.util.concurrent.TimeUnit
import java.util.function.Consumer
import java.util.concurrent.atomic.AtomicBoolean

/** Connection ownership belongs to this foreground service, never to an Activity. */
class ClipboardSyncService: Service() {
    private val actor=Executors.newSingleThreadScheduledExecutor()
    private val main=Handler(Looper.getMainLooper())
    private val hosts=ConcurrentHashMap<String,LanSyncHost>()
    private val links=ConcurrentHashMap<String,Link>()
    private val connectionTokens=ConcurrentHashMap<String,UUID>()
    private lateinit var prefs: SyncPreferences
    private lateinit var engine: ClipboardSync
    private lateinit var library: ClipStore
    private lateinit var imageStorage: ClipboardImageSyncStorage
    private lateinit var textOutbox: ClipboardTextOutbox
    private val textQueue=ArrayDeque<ClipboardTextOutbox.Item>()
    private var textOutboxHealthy=true
    private var pendingImage: ClipboardImageSyncStorage.Pending?=null
    private var imageStorageHealthy=true
    private val imageSending=ConcurrentHashMap<String,UUID>()
    private val preparingDirectImage=mutableSetOf<String>()
    private lateinit var clipboard: ClipboardManager
    private lateinit var networkManager: ConnectivityManager
    @Volatile private var paused=false
    @Volatile private var closing=false
    @Volatile private var pairingUntil=0L
    @Volatile private var lastCapture=""
    private lateinit var trust: android.content.SharedPreferences
    private lateinit var credentials: TrustedPeerStore
    private var backgroundCapture: com.floatclip.app.capture.BackgroundClipboardCapture?=null
    val backgroundCaptureConnected get()=backgroundCapture?.connected==true
    fun captureBootstrap()=if(!closing&&!paused&&prefs.enabled()&&prefs.backgroundCapture())backgroundCapture?.bootstrap() else null
    private val directRuntime=lazy {
        WifiDirectUpgrade(this,actor,
            {peer->links[peer]?.takeIf{it.kind=="bluetooth"&&!it.session.isClosed&&authorized(peer)}?.session},
            {peer->credentials.get(peer)?.token},
            {peer,offer,token,failed,registered ->
                runCatching {
                    val messages=peerMessages(peer,true,"wifi-direct")
                    WifiDirectTransferClient.join(this,offer,token,File(cacheDir,"sync-files"),messages,{ session ->
                        if(closing){session.close()}
                        else {
                            messages.attached(session)
                            session.start()
                            session.closeWhenIdle(actor,60)
                        }
                    },failed)
                }.onSuccess(registered).onFailure{failed()}
            })
    }
    private val direct get()=directRuntime.value
    internal fun prepareDirectTransfer(peer:String):java.util.concurrent.CompletableFuture<Boolean> = direct.prepare(peer)
    internal fun continueDirectTransfer(peer:String,id:String) = direct.continueAttempt(peer,id)
    internal fun declineDirectTransfer(peer:String,id:String) = direct.decline(peer,id)
    private var bluetooth: BluetoothSyncTransport?=null
    private var bluetoothPairing: BluetoothPairHost?=null
    private var directPairing: DirectPairHost?=null
    private var directHost: DirectSyncHost?=null
    private val directDialer=Executors.newCachedThreadPool()
    private val directConnecting=ConcurrentHashMap.newKeySet<String>()
    private val directFailures=ConcurrentHashMap<String,Int>()
    private val directRetryAt=ConcurrentHashMap<String,Long>()
    private val directPairClientBusy=AtomicBoolean()
    @Volatile private var directPairSocket:Socket?=null
    private val trustListener=android.content.SharedPreferences.OnSharedPreferenceChangeListener { _,_ -> if(!closing)actor.execute {
        if(::engine.isInitialized) { for(key in engine.peerKeys())if(!authorized(key)){links.remove(key)?.close();engine.forget(key);dropImagePeer(key)} };refreshDirectHost();refreshDirectClients();refreshUi()
    }}
    private fun authorized(key: String)=trust.getBoolean("peer-"+key,false)
    private var pairRequest: Consumer<Boolean>?=null
    private var registered=false
    @Volatile var status="正在准备共享";private set
    val connectedCount get()=links.size
    @Volatile private var pendingOutgoingCount=0
    fun pairingOpen()=prefs.enabled()&&!prefs.connectionsPaused()&&System.currentTimeMillis()<pairingUntil
    fun closePairing() {
        pairingUntil=0L
        pairRequest?.accept(false);pairRequest=null
        bluetoothPairing?.close();bluetoothPairing=null
        directPairing?.close();directPairing=null
        runCatching{directPairSocket?.close()};directPairSocket=null
        if(closing)return
        actor.execute {
            setStatus(if(links.isEmpty()) "配对窗口已关闭 · 等待已授权设备" else "配对窗口已关闭 · 已授权设备保持连接")
            refreshUi()
        }
    }
    fun firstSession(): ShareSession?=links.values.firstOrNull()?.session

    private data class Queued(val frame: ShareWire.Frame,val sendGeneration: String,val receiveGeneration: String)
    private inner class Link(val key: String,val session: ShareSession,val kind:String) {
        private val writer=Executors.newSingleThreadExecutor()
        private val pending=ConcurrentHashMap<Int,Queued>()
        private val scheduled=AtomicBoolean()
        fun send(frame: ShareWire.Frame) {
            if(closing||paused||prefs.connectionsPaused())return
            val p=prefs.policy();pending[frame.type]=Queued(frame,p.appliedSend,p.appliedReceive)
            schedule()
        }
        private fun schedule(){if(scheduled.compareAndSet(false,true))runCatching {writer.execute {
            try {
                while(!closing&&!paused&&prefs.enabled()&&!prefs.connectionsPaused()&&links[key]===this) {
                    val queued=listOf(ClipboardSync.HELLO,ClipboardSync.ACK,ClipboardSync.CLIP).firstNotNullOfOrNull{pending.remove(it)}?:break
                    val frame=queued.frame;val p=prefs.policy()
                    if((frame.type!=ClipboardSync.CLIP||p.sending&&queued.sendGeneration==p.sendGeneration)&&(frame.type!=ClipboardSync.ACK||p.receiving&&queued.receiveGeneration==p.receiveGeneration)&&authorized(key)&&engine.maySend(key,frame))runCatching {session.sendSync(frame)}.onFailure{session.close()}
                }
            } finally {scheduled.set(false);if(pending.isNotEmpty()&&!closing&&!paused&&!prefs.connectionsPaused()&&links[key]===this)schedule()}
        }}.onFailure{scheduled.set(false)}}
        fun close(){pending.clear();writer.shutdownNow();session.close()}
    }
    private val clipListener=ClipboardManager.OnPrimaryClipChangedListener {
        runCatching {clipboard.primaryClip?.let{SyncRuntime.observe(this,it)}}
    }
    private val networkCallback=object: ConnectivityManager.NetworkCallback() {
        override fun onAvailable(network: Network){refreshNetwork()}
        override fun onLost(network: Network){refreshNetwork()}
        override fun onLinkPropertiesChanged(network: Network,properties: android.net.LinkProperties){refreshNetwork()}
    }
    private val hotspotReceiver=object: BroadcastReceiver(){override fun onReceive(c: Context?,i: Intent?){refreshNetwork()}}
    private val bluetoothReceiver=object: BroadcastReceiver(){override fun onReceive(c: Context?,i: Intent?){
        if(i?.action==android.bluetooth.BluetoothAdapter.ACTION_STATE_CHANGED&&!closing)actor.execute{
            bluetooth?.close();bluetooth=null
            bluetoothPairing?.close();bluetoothPairing=null
            if(::engine.isInitialized){refreshBluetooth();refreshBluetoothPairing()}
        }
    }}

    override fun onCreate() {
        super.onCreate();prefs=SyncPreferences(this);clipboard=getSystemService(ClipboardManager::class.java)
        trust=getSharedPreferences("share-pairs",MODE_PRIVATE);trust.registerOnSharedPreferenceChangeListener(trustListener)
        credentials=TrustedPeerStore(this)
        lastCapture=runCatching{clipboard.primaryClip?.let{SyncRuntime.stamp(it)}}.getOrNull().orEmpty()
        FloatClipForeground.enter(this)
        SyncRuntime.attach(this)
        library=ClipStore(this)
        imageStorage=ClipboardImageSyncStorage(this)
        textOutbox=ClipboardTextOutbox(this)
        networkManager=getSystemService(ConnectivityManager::class.java)
        actor.execute {
            runCatching {
                runCatching {textQueue.addAll(textOutbox.load())}.onFailure {
                    textOutboxHealthy=false
                    setStatus("待同步文字队列无法读取，原文件已保留；暂停新的文字发送")
                }
                pendingImage=runCatching{imageStorage.load()}.getOrElse{
                    imageStorageHealthy=false
                    setStatus("图片同步状态暂时无法读取，文字共享仍可使用")
                    null
                }
                val local=DeviceIdentity.json(this)
                engine=ClipboardSync(ClipboardSync.Device(UUID.fromString(local.getString("id")),local.getString("name"),"android"),EncryptedSyncStorage(this),object:ClipboardSync.Events {
                    override fun send(peer: String,frame: ShareWire.Frame){links[peer]?.send(frame)}
                    override fun history(entry: ClipboardSync.Entry){library.receiveShared(entry);historyChanged()}
                    override fun apply(entry: ClipboardSync.Entry){val grant=engine.applicationGrant();val generation=prefs.policy().appliedApply;main.post {
                        val current=runCatching{clipboard.primaryClip}.getOrNull()
                        if(current!=null&&!ClipboardWrites.isOwnClip(this@ClipboardSyncService,current.description)&&SyncRuntime.stamp(current)!=lastCapture) {
                            SyncRuntime.observe(this@ClipboardSyncService,current);return@post
                        }
                        if(!closing&&!paused&&!prefs.connectionsPaused()&&prefs.enabled()&&prefs.receiving()&&prefs.applying()&&prefs.policy().applyGeneration==generation&&engine.peerViews().any{it.device.id==entry.source.id&&authorized(it.key)}&&engine.mayApply(entry,grant)) {
                            runCatching{ClipboardWrites.write(this@ClipboardSyncService,clipboard,entry.text)}.onFailure{setStatus("内容已收到，当前系统未允许写入剪贴板")}
                        }
                    }}
                })
                // Pairing grants remain authoritative during migration. The encrypted token
                // store supplements legacy hash-only grants and is pruned when trust is revoked.
                val authorizedKeys=trust.all.keys.filter{it.startsWith("peer-")&&trust.getBoolean(it,false)}.map{it.removePrefix("peer-")}.toSet()
                credentials.retain(authorizedKeys)
                for(key in engine.peerKeys())if(!authorized(key)){engine.forget(key);dropImagePeer(key)}
                configureEngine();setStatus("等待已授权设备 · Android 11 后台读取受系统限制")
                refreshBluetooth()
                scheduleMaintenance(RETRY_SECONDS)
                refreshHosts();refreshDirectHost();refreshDirectClients()
            }.onFailure {setStatus("无法读取共享状态，请保留数据后检查存储");pauseImmediately()}
        }
        clipboard.addPrimaryClipChangedListener(clipListener)
        networkManager.registerNetworkCallback(NetworkRequest.Builder().addTransportType(NetworkCapabilities.TRANSPORT_WIFI).build(),networkCallback)
        registerReceiver(hotspotReceiver,IntentFilter("android.net.wifi.WIFI_AP_STATE_CHANGED"))
        registerReceiver(bluetoothReceiver,IntentFilter(android.bluetooth.BluetoothAdapter.ACTION_STATE_CHANGED));registered=true
    }
    override fun onStartCommand(intent: Intent?,flags: Int,startId: Int): Int {
        if(intent?.action==PAUSE){pauseConnections();return if(prefs.keepAlive()) START_STICKY else START_NOT_STICKY}
        if(intent?.action==RESUME){resumeConnections();return if(prefs.keepAlive()) START_STICKY else START_NOT_STICKY}
        if(!prefs.enabled()){pauseImmediately();stopSelf();return START_NOT_STICKY}
        if(intent?.action==PAIR){
            prefs.saveConnectionsPaused(false)
            val until=System.currentTimeMillis()+90000;pairingUntil=until
            actor.execute{refreshBluetoothPairing();refreshDirectPairing()}
            actor.schedule({if(!closing&&pairingUntil==until){bluetoothPairing?.close();bluetoothPairing=null;directPairing?.close();directPairing=null;if(links.isEmpty())setStatus("等待已授权设备自动连接")}},90,TimeUnit.SECONDS)
        }
        actor.execute {if(::engine.isInitialized&&!closing){runCatching{configureEngine();refreshHosts();refreshDirectHost();refreshDirectClients();refreshBluetooth();refreshBluetoothPairing();refreshDirectPairing()}.onFailure{setStatus("共享配置未保存，已暂停");pauseImmediately()}}}
        return if (prefs.keepAlive()) START_STICKY else START_NOT_STICKY
    }
    private var maintenance: java.util.concurrent.ScheduledFuture<*>? = null

    private fun scheduleMaintenance(seconds: Long) {
        if (closing) return
        maintenance?.cancel(false)
        maintenance = actor.schedule(::maintainConnections, seconds, TimeUnit.SECONDS)
    }

    private fun retrySoon() {
        if ((maintenance?.getDelay(TimeUnit.MILLISECONDS) ?: Long.MAX_VALUE) > TimeUnit.SECONDS.toMillis(RETRY_SECONDS)) {
            scheduleMaintenance(RETRY_SECONDS)
        }
    }

    private fun maintainConnections() {
        maintenance = null
        var pendingWork = false
        if (!closing && !paused && prefs.enabled() && ::engine.isInitialized) runCatching {
            configureEngine()
            val now = System.currentTimeMillis()
            drainTextQueue()
            val pending = engine.pendingPeers(now) + currentImagePeers(now)
            pendingOutgoingCount = pending.size+textQueue.size
            if (!prefs.connectionsPaused()) {
                pendingWork = pending.isNotEmpty()
                for (key in links.keys) {
                    engine.retry(key, now)
                    trySendImage(key)
                }
                refreshHosts()
                refreshDirectClients()
                refreshBluetooth()
                if(pairingOpen())refreshDirectPairing()
                val disconnected = pending.filterNot(links::containsKey).toSet()
                if (disconnected.isNotEmpty()) bluetooth?.nudge(disconnected)
            }
        }.onFailure { setStatus("待发送内容未保存，请检查本机存储") }
        scheduleMaintenance(if (pendingWork) RETRY_SECONDS else IDLE_SECONDS)
    }

    private fun configureEngine(){
        val applied=SyncPolicy.apply(prefs,engine)
        paused=!applied.enabled
        if((!applied.enabled||!applied.sending||!prefs.imageSharing())&&pendingImage!=null)clearPendingImage()
        if(closing||paused||!prefs.backgroundCapture()) {
            backgroundCapture?.close();backgroundCapture=null
        } else if(backgroundCapture==null) {
            backgroundCapture=com.floatclip.app.capture.BackgroundClipboardCapture(prefs,
                {text,event,excluded,generation->copied(text,event,excluded,generation)},
                {refreshUi()})
        }
        backgroundCapture?.refreshConsent()
    }
    fun copied(text: String,event: String,excluded: Boolean=false,shareGeneration: String?=null,recordHistory: Boolean=true) {
        if(closing||paused||!prefs.enabled())return
        actor.execute {
            if(!closing&&!paused&&::engine.isInitialized&&event!=lastCapture&&prefs.enabled()) {
                runCatching {
                    configureEngine();refreshBluetooth();val p=prefs.policy();val mayShare=!excluded&&!prefs.connectionsPaused()&&SyncPolicy.mayShare(p,shareGeneration)
                    if(!excluded&&recordHistory)library.addText(text)
                    clearPendingImage(abortInFlight=true)
                    // The engine's legacy outbox stores only one frame. Queue individual
                    // foreground/authorized-ADB captures before invoking it, one ACK at a time.
                    // Never send old frames after consent changes or sensitive clipboard writes.
                    if(!mayShare) {
                        clearTextQueue()
                        engine.copied("",System.currentTimeMillis(),true)
                    } else {
                        engine.invalidateApplications()
                        if(textOutboxHealthy && textQueue.none{it.stamp==event}) {
                            check(textQueue.size<ClipboardTextOutbox.MAX_ITEMS) {
                                "发送队列已满；这条内容仍保留在本机剪贴板历史"
                            }
                            updateTextQueue(textQueue.toList()+ClipboardTextOutbox.Item(
                                event,text,System.currentTimeMillis(),p.sendGeneration))
                        }
                        drainTextQueue()
                    }
                    pendingOutgoingCount=engine.pendingPeers(System.currentTimeMillis()).size+textQueue.size
                    lastCapture=event
                    if(!excluded&&recordHistory)historyChanged()
                    if(mayShare) { bluetooth?.nudge(); retrySoon() }
                }.onFailure{setStatus("当前内容未同步，请检查存储或文字长度")}
            }
        }
    }
    private fun updateTextQueue(items:List<ClipboardTextOutbox.Item>) {
        if(!textOutboxHealthy)return
        // Commit the encrypted file before mutating in-memory journal state.
        textOutbox.save(items)
        textQueue.clear();textQueue.addAll(items)
    }
    private fun clearTextQueue() {
        if(textOutboxHealthy && textQueue.isNotEmpty())updateTextQueue(emptyList())
    }
    private fun drainTextQueue(ackedId:UUID?=null) {
        if(!textOutboxHealthy||closing||paused||prefs.connectionsPaused()||!prefs.enabled()||!prefs.sending())return
        val policy=prefs.policy()
        // The receiver's consent and identity must be fully negotiated before we
        // allocate a new core event: otherwise a queued item might be acknowledged by nobody.
        val connectedPeers=engine.connectedPeers()
        val readyPeers=engine.peerViews().any { it.enabled && it.receive && authorized(it.key) && it.key in connectedPeers }
        if(!readyPeers)return
        for(i in 0..1) {
            val head=textQueue.firstOrNull()?:return
            if(head.sendGeneration!=policy.sendGeneration) {
                clearTextQueue();return
            }
            val now=System.currentTimeMillis()
            // A remembered but currently offline peer must not freeze the live FIFO for
            // every connected device. The core still retains that peer's latest pending
            // value; later dispatches replace it with the newest clipboard state.
            val connectedPending=ClipboardTextOutbox.connectedPending(engine.pendingPeers(now),connectedPeers)
            if(head.dispatched) {
                if(ackedId?.toString()==head.syncId && connectedPending.isEmpty()) {
                    // All currently connected recipients committed this exact frame.
                    updateTextQueue(textQueue.drop(1))
                    continue
                }
                if(connectedPending.isNotEmpty())return
                // If the only recipient disappeared before ACK, preserve the journal
                // and retry when a trusted session becomes ready or the core TTL elapses.
                if(ackedId==null && now-head.lastSentAt < ClipboardSync.RETRY_TTL)return
            } else if(connectedPending.isNotEmpty())return
            val sent=engine.copied(head.text,now,false) ?: return
            updateTextQueue(textQueue.toList().mapIndexed{index,item ->
                if(index==0)item.copy(dispatched=true,syncId=sent.id.toString(),lastSentAt=now) else item
            })
            return
        }
    }

    fun copiedImage(entry:ClipEntry) {
        if(closing||paused||prefs.connectionsPaused()||!prefs.enabled()||!prefs.imageSharing()||entry.kind!="image"||entry.sourceDeviceId!="local")return
        actor.execute {
            if(closing||paused||prefs.connectionsPaused()||!::engine.isInitialized||!prefs.enabled()||!prefs.imageSharing())return@execute
            runCatching {
                configureEngine();refreshBluetooth()
                val policy=prefs.policy()
                if(!policy.sending)return@runCatching
                clearPendingImage(abortInFlight=true)
                clearTextQueue() // image is the new head; stale text must not replay afterwards
                // A local image is the newest clipboard event. Invalidate any older text outbox
                // before transferring the image bytes, preserving latest-value ordering.
                engine.copied("",System.currentTimeMillis(),true)
                // Keep the admitted session alive; queued stale text is rejected by engine.maySend.
                if(!imageStorageHealthy)return@runCatching
                val peers=engine.peerViews().filter{it.enabled&&it.receive&&authorized(it.key)}.map{it.key}.toSet()
                if(peers.isEmpty())return@runCatching
                // Only the outgoing protocol requires PNG. Keep the local full-resolution
                // JPEG immediately usable; normalize a bounded copy on the sync worker.
                val transport=ClipboardImageSyncEncoding.prepare(library.readImage(entry))
                val pending=ClipboardImageSyncStorage.Pending(
                    UUID.randomUUID(),entry.imageRef,entry.imageSha256,transport.width,transport.height,
                    entry.createdAt,System.currentTimeMillis(),peers
                )
                ClipboardImageTransfer.validatePng(transport.bytes,ClipboardImageTransfer.Meta(
                    pending.id,pending.createdAt,pending.width,pending.height
                ))
                persistPendingImage(pending);imageSending.clear()
                pendingOutgoingCount=(engine.pendingPeers(System.currentTimeMillis())+peers).size
                for(key in peers)trySendImage(key)
                if(prefs.reconnect())bluetooth?.nudge(peers)
                SignalLocalReconnect()
                retrySoon()
            }.onFailure{setStatus("图片已保存在本机，但跨设备同步尚未完成")}
        }
    }
    private fun SignalLocalReconnect(){refreshHosts();refreshDirectHost();refreshDirectClients();refreshBluetooth()}
    private fun persistPendingImage(value:ClipboardImageSyncStorage.Pending?) {
        check(imageStorageHealthy){"图片同步状态不可写"}
        imageStorage.save(value);pendingImage=value
    }
    private fun closeLinksForOrdering(keys:Collection<String>) {
        for(key in keys.toSet()) {
            val link=links.remove(key)?:continue
            connectionTokens.remove(key);imageSending.remove(key)
            FileRuntime.get(this).disconnected(key,link.session)
            runCatching{link.close()};runCatching{engine.disconnected(key)}
        }
    }
    private fun clearPendingImage(abortInFlight:Boolean=true) {
        val inFlight=imageSending.keys.toList()
        if(pendingImage!=null) {
            check(imageStorageHealthy){"图片同步状态不可写"}
            imageStorage.save(null);pendingImage=null
        }
        imageSending.clear()
        if(abortInFlight&&inFlight.isNotEmpty())closeLinksForOrdering(inFlight)
    }
    private fun currentImagePeers(now:Long):Set<String> {
        val pending=pendingImage?:return emptySet()
        val age=now-pending.queuedAt
        if(age<0||age>ClipboardSync.RETRY_TTL){clearPendingImage();return emptySet()}
        return pending.peers
    }
    private fun dropImagePeer(key:String) {
        val inFlight=imageSending.remove(key)!=null
        val pending=pendingImage
        if(pending!=null&&key in pending.peers) {
            val peers=pending.peers-key
            runCatching{persistPendingImage(if(peers.isEmpty())null else pending.copy(peers=peers))}
                .onFailure{imageStorageHealthy=false;setStatus("图片同步状态未保存，暂停图片重试")}
        }
        if(inFlight)closeLinksForOrdering(listOf(key))
    }
    private fun imageTemp(id:UUID,key:String)=File(File(cacheDir,"sync-files").apply{mkdirs()},"clipboard-"+id.toString().replace("-","")+"-"+key.take(12)+".png")
    private fun trySendImage(key:String,allowDirect:Boolean=true) {
        if(closing||paused||prefs.connectionsPaused()||!prefs.enabled()||!prefs.sending()||!prefs.imageSharing()||!imageStorageHealthy||imageSending.containsKey(key))return
        val link=links[key]?:return
        val pending=pendingImage?:return
        if(key !in currentImagePeers(System.currentTimeMillis()))return
        val peer=engine.peerViews().firstOrNull{it.key==key}
        if(peer==null||!peer.enabled||!peer.receive||!authorized(key)){dropImagePeer(key);return}
        if(key in preparingDirectImage)return
        val path=imageTemp(pending.id,key)
        runCatching {
            val entry=library.findImage(pending.imageRef)?:error("待发送图片已删除")
            val bytes=library.readImage(entry)
            if(allowDirect&&bytes.size>=1024*1024&&link.kind=="bluetooth"&&link.session.supportsWifiDirect()) {
                preparingDirectImage.add(key)
                prepareDirectTransfer(key).whenComplete { _,_ -> if(!closing)actor.execute {
                    preparingDirectImage.remove(key)
                    trySendImage(key,false)
                } }
                return
            }
            val expected=pending.sha256.chunked(2).map{it.toInt(16).toByte()}.toByteArray()
            check(MessageDigest.isEqual(MessageDigest.getInstance("SHA-256").digest(bytes),expected)){"待发送图片已变化"}
            val transport=ClipboardImageSyncEncoding.prepare(bytes)
            check(transport.width==pending.width&&transport.height==pending.height){"图片共享尺寸已变化"}
            ClipboardImageTransfer.validatePng(transport.bytes,ClipboardImageTransfer.Meta(pending.id,pending.createdAt,pending.width,pending.height))
            path.writeBytes(transport.bytes)
            check(imageSending.putIfAbsent(key,pending.id)==null)
            link.session.sendFile(path,ClipboardImageTransfer.name(pending.id,pending.createdAt,pending.width,pending.height))
        }.onFailure{imageSending.remove(key);runCatching{path.delete()}}
    }
    private fun finishImagePeer(key:String,id:UUID,delivered:Boolean) {
        imageSending.remove(key);runCatching{imageTemp(id,key).delete()}
        if(!delivered)return
        val pending=pendingImage?:return
        if(pending.id!=id||key !in pending.peers)return
        val peers=pending.peers-key
        runCatching{persistPendingImage(if(peers.isEmpty())null else pending.copy(peers=peers))}
            .onFailure{imageStorageHealthy=false;setStatus("图片同步状态未保存，暂停图片重试")}
    }
    private fun mayReceiveImage(key:String,offer:ShareWire.Offer,meta:ClipboardImageTransfer.Meta):Boolean {
        if(offer.size !in 45L..ClipboardImageTransfer.MAX_BYTES)return false
        val peer=engine.peerViews().firstOrNull{it.key==key}?:return false
        return !closing&&!paused&&!prefs.connectionsPaused()&&prefs.enabled()&&prefs.receiving()&&prefs.imageSharing()&&peer.enabled&&peer.send&&authorized(key)
    }
    private fun receiveImage(key:String,offer:ShareWire.Offer,file:File) {
        try {
            val meta=ClipboardImageTransfer.parse(offer.name)
            check(mayReceiveImage(key,offer,meta)){"未授权接收剪贴板图片"}
            val bytes=file.readBytes()
            check(bytes.size.toLong()==offer.size&&MessageDigest.isEqual(MessageDigest.getInstance("SHA-256").digest(bytes),offer.hash)){"图片传输校验失败"}
            ClipboardImageTransfer.validatePng(bytes,meta)
            val peer=engine.peerViews().firstOrNull{it.key==key}?:error("设备身份缺失")
            engine.invalidateApplications()
            library.receiveSharedImage(meta.id,peer.device,bytes,meta.width,meta.height,meta.createdAt)
            historyChanged();setStatus("已收到 "+peer.device.name+" 的剪贴板图片")
        } finally {runCatching{file.delete()}}
    }

    fun answerPairing(answer: Boolean){pairRequest?.accept(answer);pairRequest=null}
    fun refreshUi(){SyncRuntime.changed()}
    /** Pause transport sessions without changing the master sharing preference or revoking trust. */
    fun pauseConnections(){
        if(closing||!prefs.enabled())return
        prefs.saveConnectionsPaused(true);pairingUntil=0L;pairRequest?.accept(false);pairRequest=null
        bluetoothPairing?.close();bluetoothPairing=null
        actor.execute {
            for(host in hosts.values.toList())host.close();hosts.clear()
            directHost?.close();directHost=null
            directPairing?.close();directPairing=null
            bluetooth?.close();bluetooth=null
            for((key,link) in links.entries.toList()){
                FileRuntime.get(this@ClipboardSyncService).disconnected(key,link.session)
                links.remove(key,link);runCatching{engine.disconnected(key)};link.close()
            }
            setStatus("共享连接已暂停 · 授权与设置已保留");refreshUi()
        }
    }
    fun resumeConnections(){
        if(closing||!prefs.enabled())return
        prefs.saveConnectionsPaused(false)
        actor.execute {if(!closing&&!paused&&::engine.isInitialized){refreshHosts();refreshDirectHost();refreshDirectClients();refreshBluetooth();refreshBluetoothPairing();refreshDirectPairing();retrySoon();setStatus("共享连接已恢复 · 正在连接已授权设备");refreshUi()}}
    }
    fun pauseImmediately(){
        if(closing)return
        backgroundCapture?.close();backgroundCapture=null
        paused=true;pairingUntil=0;pairRequest?.accept(false);pairRequest=null
        bluetoothPairing?.close();bluetoothPairing=null
        directPairing?.close();directPairing=null
        runCatching{directPairSocket?.close()};directPairSocket=null
        for((key,link) in links){FileRuntime.get(this).disconnected(key,link.session);link.close()};links.clear()
        actor.execute{for(host in hosts.values)host.close();hosts.clear();directHost?.close();directHost=null;directPairing?.close();directPairing=null;bluetooth?.close();bluetooth=null;if(::engine.isInitialized)runCatching{engine.configure(false,prefs.sending(),prefs.receiving(),prefs.applying())}}
        setStatus("共享已暂停")
    }
    /** User file requests and a changed local shelf can wake a trusted short connection. */
    fun requestFileConnection(peer:String?=null) {
        actor.execute {
            if(closing || paused || prefs.connectionsPaused() || !prefs.enabled())return@execute
            if(peer!=null && !authorized(peer))return@execute
            refreshHosts();refreshDirectHost();refreshDirectClients();refreshBluetooth()
            if(prefs.reconnect())bluetooth?.nudge(peer?.let{setOf(it)})
        }
    }

    private fun refreshBluetooth(){
        if(Build.VERSION.SDK_INT>=Build.VERSION_CODES.S && checkSelfPermission(android.Manifest.permission.BLUETOOTH_CONNECT)!=PackageManager.PERMISSION_GRANTED){
            bluetooth?.close();bluetooth=null
            if(status!="蓝牙短连接需要“附近设备”权限；局域网仍可用")setStatus("蓝牙短连接需要“附近设备”权限；局域网仍可用")
            return
        }
        if(closing||paused||!prefs.enabled()||prefs.connectionsPaused()||!prefs.reconnect()){
            bluetooth?.close();bluetooth=null;return
        }
        if(bluetooth!=null){bluetooth?.start();return}
        bluetooth=BluetoothSyncTransport(this,credentials,::authorized,
            {key->!closing&&!paused&&prefs.enabled()&&!prefs.connectionsPaused()&&prefs.reconnect()&&!links.containsKey(key)},
            {key->peerMessages(key,false,"bluetooth")},
            {message->if(!closing&&links.isEmpty())setStatus(message)}
        ).also{it.start()}
    }

    private fun refreshBluetoothPairing(){
        if(Build.VERSION.SDK_INT>=Build.VERSION_CODES.S && checkSelfPermission(android.Manifest.permission.BLUETOOTH_CONNECT)!=PackageManager.PERMISSION_GRANTED){
            bluetoothPairing?.close();bluetoothPairing=null
            if(pairingOpen()&&status!="蓝牙配对需要“附近设备”权限；局域网仍可用")setStatus("蓝牙配对需要“附近设备”权限；局域网仍可用")
            return
        }
        if(closing||paused||!prefs.enabled()||prefs.connectionsPaused()||!pairingOpen()||!SyncRuntime.hasObserver()){
            bluetoothPairing?.close();bluetoothPairing=null;return
        }
        if(bluetoothPairing!=null)return
        lateinit var host: BluetoothPairHost
        host=BluetoothPairHost(object:BluetoothPairHost.Events{
            override fun pairingAllowed()=!closing&&!paused&&prefs.enabled()&&!prefs.connectionsPaused()&&pairingOpen()&&SyncRuntime.hasObserver()
            override fun verify(code:String,answer:Consumer<Boolean>){main.post{
                if(!pairingAllowed()){answer.accept(false);return@post}
                pairRequest?.accept(false);pairRequest=answer;SyncRuntime.verify(code,answer)
            }}
            override fun paired(token:ByteArray,bluetoothAddress:String){
                val key=TrustedPeerStore.hash(token)
                var trustSaved=false
                try {
                    credentials.putVerified(key,token)
                    if(!trust.edit().putBoolean("peer-"+key,true).commit())throw java.io.IOException("Cannot persist authorization")
                    trustSaved=true
                    credentials.rememberBluetooth(key,bluetoothAddress)
                } catch(e: Exception) {
                    if(trustSaved)trust.edit().remove("peer-"+key).commit()
                    runCatching{credentials.remove(key)}
                    throw e
                }
                actor.execute{setStatus("蓝牙设备已授权 · 后续可短连接自动同步");refreshUi()}
            }
            override fun stopped(message:String){if(!closing)actor.execute{
                if(bluetoothPairing===host)bluetoothPairing=null
                if(pairingOpen())setStatus(message)
            }}
        })
        if(host.start())bluetoothPairing=host else host.close()
    }

    private fun persistDirectCredential(token:ByteArray,endpoint:DirectEndpoint):String {
        val key=TrustedPeerStore.hash(token);var trustSaved=false
        try {
            credentials.putVerified(key,token);credentials.rememberDirect(key,endpoint)
            if(!trust.edit().putBoolean("peer-"+key,true).commit())throw java.io.IOException("Cannot persist authorization")
            trustSaved=true;return key
        } catch(e:Exception) {
            if(trustSaved)trust.edit().remove("peer-"+key).commit() else trust.edit().remove("peer-"+key).commit()
            runCatching{credentials.remove(key)};throw e
        }
    }

    fun pairDirect(address:String) {
        if(closing||paused||!prefs.enabled())throw java.io.IOException("共享服务未运行")
        val endpoint=runCatching{DirectEndpoint.parse("p2p|"+address.trim()+"|24582")}.getOrElse{throw java.io.IOException("请输入可达设备的 IP 地址",it)}
        if(!directPairClientBusy.compareAndSet(false,true))throw java.io.IOException("已有 P2P 配对正在进行")
        prefs.saveConnectionsPaused(false);val until=System.currentTimeMillis()+90000;pairingUntil=until
        actor.execute{refreshBluetoothPairing();refreshDirectPairing();setStatus("正在通过可达 IP 建立首次 P2P 配对");refreshUi()}
        try {
            directDialer.execute {
                var relation:String?=null
                try {
                    Socket().use { socket ->
                        directPairSocket=socket;socket.tcpNoDelay=true;socket.connect(InetSocketAddress(endpoint.address,DirectPairHost.PORT),5000);socket.soTimeout=75000
                        DirectPairing.connect(socket.getInputStream(),socket.getOutputStream(),{code->
                            if(!pairingOpen()||!SyncRuntime.hasObserver())false else {
                                val answer=java.util.concurrent.CompletableFuture<Boolean>();main.post{if(pairingOpen())SyncRuntime.verify(code,java.util.function.Consumer<Boolean>{accepted->answer.complete(accepted)}) else answer.complete(false)}
                                runCatching{answer.get(60,TimeUnit.SECONDS)&&pairingOpen()}.getOrDefault(false)
                            }
                        },{token->relation=persistDirectCredential(token,endpoint)},{relation?.let{key->trust.edit().remove("peer-"+key).commit();runCatching{credentials.remove(key)}}})
                    }
                    actor.execute{setStatus("P2P 设备已授权 · 正在建立加密同步");directFailures.remove(relation);directRetryAt.remove(relation);refreshDirectClients();refreshUi()}
                } catch(e:Exception) {
                    if(!closing)actor.execute{setStatus(if(e is java.net.SocketTimeoutException)"P2P 配对超时" else "P2P 配对未完成 · 请检查可达 IP 和识别码");refreshUi()}
                } finally {directPairSocket=null;directPairClientBusy.set(false)}
            }
        } catch(e:java.util.concurrent.RejectedExecutionException) {directPairClientBusy.set(false);throw java.io.IOException("P2P 配对线程不可用",e)}
    }

    private fun refreshDirectPairing(){
        if(closing||paused||!prefs.enabled()||prefs.connectionsPaused()||!pairingOpen()||!SyncRuntime.hasObserver()){
            directPairing?.close();directPairing=null;return
        }
        if(directPairing!=null)return
        lateinit var host:DirectPairHost
        host=DirectPairHost(object:DirectPairHost.Events{
            override fun pairingAllowed()=!closing&&!paused&&prefs.enabled()&&!prefs.connectionsPaused()&&pairingOpen()&&SyncRuntime.hasObserver()
            override fun verify(code:String,answer:Consumer<Boolean>){main.post{
                if(!pairingAllowed()){answer.accept(false);return@post}
                pairRequest?.accept(false);pairRequest=answer;SyncRuntime.verify(code,answer)
            }}
            override fun paired(token:ByteArray,remoteAddress:String){
                val endpoint=DirectEndpoint.parse("p2p|"+remoteAddress+"|24582");persistDirectCredential(token,endpoint)
                actor.execute{setStatus("直连设备已授权 · 正在建立加密同步");refreshDirectHost();refreshDirectClients();refreshUi()}
            }
            override fun stopped(message:String){if(!closing)actor.execute{
                if(directPairing===host)directPairing=null
                if(pairingOpen())setStatus(message)
            }}
        })
        if(host.start())directPairing=host else host.close()
    }

    private fun peerMessages(peer: String,replaceExisting: Boolean=true,kind:String="lan"): ShareSession.Events {
        val token=UUID.randomUUID()
        return object:ShareSession.Events {
            override fun attached(session: ShareSession){actor.execute {
                if(closing||paused||!prefs.enabled()||prefs.connectionsPaused()||!authorized(peer)||session.isClosed||(!replaceExisting&&!prefs.reconnect())){session.close();return@execute}
                val previous=links[peer]
                fun priority(value:String)=when(value){"wifi-direct"->4;"direct"->3;"lan"->2;else->1}
                if(previous!=null&&(!replaceExisting||previous.session.hasActiveFile()||priority(previous.kind)>=priority(kind))){session.close();return@execute}
                // Publish ownership only after admission. A rejected Bluetooth candidate
                // must never invalidate callbacks belonging to the existing LAN session.
                connectionTokens[peer]=token
                if(previous!=null){FileRuntime.get(this@ClipboardSyncService).disconnected(peer,previous.session);links.remove(peer,previous);previous.close()}
                links[peer]=Link(peer,session,kind)
                FileRuntime.get(this@ClipboardSyncService).attach(peer,session,kind){!closing&&!paused&&!prefs.connectionsPaused()&&prefs.enabled()&&authorized(peer)&&connectionTokens[peer]==token&&engine.peerViews().none{it.key==peer&&!it.enabled}}
                runCatching{configureEngine();engine.connected(peer);setStatus("${links.size} 台设备已连接 · "+when(kind){"direct"->"端到端直连";"wifi-direct"->"Wi-Fi 直连";"bluetooth"->"蓝牙加密共享";else->"局域网加密共享"})}.onFailure{links.remove(peer)?.close();setStatus("设备授权状态未保存")}
            }}
            override fun sync(frame: ShareWire.Frame){if(!closing)actor.execute{if(!closing&&!paused&&prefs.enabled()&&!prefs.connectionsPaused()&&(frame.type!=ClipboardSync.CLIP||prefs.receiving())&&authorized(peer)&&connectionTokens[peer]==token)runCatching{
                configureEngine();engine.accept(peer,frame,System.currentTimeMillis())
                if(frame.type==ClipboardSync.ACK || frame.type==ClipboardSync.HELLO)
                    drainTextQueue(if(frame.type==ClipboardSync.ACK)frame.id else null)
                pendingOutgoingCount=engine.pendingPeers(System.currentTimeMillis()).size+textQueue.size
                if(frame.type==ClipboardSync.HELLO) {
                    engine.peerViews().firstOrNull{it.key==peer}?.let{credentials.rememberDevice(peer,it.device)}
                    FileRuntime.get(this@ClipboardSyncService).publish()
                    if(kind=="wifi-direct")direct.ready(peer)
                    trySendImage(peer)
                    refreshUi()
                }
            }.onFailure{links.remove(peer)?.close();setStatus("设备授权或同步校验失败，请重新核对")}}}
            override fun text(id: UUID,value: String,outgoing: Boolean)=Unit
            override fun catalog(data:ByteArray) {
                if(closing)return
                actor.execute {
                    if(connectionTokens[peer]!=token)return@execute
                    runCatching {
                        val json=JSONObject(ShareWire.text(data))
                        val session=links[peer]?.session?:return@runCatching
                        if(json.optString("op")=="wifi-direct")direct.receive(peer,session,json)
                        else FileRuntime.get(this@ClipboardSyncService).catalog(peer,data)
                    }.onFailure {links[peer]?.close();setStatus("文件清单校验失败，可重新连接后重试")}
                }
            }

            override fun offered(offer: ShareWire.Offer){
                if(connectionTokens[peer]!=token)return
                val image=ClipboardImageTransfer.tryParse(offer.name)
                if(image!=null){actor.execute{if(connectionTokens[peer]!=token)return@execute;runCatching{if(mayReceiveImage(peer,offer,image))links[peer]?.session?.accept(offer.id) else links[peer]?.session?.reject(offer.id)}.onFailure{links[peer]?.close()}};return}
                if(FileRuntime.get(this@ClipboardSyncService).offered(peer,offer))return
                main.post{if(SyncRuntime.hasObserver())SyncRuntime.offer(peer,offer) else links[peer]?.session?.reject(offer.id)}
            }
            override fun rejected(offer:ShareWire.Offer){ClipboardImageTransfer.tryParse(offer.name)?.let{meta->actor.execute{if(connectionTokens[peer]!=token)return@execute;finishImagePeer(peer,meta.id,false);dropImagePeer(peer)}}}
            override fun progress(id: UUID,name: String,done: Long,total: Long,outgoing: Boolean){if(connectionTokens[peer]!=token)return;FileRuntime.get(this@ClipboardSyncService).progress(peer,id,done,total,outgoing);main.post{SyncRuntime.progress(name,done,total,outgoing)}}
            override fun file(offer: ShareWire.Offer,file: File,outgoing: Boolean){
                if(connectionTokens[peer]!=token)return
                val image=ClipboardImageTransfer.tryParse(offer.name)
                if(image!=null){actor.execute{if(connectionTokens[peer]!=token){if(!outgoing)runCatching{file.delete()};return@execute};runCatching{if(outgoing)finishImagePeer(peer,image.id,true) else receiveImage(peer,offer,file)}.onFailure{setStatus("剪贴板图片校验或保存失败")}};return}
                FileRuntime.get(this@ClipboardSyncService).received(peer,offer,file,outgoing);main.post{SyncRuntime.file(offer,file,outgoing)}
            }
            override fun fileFailed(message:String){if(connectionTokens[peer]==token)FileRuntime.get(this@ClipboardSyncService).failed(peer,message)}
            override fun notice(message: String){setStatus(message)}
            override fun closed(){if(!closing)actor.execute {
                val link=links[peer]
                if(link!=null&&connectionTokens[peer]==token&&link.session.isClosed){imageSending.remove(peer);FileRuntime.get(this@ClipboardSyncService).disconnected(peer,link.session);links.remove(peer,link);link.close();engine.disconnected(peer);setStatus(if(links.isEmpty())"等待设备自动重连" else "${links.size} 台设备已连接")}
            }}
        }
    }
    fun setDirectEndpoint(key:String,endpoint:DirectEndpoint?) {
        if(closing)return
        actor.execute {
            runCatching {
                if(!authorized(key)||credentials.get(key)==null)throw java.io.IOException("设备授权不存在")
                if(endpoint==null)credentials.clearDirect(key) else credentials.rememberDirect(key,endpoint)
                directFailures.remove(key);directRetryAt.remove(key)
                if(endpoint==null&&links[key]?.kind=="direct")links[key]?.close()
                refreshDirectClients();retrySoon();refreshUi()
            }.onFailure{setStatus("直连地址未保存")}
        }
    }

    private fun refreshDirectClients(){
        if(closing||paused||!prefs.enabled()||prefs.connectionsPaused()||!prefs.reconnect())return
        val now=System.currentTimeMillis();val cache=File(cacheDir,"sync-files")
        for(saved in credentials.peers()) {
            val endpoint=saved.directEndpoint?:continue;val key=saved.key
            if(!authorized(key)||now<directRetryAt.getOrDefault(key,0L))continue
            val existing=links[key]
            if(existing!=null&&(existing.kind=="direct"||existing.kind=="wifi-direct"))continue
            if(!directConnecting.add(key))continue
            try {
                directDialer.execute {
                    try {
                        val credential=credentials.get(key)?:return@execute
                        if(!authorized(key))return@execute
                        val connected=DirectSyncClient.connect(cache,endpoint,credential.token,peerMessages(key,true,"direct"))
                        credentials.rememberDirect(key,endpoint,connected.handshakeMs)
                        directFailures.remove(key);directRetryAt.remove(key)
                    } catch(_:Exception) {
                        val failures=(directFailures[key]?:0).plus(1).coerceAtMost(6);directFailures[key]=failures
                        directRetryAt[key]=System.currentTimeMillis()+minOf(30_000L,500L*(1L shl failures))
                    } finally {
                        directConnecting.remove(key)
                        if(!closing)actor.execute{refreshUi()}
                    }
                }
            } catch(_:java.util.concurrent.RejectedExecutionException) {directConnecting.remove(key)}
        }
    }

    private fun refreshDirectHost(){
        val allowed=!closing&&!paused&&prefs.enabled()&&!prefs.connectionsPaused()&&prefs.reconnect()&&credentials.keys().isNotEmpty()
        if(!allowed){directHost?.close();directHost=null;return}
        if(directHost!=null)return
        val host=DirectSyncHost(File(cacheDir,"sync-files"),{key->if(authorized(key))credentials.get(key)?.token else null},{key->peerMessages(key,true,"direct")},{message->if(!closing)actor.execute{directHost?.close();directHost=null;if(links.isEmpty())setStatus(message);actor.schedule({if(!closing)refreshDirectHost()},3,TimeUnit.SECONDS)}})
        directHost=host
        if(!host.start()){directHost=null;host.close()}
    }
    private fun refreshNetwork(){if(!closing)actor.execute{if(::engine.isInitialized){refreshHosts();refreshDirectHost();refreshDirectClients()}}}
    private fun refreshHosts(){
        if(closing||paused||!prefs.enabled()||prefs.connectionsPaused())return
        // Enumerate only the phone's Wi-Fi/hotspot interfaces; never probe address ranges or change routes.
        val addresses=runCatching{Collections.list(NetworkInterface.getNetworkInterfaces()).filter{it.isUp&&(it.name.startsWith("wlan")||it.name.startsWith("ap"))}
            .flatMap{Collections.list(it.inetAddresses)}.filter{it is Inet4Address&&it.isSiteLocalAddress}.mapNotNull{it.hostAddress}.toSet()}.getOrDefault(emptySet())
        for(ip in hosts.keys.toList())if(ip !in addresses){hosts.remove(ip)?.close()}
        for(ip in addresses)if(!hosts.containsKey(ip)){
            val host=LanSyncHost(File(cacheDir,"sync-files"),trust,object:LanSyncHost.Events {
                override fun pairingAllowed()=!paused&&prefs.enabled()&&!prefs.connectionsPaused()&&System.currentTimeMillis()<pairingUntil&&SyncRuntime.hasObserver()
                override fun reconnectAllowed()=!paused&&prefs.enabled()&&!prefs.connectionsPaused()&&(prefs.reconnect()||pairingAllowed())
                override fun verify(code: String,answer: Consumer<Boolean>){main.post {
                    if(!pairingAllowed()){answer.accept(false);return@post}
                    pairRequest?.accept(false);pairRequest=answer;SyncRuntime.verify(code,answer)
                }}
                override fun credential(peer: String,token: ByteArray){credentials.putVerified(peer,token)}
                override fun messages(peer: String)=peerMessages(peer)
                override fun connected(peer: String,session: ShareSession)=Unit
                override fun stopped(message: String){if(!closing)actor.execute{hosts.remove(ip)?.close();setStatus(message);main.postDelayed({refreshNetwork()},3000L)}}
            })
            hosts[ip]=host;host.listen(ip)
        }
        if(addresses.isEmpty()&&links.isEmpty())setStatus("等待蓝牙或局域网受信设备")
        else if(links.isEmpty())setStatus(if(System.currentTimeMillis()<pairingUntil)"允许添加设备，90 秒内有效" else "等待已授权设备自动连接")
    }
    fun peers(): List<ClipboardSync.PeerView> = if(::engine.isInitialized)engine.peerViews() else emptyList()
    fun peerEnabled(key: String,on: Boolean){if(!closing)actor.execute{runCatching{engine.peerEnabled(key,on);if(!on){dropImagePeer(key);links[key]?.close()}else trySendImage(key)}.onFailure{setStatus("设备共享开关未保存")};main.post{refreshUi()}}}
    fun session(peer: String)=links[peer]?.session
    private fun setStatus(value: String){status=value;main.post{if(!closing){FloatClipForeground.refresh(this);SyncRuntime.changed()}}}
    private fun historyChanged(){sendBroadcast(Intent(HISTORY_CHANGED).setPackage(packageName),"$packageName.permission.INTERNAL")}
    override fun dump(fd:java.io.FileDescriptor,writer:java.io.PrintWriter,args:Array<out String>?) {
        writer.println("FloatClip sync: enabled=${prefs.enabled()} connectedPeers=${links.size} pendingOutgoing=$pendingOutgoingCount")
        writer.println("File catalog: peers=${FileRuntime.get(this).connectedFilePeers()} local=${FileRuntime.get(this).snapshot().count{it.peer=="local"}} remote=${FileRuntime.get(this).snapshot().count{it.peer!="local"}}")
        writer.println("Text outbox: queued=${textQueue.size} healthy=$textOutboxHealthy")
        writer.println("ADB capture: enabled=${prefs.backgroundCapture()} connected=${backgroundCaptureConnected}")
        writer.println("ADB capture frames=${backgroundCapture?.receivedFrames?:0} lastFrameAt=${backgroundCapture?.lastFrameAt?:0}")
    }
    override fun onBind(intent: Intent?): IBinder?=null
    override fun onTaskRemoved(rootIntent: Intent?) {
        if(SyncKeepAliveScheduler.shouldRun(this))SyncKeepAliveScheduler.schedule(this)
        super.onTaskRemoved(rootIntent)
    }
    override fun onDestroy(){
        backgroundCapture?.close();backgroundCapture=null
        closing=true;paused=true;pairRequest?.accept(false);pairRequest=null
        if(directRuntime.isInitialized())direct.stop()
        trust.unregisterOnSharedPreferenceChangeListener(trustListener)
        clipboard.removePrimaryClipChangedListener(clipListener)
        if(registered){unregisterReceiver(hotspotReceiver);unregisterReceiver(bluetoothReceiver);runCatching{networkManager.unregisterNetworkCallback(networkCallback)}}
        bluetoothPairing?.close();bluetoothPairing=null
        directPairing?.close();directPairing=null
        runCatching{directPairSocket?.close()};directPairSocket=null
        bluetooth?.close();bluetooth=null
        directHost?.close();directHost=null
        directDialer.shutdownNow()
        for(host in hosts.values.toList())host.close();for(link in links.values)link.close();links.clear();actor.shutdownNow();SyncRuntime.detach(this)
        if(SyncKeepAliveScheduler.shouldRun(this))SyncKeepAliveScheduler.schedule(this)
        FloatClipForeground.leave(this)
        super.onDestroy()
    }
    companion object {
        const val HISTORY_CHANGED="com.floatclip.app.CLIPBOARD_CHANGED"
        const val PAIR="com.floatclip.app.sync.PAIR"
        const val PAUSE="com.floatclip.app.sync.PAUSE"
        const val RESUME="com.floatclip.app.sync.RESUME"
        private const val RETRY_SECONDS = 5L
        private const val IDLE_SECONDS = 60L
    }
}
