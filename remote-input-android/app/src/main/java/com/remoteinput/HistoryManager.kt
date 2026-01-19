package com.remoteinput

import android.content.Context
import android.content.SharedPreferences
import org.json.JSONArray
import org.json.JSONObject

data class HistoryItem(
    val text: String,
    val timestamp: Long
)

object HistoryManager {
    private const val PREF_NAME = "history"
    private const val KEY_HISTORY = "items"
    private const val KEY_BACKUP = "backup"
    private const val MAX_ITEMS = 50
    
    private lateinit var prefs: SharedPreferences
    
    fun init(context: Context) {
        prefs = context.getSharedPreferences(PREF_NAME, Context.MODE_PRIVATE)
    }
    
    fun addItem(text: String) {
        val items = getItems().toMutableList()
        
        // 如果已存在相同内容，先移除旧的
        items.removeAll { it.text == text }
        
        // 添加到最前面
        items.add(0, HistoryItem(text, System.currentTimeMillis()))
        
        // 限制数量
        val trimmed = items.take(MAX_ITEMS)
        
        // 保存
        saveItems(trimmed)
    }
    
    fun getItems(): List<HistoryItem> {
        val json = prefs.getString(KEY_HISTORY, "[]") ?: "[]"
        val result = mutableListOf<HistoryItem>()
        
        try {
            val array = JSONArray(json)
            for (i in 0 until array.length()) {
                val obj = array.getJSONObject(i)
                result.add(HistoryItem(
                    text = obj.getString("text"),
                    timestamp = obj.getLong("timestamp")
                ))
            }
        } catch (e: Exception) {
            e.printStackTrace()
        }
        
        return result
    }
    
    fun deleteItem(text: String) {
        val items = getItems().toMutableList()
        items.removeAll { it.text == text }
        saveItems(items)
    }
    
    fun clear() {
        // 清空前先备份
        val currentItems = getItems()
        if (currentItems.isNotEmpty()) {
            saveBackup(currentItems)
        }
        prefs.edit().remove(KEY_HISTORY).apply()
    }
    
    fun undoClear(): Boolean {
        val backup = getBackup()
        if (backup.isNotEmpty()) {
            saveItems(backup)
            prefs.edit().remove(KEY_BACKUP).apply()
            return true
        }
        return false
    }
    
    fun hasBackup(): Boolean {
        return getBackup().isNotEmpty()
    }
    
    private fun getBackup(): List<HistoryItem> {
        val json = prefs.getString(KEY_BACKUP, "[]") ?: "[]"
        val result = mutableListOf<HistoryItem>()
        
        try {
            val array = JSONArray(json)
            for (i in 0 until array.length()) {
                val obj = array.getJSONObject(i)
                result.add(HistoryItem(
                    text = obj.getString("text"),
                    timestamp = obj.getLong("timestamp")
                ))
            }
        } catch (e: Exception) {
            e.printStackTrace()
        }
        
        return result
    }
    
    private fun saveBackup(items: List<HistoryItem>) {
        val array = JSONArray()
        items.forEach { item ->
            val obj = JSONObject()
            obj.put("text", item.text)
            obj.put("timestamp", item.timestamp)
            array.put(obj)
        }
        prefs.edit().putString(KEY_BACKUP, array.toString()).apply()
    }
    
    private fun saveItems(items: List<HistoryItem>) {
        val array = JSONArray()
        items.forEach { item ->
            val obj = JSONObject()
            obj.put("text", item.text)
            obj.put("timestamp", item.timestamp)
            array.put(obj)
        }
        prefs.edit().putString(KEY_HISTORY, array.toString()).apply()
    }
}
