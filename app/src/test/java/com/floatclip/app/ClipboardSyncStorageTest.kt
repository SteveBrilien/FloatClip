package com.floatclip.app

import android.content.Context
import com.floatclip.app.clipboard.ClipStore
import com.floatclip.app.clipboard.ClipboardSources
import com.floatclip.app.model.ClipEntry
import com.floatclip.app.security.VaultCipher
import com.floatclip.app.sync.SyncPreferences
import com.floatclip.app.sync.SyncPolicy
import com.floatclip.app.sync.TrustedPeerStore
import com.floatclip.app.prefs.UpdatePreferences
import com.floatclip.share.ShareWire
import com.floatclip.share.ClipboardSync
import com.floatclip.share.DirectEndpoint
import com.floatclip.probe.FloatClipAccent
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.annotation.Config
import org.robolectric.annotation.ConscryptMode
import org.robolectric.annotation.GraphicsMode
import java.io.File
import java.util.UUID

@RunWith(RobolectricTestRunner::class)
@Config(sdk=[30])
@GraphicsMode(GraphicsMode.Mode.LEGACY)
@ConscryptMode(ConscryptMode.Mode.OFF)
class ClipboardSyncStorageTest {
    private val codec=object:VaultCipher{override fun encrypt(plain:ByteArray)=byteArrayOf(70,67)+plain;override fun decrypt(payload:ByteArray)=payload.copyOfRange(2,payload.size)}
    private fun context():Context=RuntimeEnvironment.getApplication().also{
        File(it.filesDir,"floatclip_vault.bin").delete()
        File(it.filesDir,"trusted_peers.v1.bin").delete()
        it.getSharedPreferences("floatclip_store",Context.MODE_PRIVATE).edit().clear().commit()
        it.getSharedPreferences("floatclip_sync",Context.MODE_PRIVATE).edit().clear().commit()
        it.getSharedPreferences("share-pairs",Context.MODE_PRIVATE).edit().clear().commit()
    }
    private val remote=ClipboardSync.Device(UUID.fromString("00000000-0000-0000-0000-000000000002"),"电脑","windows")
    @Test fun preferencesSurviveRestartAndPauseRetainsAuthorization(){
        val context=context();val prefs=SyncPreferences(context);assertFalse(prefs.enabled())
        context.getSharedPreferences("share-pairs",Context.MODE_PRIVATE).edit().putBoolean("peer-fixture",true).commit()
        prefs.save(enabled=true,sending=false,receiving=true,applying=false,reconnect=false)
        val restarted=SyncPreferences(context);assertTrue(restarted.enabled());assertFalse(restarted.sending());assertTrue(restarted.receiving());assertFalse(restarted.applying());assertFalse(restarted.reconnect())
        restarted.save(enabled=false);assertTrue(context.getSharedPreferences("share-pairs",Context.MODE_PRIVATE).getBoolean("peer-fixture",false))
        assertFalse(SyncPreferences(context).enabled())
    }
    @Test fun backgroundCaptureIsOptInAndRotatesQueuedSendConsent() {
        val context=context();val prefs=SyncPreferences(context)
        assertFalse(prefs.backgroundCapture());prefs.save(enabled=true)
        val before=prefs.policy()
        prefs.saveBackgroundCapture(true)
        assertTrue(SyncPreferences(context).backgroundCapture())
        assertNotEquals(before.sendGeneration,prefs.policy().sendGeneration)
        assertEquals(before.receiveGeneration,prefs.policy().receiveGeneration)
        val active=prefs.policy();prefs.saveBackgroundCapture(false);prefs.saveBackgroundCapture(true)
        assertFalse(SyncPolicy.mayShare(prefs.policy(),active.sendGeneration))
    }

