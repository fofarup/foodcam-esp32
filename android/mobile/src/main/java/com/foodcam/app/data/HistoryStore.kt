/**
 * @file HistoryStore.kt
 * @brief 将识别名称和时间持久保存在应用私有目录；不保存图片、密钥或热点密码。
 */
package com.foodcam.app.data

import android.content.Context
import com.foodcam.app.model.FoodProtocol
import org.json.JSONArray
import org.json.JSONObject

data class FoodRecord(val id: String, val label: String, val timestamp: Long) {
    val name get() = FoodProtocol.labels[label] ?: "无法确定"
}

class HistoryStore(context: Context) {
    private val prefs = context.getSharedPreferences("foodcam-history", Context.MODE_PRIVATE)
    fun load(): List<FoodRecord> = runCatching {
        val array = JSONArray(prefs.getString("records", "[]") ?: "[]")
        (0 until minOf(array.length(), 300)).mapNotNull { index ->
            val item = array.optJSONObject(index) ?: return@mapNotNull null
            val label = item.optString("label")
            val time = item.optLong("timestamp")
            val id = item.optString("id")
            if (!FoodProtocol.labels.containsKey(label) || time <= 0 || id.isBlank()) null
            else FoodRecord(id, label, time)
        }.distinctBy { it.id }
    }.getOrDefault(emptyList())

    /** commit 在后台线程执行，失败时由上层提示；最多保留最近 300 条。 */
    fun save(records: List<FoodRecord>): Boolean {
        val array = JSONArray()
        records.take(300).forEach { record ->
            array.put(JSONObject().put("id", record.id).put("label", record.label).put("timestamp", record.timestamp))
        }
        return prefs.edit().putString("records", array.toString()).commit()
    }
}
