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
import java.util.concurrent.atomic.AtomicBoolean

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
    private var connectionTimeoutRunnable: Runnable? = null
    private var registrationTimeoutRunnable: Runnable? = null
    private val isWebSocketOpen = AtomicBoolean(false)
    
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
        Log.d(TAG, "[Service] 创建")
    }
    
    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        when (intent?.action) {
            "CONNECT" -> {
                Log.d(TAG, "[Service] 收到连接指令")
                startForeground(NOTIFICATION_ID, createNotification("正在连接..."))
                connect()
                // 心跳会在注册成功后自动启动，这里不需要调用
            }
            "DISCONNECT" -> {
                Log.d(TAG, "[Service] 收到断开指令")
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
    
    private fun clearAllTimers() {
        reconnectRunnable?.let { handler.removeCallbacks(it) }
        heartbeatRunnable?.let { handler.removeCallbacks(it) }
        connectionTimeoutRunnable?.let { handler.removeCallbacks(it) }
        registrationTimeoutRunnable?.let { handler.removeCallbacks(it) }
        reconnectRunnable = null
        heartbeatRunnable = null
        connectionTimeoutRunnable = null
        registrationTimeoutRunnable = null
    }
    
    private fun updateStatus(connected: Boolean, pcOnline: Boolean) {
        isConnected = connected
        isPcOnline = pcOnline
        
        Log.d(TAG, "[状态] 服务器=$connected, PC=$pcOnline")
        
        val status = when {
            !connected -> "已断开，重连中..."
            pcOnline -> "已连接 (PC在线)"
            else -> "已连接 (PC离线)"
        }
        updateNotification(status)
        
        handler.post {
            onConnectionChanged?.invoke(connected)
            onPcStatusChanged?.invoke(pcOnline)
        }
    }
    
    private fun startHeartbeat() {
        heartbeatRunnable?.let { handler.removeCallbacks(it) }
        
        heartbeatRunnable = object : Runnable {
            override fun run() {
                // 检查连接状态
                if (!isConnected || !isWebSocketOpen.get()) {
                    Log.w(TAG, "[心跳] 连接异常，触发重连")
                    updateStatus(false, false)
                    // 停止心跳，让重连逻辑接管
                    heartbeatRunnable?.let { handler.removeCallbacks(it) }
                    heartbeatRunnable = null
                    scheduleReconnect()
                    return
                }
                handler.postDelayed(this, 20000)
            }
        }
        
        handler.postDelayed(heartbeatRunnable!!, 20000)
    }
    
    private fun connect() {
        // 关闭旧连接
        if (webSocket != null) {
            Log.d(TAG, "[连接] 关闭旧连接")
            try {
                webSocket?.cancel()
            } catch (e: Exception) {
                Log.e(TAG, "[连接] 关闭旧连接失败", e)
            }
            webSocket = null
        }
        
        isWebSocketOpen.set(false)
        clearAllTimers()
        
        Log.d(TAG, "[连接] 开始连接: $SERVER_URL")
        updateStatus(false, false)
        
        val request = Request.Builder().url(SERVER_URL).build()
        
        // 设置连接超时
        connectionTimeoutRunnable = Runnable {
            Log.e(TAG, "[连接] 超时 (10秒)")
            clearAllTimers()  // ✅ 清理所有定时器
            try {
                webSocket?.cancel()
            } catch (e: Exception) {}
            webSocket = null
            isWebSocketOpen.set(false)
            scheduleReconnect()
        }
        handler.postDelayed(connectionTimeoutRunnable!!, 10000)
        
        webSocket = client.newWebSocket(request, object : WebSocketListener() {
            override fun onOpen(webSocket: WebSocket, response: Response) {
                Log.d(TAG, "[WebSocket] 已打开")
                isWebSocketOpen.set(true)
                
                // 取消连接超时
                connectionTimeoutRunnable?.let { handler.removeCallbacks(it) }
                connectionTimeoutRunnable = null
                
                // 发送注册消息
                val registerMsg = JSONObject().apply {
                    put("type", "register")
                    put("client", "android")
                }.toString()
                
                val success = webSocket.send(registerMsg)
                Log.d(TAG, "[WebSocket] 发送注册: $success")
                
                if (!success) {
                    Log.e(TAG, "[WebSocket] 注册发送失败")
                    isWebSocketOpen.set(false)
                    clearAllTimers()
                    try {
                        webSocket.cancel()
                    } catch (e: Exception) {}
                    scheduleReconnect()
                } else {
                    Log.d(TAG, "[WebSocket] 注册消息已发送，等待服务器确认")
                    
                    // 设置注册超时（5秒）
                    registrationTimeoutRunnable = Runnable {
                        Log.e(TAG, "[WebSocket] 注册超时，未收到服务器确认")
                        isWebSocketOpen.set(false)
                        clearAllTimers()
                        try {
                            webSocket.cancel()
                        } catch (e: Exception) {}
                        scheduleReconnect()
                    }
                    handler.postDelayed(registrationTimeoutRunnable!!, 5000)
                }
            }
            
            override fun onMessage(webSocket: WebSocket, text: String) {
                Log.d(TAG, "[WebSocket] 收到消息: ${text.take(100)}")
                
                try {
                    val json = JSONObject(text)
                    when (json.optString("type")) {
                        "registered" -> {
                            val pcOnline = json.optBoolean("pc_online", false)
                            Log.d(TAG, "[WebSocket] 注册成功, PC=$pcOnline")
                            
                            // 清除注册超时
                            registrationTimeoutRunnable?.let { handler.removeCallbacks(it) }
                            registrationTimeoutRunnable = null
                            
                            updateStatus(true, pcOnline)
                            // 注册成功后启动心跳
                            startHeartbeat()
                        }
                        "pc_status" -> {
                            val online = json.optBoolean("online", false)
                            Log.d(TAG, "[WebSocket] PC状态变化: $online")
                            updateStatus(isConnected, online)
                        }
                        "wake" -> {
                            Log.d(TAG, "[WebSocket] 收到唤醒信号")
                            wakeUpActivity()
                        }
                        "error" -> {
                            val msg = json.optString("message", "")
                            Log.e(TAG, "[WebSocket] 服务器错误: $msg")
                        }
                    }
                } catch (e: Exception) {
                    Log.e(TAG, "[WebSocket] 解析消息失败", e)
                }
            }
            
            override fun onFailure(webSocket: WebSocket, t: Throwable, response: Response?) {
                Log.e(TAG, "[WebSocket] 连接失败: ${t.message}")
                isWebSocketOpen.set(false)
                clearAllTimers()  // ✅ 清理所有定时器
                updateStatus(false, false)
                scheduleReconnect()
            }
            
            override fun onClosing(webSocket: WebSocket, code: Int, reason: String) {
                Log.d(TAG, "[WebSocket] 正在关闭: $code $reason")
                webSocket.close(1000, null)
            }
            
            override fun onClosed(webSocket: WebSocket, code: Int, reason: String) {
                Log.d(TAG, "[WebSocket] 已关闭: $code $reason")
                isWebSocketOpen.set(false)
                clearAllTimers()  // ✅ 清理所有定时器
                updateStatus(false, false)
                scheduleReconnect()
            }
        })
    }
    
    private fun scheduleReconnect() {
        if (reconnectRunnable != null) {
            Log.d(TAG, "[重连] 已有重连任务，跳过")
            return
        }
        
        Log.d(TAG, "[重连] 2秒后重连")
        reconnectRunnable = Runnable {
            reconnectRunnable = null
            connect()
        }
        handler.postDelayed(reconnectRunnable!!, 2000)
    }
    
    private fun disconnect() {
        Log.d(TAG, "[断开] 主动断开连接")
        clearAllTimers()
        
        try {
            webSocket?.close(1000, "User disconnect")
        } catch (e: Exception) {
            Log.e(TAG, "[断开] 关闭失败", e)
        }
        
        webSocket = null
        isWebSocketOpen.set(false)
        updateStatus(false, false)
    }
    
    private fun sendText(text: String) {
        if (!isConnected || !isWebSocketOpen.get()) {
            Log.w(TAG, "[发送] 未连接，无法发送")
            return
        }
        
        val ws = webSocket
        if (ws == null) {
            Log.w(TAG, "[发送] WebSocket为空")
            return
        }
        
        val json = JSONObject()
        json.put("type", "text")
        json.put("content", text)
        
        val sent = ws.send(json.toString())
        Log.d(TAG, "[发送] 发送文字: $sent, 长度=${text.length}")
        
        if (!sent) {
            Log.e(TAG, "[发送] 发送失败，触发重连")
            isWebSocketOpen.set(false)
            clearAllTimers()  // ✅ 清理所有定时器
            updateStatus(false, false)
            try {
                ws.cancel()
            } catch (e: Exception) {}
            scheduleReconnect()
        }
    }
    
    private fun wakeUpActivity() {
        Log.d(TAG, "[唤醒] 启动Activity")
        val intent = Intent(this, MainActivity::class.java).apply {
            flags = Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_REORDER_TO_FRONT
            putExtra("wake_up", true)
        }
        startActivity(intent)
        handler.post { onWakeUp?.invoke() }
    }
    
    private fun createNotificationChannel() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            val channel = NotificationChannel(
                CHANNEL_ID,
                "远程输入",
                NotificationManager.IMPORTANCE_LOW
            ).apply {
                setShowBadge(false)
            }
            getSystemService(NotificationManager::class.java).createNotificationChannel(channel)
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
        getSystemService(NotificationManager::class.java).notify(NOTIFICATION_ID, createNotification(content))
    }
    
    private fun acquireWakeLock() {
        val powerManager = getSystemService(POWER_SERVICE) as PowerManager
        wakeLock = powerManager.newWakeLock(
            PowerManager.PARTIAL_WAKE_LOCK,
            "RemoteInput::WakeLock"
        )
        wakeLock?.acquire(24 * 60 * 60 * 1000L)
    }
    
    override fun onDestroy() {
        Log.d(TAG, "[Service] 销毁")
        super.onDestroy()
        clearAllTimers()
        wakeLock?.release()
        
        try {
            webSocket?.cancel()
        } catch (e: Exception) {}
        
        webSocket = null
        isWebSocketOpen.set(false)
        instance = null
    }
    
    override fun onTaskRemoved(rootIntent: Intent?) {
        super.onTaskRemoved(rootIntent)
        Log.d(TAG, "[Service] 任务移除，重启服务")
        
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
