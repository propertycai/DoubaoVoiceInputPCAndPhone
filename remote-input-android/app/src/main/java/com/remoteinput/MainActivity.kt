package com.remoteinput

import android.Manifest
import android.app.KeyguardManager
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import android.view.WindowManager
import android.widget.*
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat

class MainActivity : AppCompatActivity() {
    
    private lateinit var etServerAddress: EditText
    private lateinit var etInput: EditText
    private lateinit var btnConnect: Button
    private lateinit var btnSend: Button
    private lateinit var tvStatus: TextView
    
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        
        // 在锁屏上显示
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O_MR1) {
            setShowWhenLocked(true)
            setTurnScreenOn(true)
            val keyguardManager = getSystemService(Context.KEYGUARD_SERVICE) as KeyguardManager
            keyguardManager.requestDismissKeyguard(this, null)
        } else {
            window.addFlags(
                WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED or
                WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON or
                WindowManager.LayoutParams.FLAG_DISMISS_KEYGUARD
            )
        }
        
        setContentView(R.layout.activity_main)
        
        initViews()
        setupListeners()
        requestPermissions()
        
        // 恢复上次的服务器地址
        val prefs = getSharedPreferences("remote_input", MODE_PRIVATE)
        etServerAddress.setText(prefs.getString("server_address", ""))
        
        // 设置连接状态回调
        WebSocketService.onConnectionChanged = { connected ->
            runOnUiThread {
                updateConnectionUI(connected)
            }
        }
        
        WebSocketService.onWakeUp = {
            runOnUiThread {
                prepareForInput()
            }
        }
        
        // 更新当前连接状态
        updateConnectionUI(WebSocketService.isConnected)
        
        // 检查是否是被唤醒的
        handleWakeUp(intent)
    }
    
    override fun onNewIntent(intent: Intent?) {
        super.onNewIntent(intent)
        handleWakeUp(intent)
    }
    
    private fun handleWakeUp(intent: Intent?) {
        if (intent?.getBooleanExtra("wake_up", false) == true) {
            prepareForInput()
        }
    }
    
    override fun onResume() {
        super.onResume()
        updateConnectionUI(WebSocketService.isConnected)
    }
    
    private fun initViews() {
        etServerAddress = findViewById(R.id.et_server_address)
        etInput = findViewById(R.id.et_input)
        btnConnect = findViewById(R.id.btn_connect)
        btnSend = findViewById(R.id.btn_send)
        tvStatus = findViewById(R.id.tv_status)
    }
    
    private fun setupListeners() {
        btnConnect.setOnClickListener {
            if (WebSocketService.isConnected) {
                disconnect()
            } else {
                connect()
            }
        }
        
        btnSend.setOnClickListener {
            sendText()
        }
    }
    
    private fun connect() {
        val address = etServerAddress.text.toString().trim()
        if (address.isEmpty()) {
            Toast.makeText(this, "请输入服务器地址", Toast.LENGTH_SHORT).show()
            return
        }
        
        getSharedPreferences("remote_input", MODE_PRIVATE)
            .edit()
            .putString("server_address", address)
            .apply()
        
        val intent = Intent(this, WebSocketService::class.java).apply {
            action = "CONNECT"
            putExtra("address", address)
        }
        
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) {
            startForegroundService(intent)
        } else {
            startService(intent)
        }
        
        tvStatus.text = "正在连接..."
        tvStatus.setTextColor(0xFF888888.toInt())
    }
    
    private fun disconnect() {
        val intent = Intent(this, WebSocketService::class.java).apply {
            action = "DISCONNECT"
        }
        startService(intent)
    }
    
    private fun sendText() {
        val text = etInput.text.toString()
        if (text.isEmpty()) {
            Toast.makeText(this, "请输入内容", Toast.LENGTH_SHORT).show()
            return
        }
        
        if (!WebSocketService.isConnected) {
            Toast.makeText(this, "未连接到电脑", Toast.LENGTH_SHORT).show()
            return
        }
        
        val intent = Intent(this, WebSocketService::class.java).apply {
            action = "SEND"
            putExtra("text", text)
        }
        startService(intent)
        
        Toast.makeText(this, "已发送", Toast.LENGTH_SHORT).show()
        etInput.setText("")
    }
    
    private fun updateConnectionUI(connected: Boolean) {
        if (connected) {
            tvStatus.text = "已连接 ✓"
            tvStatus.setTextColor(0xFF4CAF50.toInt())
            btnConnect.text = "断开连接"
        } else {
            tvStatus.text = "未连接"
            tvStatus.setTextColor(0xFFF44336.toInt())
            btnConnect.text = "连接"
        }
    }
    
    private fun prepareForInput() {
        // 保持屏幕常亮
        window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        
        // 清空输入框并获取焦点
        etInput.setText("")
        etInput.requestFocus()
        
        // 弹出键盘
        etInput.postDelayed({
            val imm = getSystemService(INPUT_METHOD_SERVICE) as android.view.inputmethod.InputMethodManager
            imm.showSoftInput(etInput, android.view.inputmethod.InputMethodManager.SHOW_FORCED)
        }, 300)
    }
    
    private fun requestPermissions() {
        // 通知权限
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
            if (ContextCompat.checkSelfPermission(this, Manifest.permission.POST_NOTIFICATIONS) 
                != PackageManager.PERMISSION_GRANTED) {
                ActivityCompat.requestPermissions(
                    this,
                    arrayOf(Manifest.permission.POST_NOTIFICATIONS),
                    1001
                )
            }
        }
        
        // 电池优化
        requestIgnoreBatteryOptimization()
        
        // 悬浮窗权限（用于后台弹出界面）
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M && !Settings.canDrawOverlays(this)) {
            AlertDialog.Builder(this)
                .setTitle("需要悬浮窗权限")
                .setMessage("为了在后台时能弹出输入界面，请允许悬浮窗权限。")
                .setPositiveButton("去设置") { _, _ ->
                    val intent = Intent(
                        Settings.ACTION_MANAGE_OVERLAY_PERMISSION,
                        Uri.parse("package:$packageName")
                    )
                    startActivity(intent)
                }
                .setNegativeButton("取消", null)
                .show()
        }
    }
    
    private fun requestIgnoreBatteryOptimization() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
            
            if (!pm.isIgnoringBatteryOptimizations(packageName)) {
                AlertDialog.Builder(this)
                    .setTitle("需要后台运行权限")
                    .setMessage("为了保持与电脑的连接，请允许此应用在后台运行。")
                    .setPositiveButton("确定") { _, _ ->
                        try {
                            val intent = Intent(Settings.ACTION_REQUEST_IGNORE_BATTERY_OPTIMIZATIONS).apply {
                                data = Uri.parse("package:$packageName")
                            }
                            startActivity(intent)
                        } catch (e: Exception) {
                            try {
                                startActivity(Intent(Settings.ACTION_IGNORE_BATTERY_OPTIMIZATION_SETTINGS))
                            } catch (e2: Exception) {
                                Toast.makeText(this, "请手动在设置中允许后台运行", Toast.LENGTH_LONG).show()
                            }
                        }
                    }
                    .setNegativeButton("取消", null)
                    .show()
            }
        }
    }
}
