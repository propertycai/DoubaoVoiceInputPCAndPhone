package com.remoteinput

import android.app.*
import android.content.Intent
import android.os.Build
import android.os.Handler
import android.os.IBinder
import android.os.Looper
import android.os.PowerManager
import android.util.Log
import androidx.core.app.NotificationCompat
import okhttp3.*
import org.json.JSONArray
import org.json.JSONObject
import java.util.concurrent.TimeUnit

class WebSocketService : Service() {
    
    companion object {
        var instance: WebSocketService? = null
        var isConnected = false
        var pcList: List<PcInfo> = emptyList()
        
        const val SERVER_URL = "ws://8.140.215.141:8765"
        const val CHANNEL_ID = "remote_input_service"
        const val NOTIFICATION_ID = 100
        const val TAG = "WebSocketService"
        
        var onConnectionChanged: ((Boolean) -> Unit)? = null
        var onPcListChanged: ((List<PcInfo>) -> Unit)? = null
        var onWakeUp: (() -> Unit)? = null
    }
    
    private var webSocket: WebSocket? = null
    private var wakeLock: PowerManager.WakeLock? = null
    private val handler = Handler(Looper.getMainLooper())
    private var reconnectRunnable: Runnable? = null
    private var heartbeatRunnable: Runnable? = null
    private var clientId: String? = null
    
    private val client = OkHttpClient.Builder()
        .readTimeout(0, TimeUnit.MILLISECONDS)
        .writeTimeout(10, TimeUnit.SECONDS)
        .connectTimeout(10, TimeUnit.SECONDS)
        .pingInterval(15, TimeUnit.SECONDS)
        .retryOnConnectionFailure(true)
        .build()
    
    override fun onCreate() {
        super.onCreate()
        instance = this
        createNotificationChannel()
        acquireWakeLock()
        Log.d(TAG, "Service created")
    }
    
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val action = intent?.action
        Log.d(TAG, "onStartCommand: $action")
        
        when (action) {
            "CONNECT" -> {
                startForeground(NOTIFICATION_ID, createNotification("正在连接服务器..."))
                connect()
                startHeartbeat()
            }
            "DISCONNECT" -> {
                disconnect()
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
            }
            "SEND" -> {
                val text = intent.getStringExtra("text") ?: ""
                val targets = intent.getStringArrayListExtra("targets") ?: arrayListOf()
                if (text.isNotEmpty() && targets.isNotEmpty()) {
                    sendText(text, targets)
                }
            }
        }
        
