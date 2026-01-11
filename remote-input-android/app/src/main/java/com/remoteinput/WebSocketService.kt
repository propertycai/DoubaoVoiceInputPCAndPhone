package com.remoteinput

import android.app.*
import android.content.Intent
import android.media.AudioAttributes
import android.media.RingtoneManager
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
        var serverAddress = ""
        
        const val CHANNEL_ID = "remote_input_service"
        const val WAKE_CHANNEL_ID = "remote_input_wake"
        const val NOTIFICATION_ID = 100
        const val WAKE_NOTIFICATION_ID = 101
        const val TAG = "WebSocketService"
        
        var onConnectionChanged: ((Boolean) -> Unit)? = null
        var onWakeUp: (() -> Unit)? = null
    }
    
    private var webSocket: WebSocket? = null
    private var wakeLock: PowerManager.WakeLock? = null
    private val handler = Handler(Looper.getMainLooper())
    private var reconnectRunnable: Runnable? = null
    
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
        createNotificationChannels()
        acquireWakeLock()
        Log.d(TAG, "Service created")
    }
    
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        val action = intent?.action
        Log.d(TAG, "onStartCommand: $action")
        
        when (action) {
            "CONNECT" -> {
                val newAddress = intent.getStringExtra("address") ?: ""
                if (newAddress.isNotEmpty()) {
                    serverAddress = newAddress
                    startForeground(NOTIFICATION_ID, createNotification("正在连接..."))
                    connect()
                }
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
    
    private fun connect() {
        webSocket?.cancel()
        webSocket = null
        
        val wsUrl = "ws://$serverAddress"
        Log.d(TAG, "Connecting to $wsUrl")
        
        val request = Request.Builder().url(wsUrl).build()
        
        webSocket = client.newWebSocket(request, object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                Log.d(TAG, "WebSocket opened")
                isConnected = true
                updateNotification("已连接到 $serverAddress")
                handler.post { onConnectionChanged?.invoke(true) }
            }
            
            override fun onMessage(webSocket: WebSocket, text: String) {
                Log.d(TAG, "Message received: $text")
                try {
                    val json = JSONObject(text)
                    when (json.optString("type")) {
                        "wake" -> {
                            wakeUpDevice()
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
        updateNotification("已断开，正在重连...")
        handler.post { onConnectionChanged?.invoke(false) }
    }
    
    private fun scheduleReconnect() {
        reconnectRunnable?.let { handler.removeCallbacks(it) }
        
        if (serverAddress.isNotEmpty()) {
            reconnectRunnable = Runnable {
                Log.d(TAG, "Attempting reconnect...")
                connect()
            }
            handler.postDelayed(reconnectRunnable!!, 3000)
        }
    }
    
    private fun disconnect() {
        reconnectRunnable?.let { handler.removeCallbacks(it) }
        webSocket?.close(1000, "User disconnect")
        webSocket = null
        isConnected = false
        serverAddress = ""
        handler.post { onConnectionChanged?.invoke(false) }
    }
    
    private fun sendText(text: String) {
        if (isConnected && webSocket != null) {
            val json = JSONObject()
            json.put("type", "text")
            json.put("content", text)
            webSocket?.send(json.toString())
        }
    }
    
    private fun wakeUpDevice() {
        Log.d(TAG, "Waking up device")
        
        // 1. 先唤醒屏幕
        val pm = getSystemService(POWER_SERVICE) as PowerManager
        val screenWakeLock = pm.newWakeLock(
            PowerManager.FULL_WAKE_LOCK or 
            PowerManager.ACQUIRE_CAUSES_WAKEUP or 
            PowerManager.ON_AFTER_RELEASE,
            "RemoteInput::ScreenWakeLock"
        )
        screenWakeLock.acquire(5000)
        
        // 2. 创建全屏 Intent
        val fullScreenIntent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or
                    Intent.FLAG_ACTIVITY_CLEAR_TOP or
                    Intent.FLAG_ACTIVITY_SINGLE_TOP
            putExtra("wake_up", true)
        }
        
        val fullScreenPendingIntent = PendingIntent.getActivity(
            this, 0, fullScreenIntent,
            PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE
        )
        
        // 3. 发送高优先级通知（类似来电）
        val notification = NotificationCompat.Builder(this, WAKE_CHANNEL_ID)
            .setSmallIcon(android.R.drawable.ic_dialog_info)
            .setContentTitle("电脑请求输入")
            .setContentText("点击打开输入界面")
            .setPriority(NotificationCompat.PRIORITY_MAX)
            .setCategory(NotificationCompat.CATEGORY_CALL)
            .setFullScreenIntent(fullScreenPendingIntent, true)
            .setAutoCancel(true)
            .setOngoing(false)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .build()
        
        val nm = getSystemService(NotificationManager::class.java)
        nm.notify(WAKE_NOTIFICATION_ID, notification)
        
        // 4. 同时尝试直接启动 Activity
        try {
            startActivity(fullScreenIntent)
        } catch (e: Exception) {
            Log.e(TAG, "Failed to start activity directly", e)
        }
        
        // 5. 通知回调
        handler.post { onWakeUp?.invoke() }
        
        // 6. 3秒后取消通知
        handler.postDelayed({
            nm.cancel(WAKE_NOTIFICATION_ID)
        }, 3000)
    }
    
    private fun createNotificationChannels() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            // 常规服务通知渠道
            val serviceChannel = NotificationChannel(
                CHANNEL_ID,
                "远程输入服务",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                description = "保持与电脑的连接"
                setShowBadge(false)
            }
            
            // 唤醒通知渠道（高优先级）
            val wakeChannel = NotificationChannel(
                WAKE_CHANNEL_ID,
                "输入请求",
                NotificationManager.IMPORTANCE_HIGH
            ).apply {
                description = "电脑请求输入时的提醒"
                setShowBadge(true)
                enableVibration(true)
                vibrationPattern = longArrayOf(0, 300, 200, 300)
                lockscreenVisibility = Notification.VISIBILITY_PUBLIC
                setSound(
                    RingtoneManager.getDefaultUri(RingtoneManager.TYPE_NOTIFICATION),
                    AudioAttributes.Builder()
                        .setUsage(AudioAttributes.USAGE_NOTIFICATION_RINGTONE)
                        .setContentType(AudioAttributes.CONTENT_TYPE_SONIFICATION)
                        .build()
                )
            }
            
            val manager = getSystemService(NotificationManager::class.java)
            manager.createNotificationChannel(serviceChannel)
            manager.createNotificationChannel(wakeChannel)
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
        wakeLock?.release()
        webSocket?.cancel()
        instance = null
    }
    
    override fun onTaskRemoved(rootIntent: Intent?) {
        Log.d(TAG, "Task removed")
        super.onTaskRemoved(rootIntent)
    }
    
    override fun onBind(intent: Intent?): IBinder? = null
}
