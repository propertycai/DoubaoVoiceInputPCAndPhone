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
import org.json.JSONObject
import java.util.concurrent.TimeUnit

class WebSocketService : Service() {
    
    companion object {
        var instance: WebSocketService? = null
        var isConnected = false
        var isPcOnline = false
        
        const val SERVER_URL = "ws://8.140.215.141:8765"
        const val CHANNEL_ID = "remote_input_service"
        const val NOTIFICATION_ID = 100
        const val TAG = "WebSocketService"
        
        var onConnectionChanged: ((Boolean) -> Unit)? = null
        var onPcStatusChanged: ((Boolean) -> Unit)? = null
        var onWakeUp: (() -> Unit)? = null
    }
    
    private var webSocket: WebSocket? = null
    private var wakeLock: PowerManager.WakeLock? = null
    private val handler = Handler(Looper.getMainLooper())
    private var reconnectRunnable: Runnable? = null
    private var heartbeatRunnable: Runnable? = null
    private var lastMessageTime = 0L
    
    private val client = OkHttpClient.Builder()
        .readTimeout(0, TimeUnit.MILLISECONDS)
        .writeTimeout(10, TimeUnit.SECONDS)
        .connectTimeout(10, TimeUnit.SECONDS)
        .pingInterval(15, TimeUnit.SECONDS) // 自动发送 ping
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
                startHeartbeatCheck()
            }
            "DISCONNECT" -> {
                disconnect()
                stopForeground(STOP_FOREGROUND_REMOVE)
                stopSelf()
            }
            "SEND" -> {
                val text = intent.getStringExtra("text") ?: ""
                if (text.isNotEmpty()) {
                    sendText(text)
                }
            }
        }
        
        return START_STICKY
    }
    
    private fun startHeartbeatCheck() {
        heartbeatRunnable?.let { handler.removeCallbacks(it) }
        
        heartbeatRunnable = object : Runnable {
            override fun run() {
                val now = System.currentTimeMillis()
                // 如果超过40秒没收到任何消息，认为连接断开
                if (isConnected && now - lastMessageTime > 40000) {
                    Log.w(TAG, "心跳超时，重新连接")
                    handleDisconnect()
                    scheduleReconnect()
                }
                
                // 每10秒检查一次
                handler.postDelayed(this, 10000)
            }
        }
        
        handler.postDelayed(heartbeatRunnable!!, 10000)
    }
    
    private fun connect() {
        webSocket?.cancel()
        webSocket = null
        
        Log.d(TAG, "Connecting to $SERVER_URL")
        
        val request = Request.Builder()
            .url(SERVER_URL)
            .build()
        
        lastMessageTime = System.currentTimeMillis()
        
        webSocket = client.newWebSocket(request, object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                Log.d(TAG, "WebSocket opened, registering as android")
                lastMessageTime = System.currentTimeMillis()
                
                // 注册为 Android 客户端
                val success = webSocket.send(JSONObject().apply {
                    put("type", "register")
                    put("client", "android")
                }.toString())
                
                if (!success) {
                    Log.e(TAG, "Failed to send register message")
                    handleDisconnect()
                    scheduleReconnect()
                }
            }
            
            override fun onMessage(webSocket: WebSocket, text: String) {
                Log.d(TAG, "Message received: $text")
                lastMessageTime = System.currentTimeMillis()
                
                try {
                    val json = JSONObject(text)
                    when (json.optString("type")) {
                        "registered" -> {
                            isConnected = true
                            isPcOnline = json.optBoolean("pc_online", false)
                            updateNotification(if (isPcOnline) "已连接 (电脑在线)" else "已连接 (电脑离线)")
                            handler.post { 
                                onConnectionChanged?.invoke(true)
                                onPcStatusChanged?.invoke(isPcOnline)
                            }
                        }
                        "pc_status" -> {
                            isPcOnline = json.optBoolean("online", false)
                            updateNotification(if (isPcOnline) "已连接 (电脑在线)" else "已连接 (电脑离线)")
                            handler.post { onPcStatusChanged?.invoke(isPcOnline) }
                        }
                        "wake" -> {
                            wakeUpActivity()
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
                handleDisconnect()
                scheduleReconnect()
            }
            
            override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                Log.d(TAG, "WebSocket closing: $code $reason")
                webSocket.close(1000, null)
            }
            
            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                Log.d(TAG, "WebSocket closed: $code $reason")
                handleDisconnect()
                scheduleReconnect()
            }
        })
    }
    
    private fun handleDisconnect() {
        isConnected = false
        isPcOnline = false
        updateNotification("已断开，正在重连...")
        handler.post { 
            onConnectionChanged?.invoke(false)
            onPcStatusChanged?.invoke(false)
        }
    }
    
    private fun scheduleReconnect() {
        reconnectRunnable?.let { handler.removeCallbacks(it) }
        
        reconnectRunnable = Runnable {
            Log.d(TAG, "Attempting reconnect...")
            connect()
        }
        handler.postDelayed(reconnectRunnable!!, 2000) // 2秒后重连
    }
    
    private fun disconnect() {
        reconnectRunnable?.let { handler.removeCallbacks(it) }
        heartbeatRunnable?.let { handler.removeCallbacks(it) }
        webSocket?.close(1000, "User disconnect")
        webSocket = null
        isConnected = false
        isPcOnline = false
        handler.post { 
            onConnectionChanged?.invoke(false)
            onPcStatusChanged?.invoke(false)
        }
    }
    
    private fun sendText(text: String) {
        if (isConnected && webSocket != null) {
            val json = JSONObject()
            json.put("type", "text")
            json.put("content", text)
            val sent = webSocket?.send(json.toString()) ?: false
            Log.d(TAG, "Send text result: $sent")
            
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
        
        // 任务被移除时重启服务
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
