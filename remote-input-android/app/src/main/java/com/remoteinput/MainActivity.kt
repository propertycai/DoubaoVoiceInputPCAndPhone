package com.remoteinput

import android.Manifest
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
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
    private lateinit var btnSelectAll: Button
    private lateinit var btnSelectCopy: Button
    private lateinit var btnSelectCut: Button
    private lateinit var btnCopy: Button
    private lateinit var btnCut: Button
    private lateinit var btnPaste: Button
    private lateinit var tvStatus: TextView
    private lateinit var tvSelectAll: TextView
    private lateinit var tvNoPc: TextView
    private lateinit var rvPcs: RecyclerView
    private lateinit var rvHistory: RecyclerView
    private lateinit var tvEmptyHistory: TextView
    private lateinit var tvClearHistory: TextView
    
    private lateinit var pcAdapter: PcAdapter
    private lateinit var historyAdapter: HistoryAdapter
    
    private var lastClearedText: String? = null
    
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_main)
        
        HistoryManager.init(this)
        
        initViews()
        setupListeners()
        setupPcList()
        setupHistoryList()
        requestPermissions()
        
        // 设置回调
        WebSocketService.onConnectionChanged = { connected ->
            runOnUiThread { updateConnectionUI(connected) }
        }
        
        WebSocketService.onPcListChanged = { pcs ->
            runOnUiThread { updatePcList(pcs) }
        }
        
        WebSocketService.onWakeUp = {
            runOnUiThread { prepareForInput() }
        }
        
        // 自动连接服务器
        if (!WebSocketService.isConnected) {
            connect()
        }
        
        // 更新当前状态
        updateConnectionUI(WebSocketService.isConnected)
        updatePcList(WebSocketService.pcList)
        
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
        updatePcList(WebSocketService.pcList)
        refreshHistory()
    }
    
    private fun initViews() {
        etInput = findViewById(R.id.et_input)
        btnConnect = findViewById(R.id.btn_connect)
        btnSend = findViewById(R.id.btn_send)
        btnClear = findViewById(R.id.btn_clear)
        btnUndo = findViewById(R.id.btn_undo)
        btnSelectAll = findViewById(R.id.btn_select_all)
        btnSelectCopy = findViewById(R.id.btn_select_copy)
        btnSelectCut = findViewById(R.id.btn_select_cut)
        btnCopy = findViewById(R.id.btn_copy)
        btnCut = findViewById(R.id.btn_cut)
        btnPaste = findViewById(R.id.btn_paste)
        tvStatus = findViewById(R.id.tv_status)
        tvSelectAll = findViewById(R.id.tv_select_all)
        tvNoPc = findViewById(R.id.tv_no_pc)
        rvPcs = findViewById(R.id.rv_pcs)
        rvHistory = findViewById(R.id.rv_history)
        tvEmptyHistory = findViewById(R.id.tv_empty_history)
        tvClearHistory = findViewById(R.id.tv_clear_history)
        
        // 设置输入框可滚动
        etInput.setVerticalScrollBarEnabled(true)
        etInput.movementMethod = android.text.method.ScrollingMovementMethod()
        
        // 拦截触摸事件，防止滚动传递给外层 ScrollView
        etInput.setOnTouchListener { v, event ->
            v.parent.requestDisallowInterceptTouchEvent(true)
            when (event.action and android.view.MotionEvent.ACTION_MASK) {
                android.view.MotionEvent.ACTION_UP -> {
                    v.parent.requestDisallowInterceptTouchEvent(false)
                }
            }
            false
        }
    }
    
    private fun setupListeners() {
        btnConnect.setOnClickListener {
            // 总是重新连接
            disconnect()
            Handler(Looper.getMainLooper()).postDelayed({
                connect()
            }, 500)
        }
        
        btnSend.setOnClickListener {
            sendText()
        }
        
        btnClear.setOnClickListener {
            val text = etInput.text.toString()
            if (text.isNotEmpty()) {
                lastClearedText = text
                etInput.setText("")
                Toast.makeText(this, "已清空", Toast.LENGTH_SHORT).show()
            }
        }
        
        btnUndo.setOnClickListener {
            if (lastClearedText != null) {
                etInput.setText(lastClearedText)
                etInput.setSelection(lastClearedText!!.length)
                Toast.makeText(this, "已恢复", Toast.LENGTH_SHORT).show()
                lastClearedText = null
            } else {
                Toast.makeText(this, "没有可恢复的内容", Toast.LENGTH_SHORT).show()
            }
        }
        
        btnSelectAll.setOnClickListener {
            if (etInput.text.isEmpty()) {
                Toast.makeText(this, "输入框为空", Toast.LENGTH_SHORT).show()
            } else {
                etInput.selectAll()
                Toast.makeText(this, "已全选", Toast.LENGTH_SHORT).show()
            }
        }
        
        btnSelectCopy.setOnClickListener {
            val text = etInput.text.toString()
            if (text.isEmpty()) {
                Toast.makeText(this, "输入框为空", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            
            etInput.selectAll()
            val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
            val clip = android.content.ClipData.newPlainText("text", text)
            clipboard.setPrimaryClip(clip)
            Toast.makeText(this, "已全选并复制", Toast.LENGTH_SHORT).show()
        }
        
        btnSelectCut.setOnClickListener {
            val text = etInput.text.toString()
            if (text.isEmpty()) {
                Toast.makeText(this, "输入框为空", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            
            etInput.selectAll()
            val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
            val clip = android.content.ClipData.newPlainText("text", text)
            clipboard.setPrimaryClip(clip)
            lastClearedText = text
            etInput.setText("")
            Toast.makeText(this, "已全选并剪切", Toast.LENGTH_SHORT).show()
        }
        
        btnCopy.setOnClickListener {
            val start = etInput.selectionStart
            val end = etInput.selectionEnd
            
            if (start == end) {
                Toast.makeText(this, "请先选中要复制的文字", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            
            val selectedText = etInput.text.toString().substring(start, end)
            val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
            val clip = android.content.ClipData.newPlainText("text", selectedText)
            clipboard.setPrimaryClip(clip)
            Toast.makeText(this, "已复制选中内容", Toast.LENGTH_SHORT).show()
        }
        
        btnCut.setOnClickListener {
            val start = etInput.selectionStart
            val end = etInput.selectionEnd
            
            if (start == end) {
                Toast.makeText(this, "请先选中要剪切的文字", Toast.LENGTH_SHORT).show()
                return@setOnClickListener
            }
            
            val selectedText = etInput.text.toString().substring(start, end)
            val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
            val clip = android.content.ClipData.newPlainText("text", selectedText)
            clipboard.setPrimaryClip(clip)
            
            // 删除选中的文字
            val text = etInput.text.toString()
            val newText = text.substring(0, start) + text.substring(end)
            lastClearedText = selectedText
            etInput.setText(newText)
            etInput.setSelection(start)
            Toast.makeText(this, "已剪切选中内容", Toast.LENGTH_SHORT).show()
        }
        
        btnPaste.setOnClickListener {
            val clipboard = getSystemService(Context.CLIPBOARD_SERVICE) as android.content.ClipboardManager
            val clipData = clipboard.primaryClip
            
            if (clipData != null && clipData.itemCount > 0) {
                val text = clipData.getItemAt(0).text?.toString() ?: ""
                if (text.isNotEmpty()) {
                    val currentText = etInput.text.toString()
                    val cursorPosition = etInput.selectionStart
                    
                    val newText = currentText.substring(0, cursorPosition) + text + currentText.substring(cursorPosition)
                    etInput.setText(newText)
                    etInput.setSelection(cursorPosition + text.length)
                    Toast.makeText(this, "已粘贴", Toast.LENGTH_SHORT).show()
                } else {
                    Toast.makeText(this, "剪贴板为空", Toast.LENGTH_SHORT).show()
                }
            } else {
                Toast.makeText(this, "剪贴板为空", Toast.LENGTH_SHORT).show()
            }
        }
        
        tvSelectAll.setOnClickListener {
            val selectedCount = pcAdapter.getSelectedPcs().size
            if (selectedCount == pcAdapter.itemCount) {
                pcAdapter.deselectAll()
                tvSelectAll.text = "全选"
            } else {
                pcAdapter.selectAll()
                tvSelectAll.text = "取消全选"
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
    
    private fun setupPcList() {
        pcAdapter = PcAdapter()
        rvPcs.layoutManager = LinearLayoutManager(this)
        rvPcs.adapter = pcAdapter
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
    
    private fun updatePcList(pcs: List<PcInfo>) {
        // 默认全选所有PC
        val pcsWithSelection = pcs.map { it.copy(selected = true) }
        pcAdapter.setPcs(pcsWithSelection)
        
        if (pcs.isEmpty()) {
            rvPcs.visibility = View.GONE
            tvNoPc.visibility = View.VISIBLE
        } else {
            rvPcs.visibility = View.VISIBLE
            tvNoPc.visibility = View.GONE
        }
        
        // 更新全选按钮文字
        val selectedCount = pcAdapter.getSelectedPcs().size
        tvSelectAll.text = if (selectedCount == pcs.size && pcs.isNotEmpty()) "取消全选" else "全选"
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
        
        val selectedPcs = pcAdapter.getSelectedPcs()
        if (selectedPcs.isEmpty()) {
            Toast.makeText(this, "请选择至少一台电脑", Toast.LENGTH_SHORT).show()
            return
        }
        
        // 保存到历史记录
        HistoryManager.addItem(text)
        refreshHistory()
        
        val intent = Intent(this, WebSocketService::class.java).apply {
            action = "SEND"
            putExtra("text", text)
            putStringArrayListExtra("targets", ArrayList(selectedPcs))
        }
        startService(intent)
        
        Toast.makeText(this, "已发送到 ${selectedPcs.size} 台电脑", Toast.LENGTH_SHORT).show()
        etInput.setText("")
        lastClearedText = null
    }
    
    private fun updateConnectionUI(connected: Boolean) {
        if (connected) {
            tvStatus.text = "已连接服务器 ✓"
            tvStatus.setTextColor(0xFF4CAF50.toInt())
            btnConnect.text = "重新连接"
        } else {
            tvStatus.text = "未连接"
            tvStatus.setTextColor(0xFFF44336.toInt())
            btnConnect.text = "重新连接"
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