    @Test fun verifiedTransportCredentialSurvivesRestartAndBindsDeviceIdentity(){
        val context=context();val token=ByteArray(32){(it+1).toByte()};val key=TrustedPeerStore.hash(token)
        val store=TrustedPeerStore(context,codec);store.putVerified(key,token)
        assertArrayEquals(token,TrustedPeerStore(context,codec).get(key)!!.token)
        store.rememberDevice(key,remote);val remembered=TrustedPeerStore(context,codec).get(key)!!
        assertEquals(remote.id,remembered.deviceId);assertEquals("电脑",remembered.name);assertEquals("windows",remembered.platform)
        store.rememberBluetooth(key,"aa:bb:cc:dd:ee:ff");assertEquals("AA:BB:CC:DD:EE:FF",TrustedPeerStore(context,codec).get(key)!!.bluetoothAddress)
        val endpoint=DirectEndpoint.parse("p2p|10.7.0.8|24582");store.rememberDirect(key,endpoint,12)
        val direct=TrustedPeerStore(context,codec).get(key)!!;assertEquals(endpoint.encode(),direct.directEndpoint!!.encode());assertEquals(12L,direct.directHandshakeMs)
        store.clearDirect(key);assertNull(TrustedPeerStore(context,codec).get(key)!!.directEndpoint)
        assertThrows(IllegalArgumentException::class.java){store.putVerified("a".repeat(64),token)}
        val changed=ClipboardSync.Device(UUID.randomUUID(),"另一台电脑","windows")
        assertThrows(java.io.IOException::class.java){store.rememberDevice(key,changed)}
        store.clear();assertNull(TrustedPeerStore(context,codec).get(key))
    }

    @Test fun repeatedDeliveryKeepsStableIdPinAndCategory(){
        val context=context();val store=ClipStore(context,codec);val first=ClipboardSync.Entry(UUID.randomUUID(),remote,1,100,"remote text")
        store.receiveShared(first);val row=store.entries().single();store.togglePinned(row.id);store.updateCategory(row.id,"工作")
        ClipStore(context,codec).receiveShared(first);assertEquals(1,store.entries().size);assertEquals(first.id.toString(),store.entries().single().key)
        val later=ClipboardSync.Entry(UUID.randomUUID(),remote,2,200,"remote text");store.receiveShared(later)
        val newest=store.entries().single();assertEquals(later.id.toString(),newest.key);assertTrue(newest.pinned);assertEquals("工作",newest.category);assertEquals(remote.id.toString(),newest.sourceDeviceId)
    }
    @Test fun newTransportLearnsTheExistingAuthenticatedDeviceName() {
        val context=context();val store=TrustedPeerStore(context,codec)
        val first=ByteArray(32){it.toByte()};val second=ByteArray(32){(it+40).toByte()}
        val a=TrustedPeerStore.hash(first);val b=TrustedPeerStore.hash(second)
        store.putVerified(a,first);store.putVerified(b,second)
        store.rememberDevice(a,remote)
        store.rememberDevice(b,ClipboardSync.Device(remote.id,"未知设备",remote.platform))
        assertEquals("电脑",store.get(b)!!.name)
        store.rememberDevice(a,ClipboardSync.Device(remote.id,"unknown",remote.platform))
        assertEquals("电脑",store.get(a)!!.name)
        assertArrayEquals(first,store.get(a)!!.token);assertArrayEquals(second,store.get(b)!!.token)
        assertThrows(java.io.IOException::class.java){store.rememberDevice(b,ClipboardSync.Device(UUID.randomUUID(),"电脑",remote.platform))}
    }
    @Test fun localAndRemoteEqualTextRemainSeparate(){
        val store=ClipStore(context(),codec);store.addText("same");store.receiveShared(ClipboardSync.Entry(UUID.randomUUID(),remote,1,100,"same"))
        assertEquals(2,store.entries().size);assertEquals(2,store.entries().map{it.sourceDeviceId}.distinct().size)
    }
    @Test fun repeatedRemoteCopyMovesToFrontButTransportRetryDoesNot() {
        val store=ClipStore(context(),codec)
        val first=ClipboardSync.Entry(UUID.randomUUID(),remote,1,100,"repeated")
        val second=ClipboardSync.Entry(UUID.randomUUID(),remote,2,200,"another")
        store.receiveShared(first);store.receiveShared(second)
        val repeated=store.entries().first { it.key==first.id.toString() }
        store.updateCategory(repeated.id,"工作");store.toggleLocked(repeated.id)
        val fixture=store.unifiedSnapshot();val rows=fixture.getJSONArray("entries")
        for(i in 0 until rows.length())rows.getJSONObject(i).put("createdAt",if(rows.getJSONObject(i).getString("id")==first.id.toString())1L else 2L)
        store.commitUnified(fixture.getString("revision"),rows)
        assertEquals("another",store.entries().first().text)
        val copiedAgain=ClipboardSync.Entry(UUID.randomUUID(),remote,3,300,"repeated")
        store.receiveShared(copiedAgain)
        val newest=store.entries().first()
        assertEquals("repeated",newest.text);assertEquals(2,store.entries().size)
        assertEquals("工作",newest.category);assertTrue(newest.locked)
        assertEquals(copiedAgain.id.toString(),newest.key)
        val beforeRetry=store.unifiedSnapshot().toString()
        store.receiveShared(copiedAgain)
        assertEquals(beforeRetry,store.unifiedSnapshot().toString())
    }
    @Test fun imageOutboxSurvivesRestartAndExplicitClear() {
        val context=context()
        File(context.filesDir,"clipboard_image_sync.v1.bin").delete()
        val storage=com.floatclip.app.sync.ClipboardImageSyncStorage(context,codec)
        val pending=com.floatclip.app.sync.ClipboardImageSyncStorage.Pending(
            UUID.randomUUID(),"a".repeat(32),"b".repeat(64),1920,1080,1000L,1100L,setOf("c".repeat(64)))
        storage.save(pending)
        assertEquals(pending,com.floatclip.app.sync.ClipboardImageSyncStorage(context,codec).load())
        storage.save(null)
        assertNull(com.floatclip.app.sync.ClipboardImageSyncStorage(context,codec).load())
    }

