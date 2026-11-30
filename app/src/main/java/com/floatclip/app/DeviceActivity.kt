package com.floatclip.app

import com.floatclip.app.clipboard.ClipStore
import com.floatclip.probe.ShareActivity
import java.util.UUID
import org.json.JSONObject
import com.floatclip.app.sync.SyncRuntime
import com.floatclip.app.sync.SyncPreferences
import com.floatclip.app.sync.ClipboardSyncService
import com.floatclip.app.sync.TrustedPeerStore
import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import com.floatclip.app.ui.FloatDialog
import com.floatclip.share.ShareWire
import java.io.File
import java.util.function.Consumer

/** The device route writes into the same native vault as the clipboard and floating panel. */
class DeviceActivity : ShareActivity(),SyncRuntime.Observer {
    private var syncDialog: android.app.Dialog?=null
    private var pairAfterBluetoothPermission=false
    private val bluetoothPermissionRequest=7312
    // This activity always belongs to the managed clipboard-sync architecture.
    // The master switch controls the service; it must never make this screen fall back
    // to the legacy foreground-only ShareActivity connection lifecycle.
    override fun managedConnections()=true
    override fun hostTheme()=com.floatclip.app.prefs.OverlayPreferences(this).themeMode().name.lowercase()
    override fun managedDeviceRows(): List<Pair<String,String>> {
        val trusted=getSharedPreferences("share-pairs",MODE_PRIVATE).all.filter { it.key.startsWith("peer-") && it.value==true }.keys.map { it.removePrefix("peer-") }
        val remembered=runCatching { TrustedPeerStore(this).peers().associateBy { it.key } }.getOrDefault(emptyMap())
        val service=SyncRuntime.current()
        val peers=service?.peers().orEmpty().associateBy { it.key }
        fun useful(name:String?)=name?.trim()?.takeIf { it.isNotEmpty() && !it.equals("unknown device",true) && !it.equals("unknown",true) && it!="未知设备" && it!="已授权设备" }
        return trusted.groupBy { key -> remembered[key]?.deviceId?.toString() ?: peers[key]?.device?.id?.toString() ?: key }.values.map { keys ->
            val name=keys.firstNotNullOfOrNull { useful(remembered[it]?.name) }
                ?: keys.firstNotNullOfOrNull { useful(peers[it]?.device?.name) } ?: "已授权设备"
            val state=when {
                !SyncPreferences(this).enabled() -> "共享已关闭"
                SyncPreferences(this).connectionsPaused() -> "共享连接已暂停"
                keys.any { service?.session(it)!=null } -> "已连接"
                else -> "已授权，等待连接"
            }
            name to state
        }
    }
    override fun beginManagedDirectPairing(address:String): Boolean {
        if(!SyncPreferences(this).enabled()){android.widget.Toast.makeText(this,"请先开启剪贴板共享",android.widget.Toast.LENGTH_SHORT).show();return true}
        return runCatching{SyncRuntime.pairDirect(this,address);true}.getOrElse{android.widget.Toast.makeText(this,it.message?:"无法开始 P2P 配对",android.widget.Toast.LENGTH_SHORT).show();true}
    }
    override fun beginManagedPairing(): Boolean {
        if(!SyncPreferences(this).enabled()) {
            managedState(null,"共享已关闭，请先在剪贴板设置中开启",false)
            android.widget.Toast.makeText(this,"请先开启剪贴板共享",android.widget.Toast.LENGTH_SHORT).show()
            return true
        }
        if(Build.VERSION.SDK_INT>=Build.VERSION_CODES.S && checkSelfPermission(Manifest.permission.BLUETOOTH_CONNECT)!=PackageManager.PERMISSION_GRANTED){
            pairAfterBluetoothPermission=true
            requestPermissions(arrayOf(Manifest.permission.BLUETOOTH_CONNECT),bluetoothPermissionRequest)
            return true
        }
        SyncRuntime.pair(this);return true
    }
    override fun stopManagedPairing(): Boolean {SyncRuntime.current()?.closePairing();return true}
    override fun pauseManagedConnections(): Boolean {
        val prefs=SyncPreferences(this)
        if(!prefs.enabled())return true
        prefs.saveConnectionsPaused(true)
        val service=SyncRuntime.current()
        if(service!=null)service.pauseConnections() else SyncRuntime.refresh(this)
        return true
    }
    override fun clearManagedTrust(): Boolean {
        val cleared=getSharedPreferences("share-pairs",MODE_PRIVATE).edit().clear().commit()
        if(cleared)runCatching{TrustedPeerStore(this).clear()}.onSuccess{SyncRuntime.current()?.refreshUi()}.onFailure{
            android.widget.Toast.makeText(this,"设备授权已撤销，但加密凭据清理未完成",android.widget.Toast.LENGTH_LONG).show()
        }
        else android.widget.Toast.makeText(this,"设备授权未移除，请检查本机存储",android.widget.Toast.LENGTH_SHORT).show()
        // Returning true means the managed sync layer handled the request. A storage failure
        // must never fall back to disconnect(), because that would also disable the master switch.
        return true
    }
    override fun onRequestPermissionsResult(requestCode:Int,permissions:Array<out String>,grantResults:IntArray){
        super.onRequestPermissionsResult(requestCode,permissions,grantResults)
        if(requestCode!=bluetoothPermissionRequest)return
        val resume=pairAfterBluetoothPermission;pairAfterBluetoothPermission=false
        if(grantResults.firstOrNull()==PackageManager.PERMISSION_GRANTED){
            SyncRuntime.refresh(this)
            if(resume)window.decorView.post{runCatching{SyncRuntime.pair(this)}.onFailure{android.widget.Toast.makeText(this,it.message?:"无法打开配对窗口",android.widget.Toast.LENGTH_SHORT).show()}}
        }else android.widget.Toast.makeText(this,"蓝牙短连接需要“附近设备”权限；仍可使用局域网配对",android.widget.Toast.LENGTH_LONG).show()
    }
    override fun onResume(){
        super.onResume()
        SyncRuntime.setForeground(this)
        SyncRuntime.setObserver(this)
        val enabled=SyncPreferences(this).enabled()
        if(!enabled)managedState(null,"共享已关闭，请在剪贴板设置中开启",false)
        SyncRuntime.refresh(this)
    }
    override fun onPause(){SyncRuntime.clearForeground(this);SyncRuntime.clearObserver(this);syncDialog?.dismiss();syncDialog=null;super.onPause()}
    override fun changed(service: ClipboardSyncService){managedState(service.firstSession(),service.status,service.pairingOpen())}
    override fun verify(code: String,answer: Consumer<Boolean>) {
        syncDialog?.dismiss()
        syncDialog=FloatDialog.show(
            this,
            "允许此设备共享剪贴板？",
            "核对两端识别码：\n\n$code\n\n确认后记住授权，后续可自动重连。共享与接收写入可在设置中关闭。",
            negative="拒绝",
            positive="相同，允许",
            onPositive={ answer.accept(true); true },
            onNegative={ answer.accept(false) },
            onCancel={ answer.accept(false) },
        ).dialog
    }
    override fun offer(peer: String,offer: ShareWire.Offer){managedOffer(offer,SyncRuntime.current()?.session(peer))}
    override fun progress(name: String,done: Long,total: Long,outgoing: Boolean){managedProgress(name,done,total,outgoing)}
    override fun file(offer: ShareWire.Offer,file: File,outgoing: Boolean){managedFile(offer,file,outgoing)}
    override fun copyText(value: String) {
        com.floatclip.app.clipboard.ClipboardWrites.write(this,getSystemService(android.content.ClipboardManager::class.java),value)
    }
    override fun openWebDevices(): Boolean {
        startActivity(android.content.Intent(this,NodeActivity::class.java));return true
    }
    override fun sharedText(id: UUID,value: String,outgoing: Boolean,peer: String) {
        val store=ClipStore(this)
        runCatching {
            if(outgoing) store.addText(value)
            else if(peer.isNotEmpty()) {
                val snapshot=store.unifiedSnapshot();val entries=snapshot.getJSONArray("entries")
                if((0 until entries.length()).none { entries.getJSONObject(it).getString("id")==id.toString() }) {
                    val now=System.currentTimeMillis()
                    if(entries.length()>=500) {
                        val removable=(0 until entries.length()).filter {
                            val row=entries.getJSONObject(it)
                            !row.getBoolean("pinned") && !row.optBoolean("locked",false)
                        }.minByOrNull { entries.getJSONObject(it).getLong("createdAt") }
                        check(removable!=null) { "置顶或保护记录已满" };entries.remove(removable)
                    }
                    entries.put(JSONObject().put("id",id.toString()).put("text",value).put("pinned",false).put("category","未分类")
                        .put("locked",false).put("createdAt",now).put("updatedAt",now).put("source",JSONObject().put("id","lan-"+peer).put("name","电脑 "+peer.takeLast(4)).put("platform","windows")))
                    store.commitUnified(snapshot.getString("revision"),entries)
                }
            }
        }.onFailure { android.widget.Toast.makeText(this,"文字已接收，但保存到历史未完成",android.widget.Toast.LENGTH_LONG).show() }
    }
}
