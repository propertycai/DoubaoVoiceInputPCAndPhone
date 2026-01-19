package com.remoteinput

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.PowerManager
import android.provider.Settings
import android.view.View
import android.view.WindowManager
import android.widget.*
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.app.ActivityCompat
import androidx.core.content.ContextCompat
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView

class MainActivity : AppCompatActivity() {
    
    private lateinit var etInput: EditText
    private lateinit var btnConnect: Button
    private lateinit var btnSend: Button
    private lateinit var btnClear: Button
    private lateinit var btnUndo: Button
    private lateinit var tvStatus: TextView
    private lateinit var tvPcStatus: TextView
    private lateinit var rvHistory: RecyclerView
    private lateinit var tvEmptyHistory: TextView
    private lateinit var tvClearHistory: TextView
    
    private lateinit var historyAdapter: HistoryAdapter
    
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)
        
        HistoryManager.init(this)
        
        initViews()
        setupListeners()
        setupHistoryList()
        requestPermissions()
        
        // 设置回调
        WebSocketService.onConnectionChanged = { connected ->
            runOnUiThread { updateConnectionUI(connected) }
        }
        
        WebSocketService.onPcStatusChanged = { online ->
            runOnUiThread { updatePcStatus(online) }
        }
        
        WebSocketService.onWakeUp = {
            runOnUiThread { prepareForInput() }
        }
        
        // 更新当前状态
        updateConnectionUI(WebSocketService.isConnected)
        updatePcStatus(WebSocketService.isPcOnline)
        
        // 检查是否是被唤醒的
        if (intent?.getBooleanExtra("wake_up", false) == true) {
            prepareForInput()
        }
    }
    
    override fun onNewIntent(intent: Intent?) {
        super.onNewIntent(intent)
        if (intent?.getBooleanExtra("wake_up", false) == true) {
            prepareForInput()
        }
    }
    
    override fun onResume() {
        super.onResume()
        updateConnectionUI(WebSocketService.isConnected)
        updatePcStatus(WebSocketService.isPcOnline)
        refreshHistory()
    }
    
    private fun initViews() {
        etInput = findViewById(R.id.et_input)
        btnConnect = findViewById(R.id.btn_connect)
        btnSend = findViewById(R.id.btn_send)
        btnClear = findViewById(R.id.btn_clear)
        btnUndo = findViewById(R.id.btn_undo)
        tvStatus = findViewById(R.id.tv_status)
        tvPcStatus = findViewById(R.id.tv_pc_status)
        rvHistory = findViewById(R.id.rv_history)
        tvEmptyHistory = findViewById(R.id.tv_empty_history)
        tvClearHistory = findViewById(R.id.tv_clear_history)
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
        
        btnClear.setOnClickListener {
            etInput.setText("")
            Toast.makeText(this, "已清空输入框", Toast.LENGTH_SHORT).show()
        }
        
        btnUndo.setOnClickListener {
            if (HistoryManager.hasBackup()) {
                val restored = HistoryManager.undoClear()
                if (restored) {
                    refreshHistory()
                    Toast.makeText(this, "已恢复历史记录", Toast.LENGTH_SHORT).show()
                } else {
                    Toast.makeText(this, "恢复失败", Toast.LENGTH_SHORT).show()
                }
            } else {
                Toast.makeText(this, "没有可恢复的记录", Toast.LENGTH_SHORT).show()
            }
        }
        
        tvClearHistory.setOnClickListener {
            AlertDialog.Builder(this)
                .setTitle("清空历史记录")
                .setMessage("确定要清空所有历史记录吗？")
                .setPositiveButton("清空") { _, _ ->
                    HistoryManager.clear()
                    refreshHistory()
                }
                .setNegativeButton("取消", null)
                .show()
        }
    }
    
    private fun setupHistoryList() {
        historyAdapter = HistoryAdapter(
            onItemClick = { item ->
                etInput.setText(item.text)
                etInput.setSelection(item.text.length)
                Toast.makeText(this, "已填充到输入框", Toast.LENGTH_SHORT).show()
            },
            onItemLongClick = { item ->
                AlertDialog.Builder(this)
                    .setTitle("删除记录")
                    .setMessage("确定删除这条记录吗？")
                    .setPositiveButton("删除") { _, _ ->
                        HistoryManager.deleteItem(item.text)
                        refreshHistory()
                    }
                    .setNegativeButton("取消", null)
                    .show()
            }
        )
        
        rvHistory.layoutManager = LinearLayoutManager(this)
        rvHistory.adapter = historyAdapter
        
        refreshHistory()
    }
    
    private fun refreshHistory() {
        val items = HistoryManager.getItems()
        historyAdapter.setItems(items)
        
        if (items.isEmpty()) {
            rvHistory.visibility = View.GONE
            tvEmptyHistory.visibility = View.VISIBLE
        } else {
            rvHistory.visibility = View.VISIBLE
            tvEmptyHistory.visibility = View.GONE
        }
    }
    
    private fun connect() {
        val intent = Intent(this, WebSocketService::class.java).apply {
            action = "CONNECT"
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
            Toast.makeText(this, "未连接到服务器", Toast.LENGTH_SHORT).show()
            return
        }
        
        if (!WebSocketService.isPcOnline) {
            Toast.makeText(this, "电脑不在线", Toast.LENGTH_SHORT).show()
            return
        }
        
        // 保存到历史记录
        HistoryManager.addItem(text)
        refreshHistory()
        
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
            tvStatus.text = "已连接服务器 ✓"
            tvStatus.setTextColor(0xFF4CAF50.toInt())
            btnConnect.text = "断开"
        } else {
            tvStatus.text = "未连接"
            tvStatus.setTextColor(0xFFF44336.toInt())
            btnConnect.text = "连接"
        }
    }
    
    private fun updatePcStatus(online: Boolean) {
        if (online) {
            tvPcStatus.text = "电脑: 在线 ✓"
            tvPcStatus.setTextColor(0xFF4CAF50.toInt())
        } else {
            tvPcStatus.text = "电脑: 离线"
            tvPcStatus.setTextColor(0xFF999999.toInt())
        }
    }
    
    private fun prepareForInput() {
        window.addFlags(
            WindowManager.LayoutParams.FLAG_TURN_SCREEN_ON or
            WindowManager.LayoutParams.FLAG_SHOW_WHEN_LOCKED or
            WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON
        )
        
        etInput.setText("")
        etInput.requestFocus()
        
        etInput.postDelayed({
            val imm = getSystemService(INPUT_METHOD_SERVICE) as android.view.inputmethod.InputMethodManager
            imm.showSoftInput(etInput, android.view.inputmethod.InputMethodManager.SHOW_IMPLICIT)
        }, 300)
    }
    
    private fun requestPermissions() {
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
        
        requestIgnoreBatteryOptimization()
    }
    
    private fun requestIgnoreBatteryOptimization() {
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.M) {
            val pm = getSystemService(Context.POWER_SERVICE) as PowerManager
            val packageName = packageName
            
            if (!pm.isIgnoringBatteryOptimizations(packageName)) {
                AlertDialog.Builder(this)
                    .setTitle("需要后台运行权限")
                    .setMessage("为了保持与服务器的连接，请允许此应用在后台运行。")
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
                                Toast.makeText(this, "请手动在设置中允许此应用后台运行", Toast.LENGTH_LONG).show()
                            }
                        }
                    }
                    .setNegativeButton("取消", null)
                    .show()
            }
        }
    }
}