    private class PolicyFixture {
        var saved: ByteArray?=null
        val frames=mutableListOf<ShareWire.Frame>()
        val local=ClipboardSync.Device(UUID.fromString("00000000-0000-0000-0000-000000000001"),"手机","android")
        fun engine()=ClipboardSync(local,object:ClipboardSync.Storage{
            override fun load():ByteArray?=saved
            override fun save(bytes:ByteArray){saved=bytes.copyOf()}
        },object:ClipboardSync.Events{
            override fun send(peer:String,frame:ShareWire.Frame){frames.add(frame)}
            override fun history(entry:ClipboardSync.Entry)=Unit
            override fun apply(entry:ClipboardSync.Entry)=Unit
        })
        fun epoch(engine:ClipboardSync):ByteArray{frames.clear();engine.connected("a".repeat(64));return frames.last{it.type==ClipboardSync.HELLO}.data.copyOfRange(2,18)}
    }
    @Test fun policySurvivesInterruptedServiceAndCoalescedToggles(){
        val prefs=SyncPreferences(context());prefs.save(enabled=true);val fixture=PolicyFixture();val first=fixture.engine();SyncPolicy.apply(prefs,first);val original=fixture.epoch(first)
        val unchanged=prefs.policy();prefs.save(reconnect=false);assertEquals(unchanged.receiveGeneration,prefs.policy().receiveGeneration)
        val restart=fixture.engine();SyncPolicy.apply(prefs,restart);assertArrayEquals(original,fixture.epoch(restart))
        // The service never processed either preference event before its process was killed.
        prefs.save(enabled=false);prefs.save(enabled=true);assertNotEquals(prefs.policy().receiveGeneration,prefs.policy().appliedReceive)
        val resumed=fixture.engine();SyncPolicy.apply(prefs,resumed);assertFalse(original.contentEquals(fixture.epoch(resumed)));assertEquals(1,resumed.remembered())
        assertEquals(prefs.policy().receiveGeneration,prefs.policy().appliedReceive)
        val beforeFastToggle=fixture.epoch(resumed);prefs.save(receiving=false);prefs.save(receiving=true);SyncPolicy.apply(prefs,resumed);assertFalse(beforeFastToggle.contentEquals(fixture.epoch(resumed)))
    }
    @Test fun queuedCopiesKeepTheirCaptureConsentAfterSendingIsResumed(){
        val prefs=SyncPreferences(context());prefs.save(enabled=true);val fixture=PolicyFixture();val engine=fixture.engine();SyncPolicy.apply(prefs,engine)
        val previous=prefs.policy().sendGeneration;prefs.save(sending=false);val privateCapture=prefs.policy().sendGeneration.takeIf{prefs.sending()};prefs.save(sending=true);val current=SyncPolicy.apply(prefs,engine)
        assertFalse(SyncPolicy.mayShare(current,previous));assertFalse(SyncPolicy.mayShare(current,privateCapture));assertTrue(SyncPolicy.mayShare(current,current.sendGeneration))
        assertNull(engine.copied("private queued content",100,!SyncPolicy.mayShare(current,privateCapture)))
        assertFalse(fixture.saved!!.toString(Charsets.UTF_8).contains("private queued content"))
    }


