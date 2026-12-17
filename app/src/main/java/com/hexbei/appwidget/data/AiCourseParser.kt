package com.hexbei.appwidget.data

import com.hexbei.appwidget.BuildConfig
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.net.HttpURLConnection
import java.net.URL

/**
 * 云端大模型归一化：本地规则识别不出来时，把提取出的课表文字发给智谱大模型，
 * 让它整理成标准课程 JSON。
 *
 * 这是可选增强：没配 API Key、联网失败或返回格式不对时一律返回 null，
 * 调用方退回本地规则解析，保证 App 不崩、不空屏。
 */
object AiCourseParser {

    private const val ENDPOINT = "https://open.bigmodel.cn/api/paas/v4/chat/completions"
    private const val MODEL = "glm-4-flash"

    /** 把课表文字整理成课程列表；不可用或失败时返回 null */
    suspend fun normalize(text: String): List<Course>? {
        val key = BuildConfig.ZHIPU_API_KEY
        if (key.isBlank() || text.isBlank()) return null

        return withContext(Dispatchers.IO) {
            try {
                val body = JSONObject().apply {
                    put("model", MODEL)
                    put("temperature", 0.0)
                    put("messages", JSONArray().apply {
                        put(JSONObject().apply {
                            put("role", "system")
                            put("content", "你是课表解析助手。把下面课表文字整理成 JSON 数组，每项字段：" +
                                "name,teacher,location,weekday(1-7),startSlot,endSlot,startWeek,endWeek," +
                                "oddEven(0每周/1单周/2双周),colorIndex(0-7)。只输出 JSON 数组，不要解释。")
                        })
                        put(JSONObject().apply {
                            put("role", "user")
                            put("content", text)
                        })
                    })
                }

                val conn = (URL(ENDPOINT).openConnection() as HttpURLConnection).apply {
                    requestMethod = "POST"
                    connectTimeout = 10000
                    readTimeout = 10000
                    setRequestProperty("Content-Type", "application/json")
                    setRequestProperty("Authorization", "Bearer $key")
                    doOutput = true
                }
                try {
                    conn.outputStream.use { it.write(body.toString().toByteArray(Charsets.UTF_8)) }
                    if (conn.responseCode !in 200..299) return@withContext null
                    val respBody = conn.inputStream.bufferedReader().readText()
                    val content = JSONObject(respBody)
                        .getJSONArray("choices")
                        .getJSONObject(0)
                        .getJSONObject("message")
                        .getString("content")
                    parseContent(content)
                } finally {
                    conn.disconnect()
                }
            } catch (e: Exception) {
                null
            }
        }
    }

    /** 从模型返回文本里取出 JSON 数组并转成课程列表，格式不对就返回 null */
    private fun parseContent(content: String): List<Course>? {
        return try {
            val cleaned = content.trim()
                .removePrefix("```json")
                .removePrefix("```")
                .removeSuffix("```")
                .trim()
            val arr = JSONArray(cleaned)
            val list = (0 until arr.length()).map {
                val o = arr.getJSONObject(it)
                Course(
                    name = o.optString("name"),
                    teacher = o.optString("teacher"),
                    location = o.optString("location"),
                    weekday = o.optInt("weekday"),
                    startSlot = o.optInt("startSlot"),
                    endSlot = o.optInt("endSlot"),
                    startWeek = o.optInt("startWeek", 1),
                    endWeek = o.optInt("endWeek", 16),
                    oddEven = o.optInt("oddEven"),
                    colorIndex = o.optInt("colorIndex")
                )
            }.filter { it.name.isNotBlank() && it.name.length <= 120 && it.teacher.length <= 120 && it.location.length <= 200 && it.weekday in 1..7 && it.startSlot in 1..10 && it.endSlot in it.startSlot..10 && it.startWeek in 1..20 && it.endWeek in it.startWeek..20 && it.oddEven in 0..2 && it.colorIndex in 0..7 }
            if (list.isEmpty()) null else list
        } catch (e: Exception) {
            null
        }
    }
}