        return START_STICKY
    }
    
    private fun startHeartbeat() {
        heartbeatRunnable?.let { handler.removeCallbacks(it) }
        
        heartbeatRunnable = object : Runnable {
            override fun run() {
                if (isConnected && webSocket != null) {
                    try {
                        webSocket?.send(JSONObject().apply {
                            put("type", "ping")
                        }.toString())
                    } catch (e: Exception) {
                        Log.e(TAG, "Send ping failed", e)
                    }
                }
                handler.postDelayed(this, 15000)
            }
        }
        
        handler.postDelayed(heartbeatRunnable!!, 15000)
    }
    
    private fun connect() {
        webSocket?.cancel()
        webSocket = null
        
        Log.d(TAG, "Connecting to $SERVER_URL")
        
        val request = Request.Builder()
            .url(SERVER_URL)
            .build()
        
        webSocket = client.newWebSocket(request, object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                Log.d(TAG, "WebSocket opened, registering as android")
                
                val success = webSocket.send(JSONObject().apply {
                    put("type", "register")
                    put("client", "android")
                    clientId?.let { put("clientId", it) }
                }.toString())
                
                if (!success) {
                    Log.e(TAG, "Failed to send register message")
                    handleDisconnect()
                    scheduleReconnect()
                }
            }
            
            override fun onMessage(webSocket: WebSocket, text: String) {
                Log.d(TAG, "Message received: $text")
                
                try {
                    val json = JSONObject(text)
                    when (json.optString("type")) {
                        "registered" -> {
                            isConnected = true
                            clientId = json.optString("clientId")
                            
                            // 解析 PC 列表
                            val pcsArray = json.optJSONArray("pcs")
                            if (pcsArray != null) {
                                parsePcList(pcsArray)
                            }
                            
                            updateNotification("已连接 (${pcList.size} 台电脑在线)")
                            handler.post { onConnectionChanged?.invoke(true) }
                        }
                        "pc_list" -> {
                            // 更新 PC 列表
                            val pcsArray = json.optJSONArray("pcs")
                            if (pcsArray != null) {
                                parsePcList(pcsArray)
                                updateNotification("已连接 (${pcList.size} 台电脑在线)")
                            }
                        }
                        "wake" -> {
                            wakeUpActivity()
                        }
                        "text_sent" -> {
                            val success = json.optInt("success", 0)
                            val total = json.optInt("total", 0)
                            Log.d(TAG, "Text sent: $success/$total")
                        }
                        "pong" -> {
                            // 收到心跳响应
                        }
                        "error" -> {
                            Log.e(TAG, "Server error: ${json.optString("message")}")
                        }
                    }
                } catch (e: Exception) {
                    Log.e(TAG, "Parse error", e)
                }
            }
            
            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                Log.e(TAG, "WebSocket failure: ${t.message}")
                if (isConnected) {
                    handleDisconnect()
                    scheduleReconnect()
                }
            }
            
            override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                Log.d(TAG, "WebSocket closing: $code $reason")
                webSocket.close(1000, null)
            }
            
            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                Log.d(TAG, "WebSocket closed: $code $reason")
                if (isConnected) {
                    handleDisconnect()
                    scheduleReconnect()
                }
            }
        })
    }
    
    private fun parsePcList(pcsArray: JSONArray) {
        val newList = mutableListOf<PcInfo>()
        for (i in 0 until pcsArray.length()) {
            val pcObj = pcsArray.getJSONObject(i)
            newList.add(PcInfo(
                id = pcObj.getString("id"),
                name = pcObj.getString("name"),
                ip = pcObj.optString("ip", ""),
                selected = false
            ))
        }
        pcList = newList
        handler.post { onPcListChanged?.invoke(pcList) }
    }
    
    private fun handleDisconnect() {
        isConnected = false
        pcList = emptyList()
        updateNotification("已断开，正在重连...")
        handler.post { 
            onConnectionChanged?.invoke(false)
            onPcListChanged?.invoke(emptyList())
        }
    }
    
    private fun scheduleReconnect() {
        reconnectRunnable?.let { handler.removeCallbacks(it) }
        
        reconnectRunnable = Runnable {
            Log.d(TAG, "Attempting reconnect...")
            connect()
        }
        handler.postDelayed(reconnectRunnable!!, 2000)
    }
    
    private fun disconnect() {
        reconnectRunnable?.let { handler.removeCallbacks(it) }
        heartbeatRunnable?.let { handler.removeCallbacks(it) }
        webSocket?.close(1000, "User disconnect")
        webSocket = null
        isConnected = false
        pcList = emptyList()
        handler.post { 
            onConnectionChanged?.invoke(false)
            onPcListChanged?.invoke(emptyList())
        }
    }
    
    private fun sendText(text: String, targets: List<String>) {
        if (isConnected && webSocket != null) {
            val json = JSONObject()
            json.put("type", "text")
            json.put("content", text)
            json.put("targets", JSONArray(targets))
            
            val sent = webSocket?.send(json.toString()) ?: false
            Log.d(TAG, "Send text result: $sent to ${targets.size} targets")
            
            if (!sent) {
                Log.e(TAG, "Failed to send text, reconnecting...")
                handleDisconnect()
                scheduleReconnect()
            }
        }
    }
    
    private fun wakeUpActivity() {
        Log.d(TAG, "Waking up activity")
        val intent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or 
                    Intent.FLAG_ACTIVITY_REORDER_TO_FRONT or
                    Intent.FLAG_ACTIVITY_RESET_TASK_IF_NEEDED
            putExtra("wake_up", true)
        }
        startActivity(intent)
        handler.post { onWakeUp?.invoke() }
    }
    
    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "远程输入服务",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "保持与服务器的连接"
                setShowBadge(false)
            }
            val manager = getSystemService(NotificationManager::class.java)
            manager.createNotificationChannel(channel)
        }
    }
    
    private fun createNotification(content: String): Notification {
        val pendingIntent = PendingIntent.getActivity(
            this, 0,
            Intent(this, MainActivity::class.java),
            PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT
        )
        
        return NotificationCompat.Builder(this, CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_dialog_info)
            .setContentTitle("远程输入")
            .setContentText(content)
            .setContentIntent(pendingIntent)
            .setOngoing(true)
            .setPriority(NotificationCompat.PRIORITY_LOW)
            .setCategory(NotificationCompat.CATEGORY_SERVICE)
            .build()
    }
    
    private fun updateNotification(content: String) {
        val manager = getSystemService(NotificationManager::class.java)
        manager.notify(NOTIFICATION_ID, createNotification(content))
    }
    
    private fun acquireWakeLock() {
        val powerManager = getSystemService(POWER_SERVICE) as PowerManager
        wakeLock = powerManager.newWakeLock(
            PowerManager.PARTIAL_WAKE_LOCK,
            "RemoteInput::WebSocketWakeLock"
        )
        wakeLock?.acquire(24 * 60 * 60 * 1000L)
    }
    
    override fun onDestroy() {
        Log.d(TAG, "Service destroyed")
        super.onDestroy()
        reconnectRunnable?.let { handler.removeCallbacks(it) }
        heartbeatRunnable?.let { handler.removeCallbacks(it) }
        wakeLock?.release()
        webSocket?.cancel()
        instance = null
    }
    
    override fun onTaskRemoved(rootIntent: Intent?) {
        Log.d(TAG, "Task removed, restarting service")
        super.onTaskRemoved(rootIntent)
        
        val restartIntent = Intent(applicationContext, WebSocketService::class.java).apply {
            action = "CONNECT"
        }
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            applicationContext.startForegroundService(restartIntent)
        } else {
            applicationContext.startService(restartIntent)
        }
    }
    
    override fun onBind(intent: Intent?): IBinder? = null
}
