package com.hexbei.appwidget.net

import com.hexbei.appwidget.BuildConfig
import com.hexbei.appwidget.data.Course
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException
import java.net.HttpURLConnection
import java.net.URL

/**
 * 课表云分享仓库：把当前课表 JSON 存到免费 JSON 存储服务，拿到一个分享码；
 * 另一台设备凭分享码把课表拉下来。
 *
 * 网络请求都放在 IO 线程，超时 8 秒；失败直接抛异常，由界面弹提示并保留本地手动添加。
 * 这里用原生 HttpURLConnection，不引第三方网络库，答辩时好讲清楚每一步。
 */
object ShareRepository {

    private const val BASE = "https://json.extendsclass.com/bin"

    /** 上传课表，返回分享码（存储服务里的 bin id） */
    suspend fun upload(courses: List<Course>): String = withContext(Dispatchers.IO) {
        val body = JSONArray()
        courses.forEach { body.put(it.toJson()) }

        val conn = (URL(BASE).openConnection() as HttpURLConnection).apply {
            requestMethod = "POST"
            connectTimeout = 8000
            readTimeout = 8000
            setRequestProperty("Content-Type", "application/json")
            setRequestProperty("Api-key", BuildConfig.EXTENDSCLASS_API_KEY)
            doOutput = true
        }
        try {
            conn.outputStream.use { it.write(body.toString().toByteArray(Charsets.UTF_8)) }
            val respCode = conn.responseCode
            val respBody = conn.inputStream.bufferedReader().readText()
            if (respCode !in 200..299) throw IOException("上传失败（$respCode）")
            val id = JSONObject(respBody).optString("id")
            if (id.isEmpty()) throw IOException("没有拿到分享码")
            id
        } finally {
            conn.disconnect()
        }
    }

    /** 凭分享码下载课表 */
    suspend fun download(code: String): List<Course> = withContext(Dispatchers.IO) {
        val safeCode = code.trim()
        if (!safeCode.matches(Regex("[A-Za-z0-9_-]{1,128}"))) throw IOException("分享码格式无效")
        val conn = (URL("$BASE/$safeCode").openConnection() as HttpURLConnection).apply {
            requestMethod = "GET"
            connectTimeout = 8000
            readTimeout = 8000
        }
        try {
            val respCode = conn.responseCode
            if (respCode == 404) throw IOException("分享码不存在")
            if (respCode !in 200..299) throw IOException("下载失败（$respCode）")
            val respBody = conn.inputStream.bufferedReader().readText()
            val arr = JSONArray(respBody)
            (0 until arr.length()).map { Course.fromJson(arr.getJSONObject(it)) }
        } finally {
            conn.disconnect()
        }
    }
}