    @Test fun trustedDeviceIsFirstClassClipboardScopeBeforeFirstClip() {
        val token=ByteArray(32){(it+7).toByte()}
        val id=UUID.fromString("44444444-5555-6666-7777-888888888888")
        val peer=TrustedPeerStore.Peer(TrustedPeerStore.hash(token),token,id,"ADMINISTRATOR","windows","8C:49:B6:23:30:34")
        val tabs=ClipboardSources.tabs(emptyList(),listOf(peer))
        assertEquals(listOf("全部","图片","本机","ADMINISTRATOR"),tabs.map{it.name})
        assertEquals(id.toString(),tabs.last().id)
    }

    @Test fun imageSharingAndImageScopeAreExplicitPreferences() {
        val ctx=context()
        val prefs=SyncPreferences(ctx)
        assertFalse(prefs.imageSharing())
        val before=prefs.policy()
        prefs.saveImageSharing(true)
        assertTrue(SyncPreferences(ctx).imageSharing())
        assertNotEquals(before.sendGeneration,prefs.policy().sendGeneration)
        val image=ClipEntry(10,"图片",kind="image",sourceDeviceId="remote",sourceDeviceName="电脑",sourcePlatform="windows")
        val text=ClipEntry(9,"文字",kind="text",sourceDeviceId="remote",sourceDeviceName="电脑",sourcePlatform="windows")
        assertTrue(com.floatclip.app.clipboard.ClipboardQuery.matches(image,"",ClipboardSources.IMAGE_SCOPE))
        assertFalse(com.floatclip.app.clipboard.ClipboardQuery.matches(text,"",ClipboardSources.IMAGE_SCOPE))
        prefs.saveImageSharing(false)
    }

    @Test fun syncKeepAliveIsIndependentFromAutomaticReconnect() {
        val context=context()
        val prefs=SyncPreferences(context)
        assertTrue(prefs.keepAlive())
        prefs.save(enabled=true,reconnect=false)
        assertTrue(prefs.enabled())
        assertFalse(prefs.reconnect())
        assertTrue(prefs.keepAlive())
        prefs.saveKeepAlive(false)
        assertFalse(SyncPreferences(context).keepAlive())
        assertTrue(SyncPreferences(context).enabled())
    }

    @Test fun tokyoNightDefaultBlueIsStable() {
        assertEquals(android.graphics.Color.rgb(122,162,247),FloatClipAccent.color("blue",true))
    }

    @Test fun publicUpdateHistorySurvivesRemovalOfChannelSelection() {
        val context = context()
        context.getSharedPreferences("floatclip_update", Context.MODE_PRIVATE).edit().clear()
            .putString("channel", "DEV").putString("last_PREVIEW", "preview").putString("last_DEV", "development")
            .putString("last_notified", "PREVIEW:0.7.9:43").commit()
        val prefs = UpdatePreferences(context)
        assertEquals("preview", prefs.lastCheck())
        assertEquals("0.7.9:43", prefs.lastNotified())
    }
}
