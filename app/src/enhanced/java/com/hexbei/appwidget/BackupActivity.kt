package com.hexbei.appwidget

import android.app.Activity
import android.net.Uri
import android.os.Bundle
import android.view.Gravity
import android.view.ViewGroup
import android.widget.Button
import android.widget.LinearLayout
import android.widget.TextView
import android.widget.Toast
import androidx.activity.result.contract.ActivityResultContracts
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.lifecycle.lifecycleScope
import com.hexbei.appwidget.data.Course
import com.hexbei.appwidget.data.CourseRepository
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.json.JSONArray
import org.json.JSONObject
import java.io.IOException

/** Enhanced edition companion entry for local JSON backup and merge restore. */
class BackupActivity : AppCompatActivity() {
    private lateinit var summary: TextView

    private val exportPicker = registerForActivityResult(ActivityResultContracts.CreateDocument("application/json")) { uri ->
        if (uri != null) exportBackup(uri)
    }
    private val importPicker = registerForActivityResult(ActivityResultContracts.OpenDocument()) { uri ->
        if (uri != null) inspectBackup(uri)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        title = "课表备份助手"
        val root = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            gravity = Gravity.CENTER_HORIZONTAL
            setPadding(dp(24), dp(28), dp(24), dp(24))
        }
        root.addView(TextView(this).apply {
            text = "课表备份助手"
            textSize = 22f
            setTextColor(0xFF24212B.toInt())
        }, params())
        summary = TextView(this).apply { textSize = 16f; setPadding(0, dp(24), 0, dp(24)) }
        root.addView(summary, params())
        root.addView(Button(this).apply {
            text = "导出本地 JSON 备份"
            setOnClickListener { exportPicker.launch("appwidget-backup.json") }
        }, params())
        root.addView(Button(this).apply {
            text = "选择备份并恢复"
            setOnClickListener { importPicker.launch(arrayOf("application/json", "text/*", "application/octet-stream")) }
        }, params())
        root.addView(Button(this).apply { text = "返回"; setOnClickListener { finish() } }, params())
        setContentView(root)
        refreshSummary()
    }

    private fun refreshSummary() {
        lifecycleScope.launch {
            val count = runCatching { withContext(Dispatchers.IO) { CourseRepository(this@BackupActivity).getAll().size } }.getOrNull()
            summary.text = if (count == null) "读取课表失败，请返回主应用重试" else if (count == 0) "当前没有课程，可先返回主应用添加课程" else "当前共有 $count 门课程"
        }
    }

    private fun exportBackup(uri: Uri) {
        lifecycleScope.launch {
            val result = runCatching {
                val courses = withContext(Dispatchers.IO) { CourseRepository(this@BackupActivity).getAll() }
                if (courses.isEmpty()) throw IOException("当前没有课程可备份")
                val payload = JSONObject().apply {
                    put("format", "appwidget-course-backup")
                    put("version", 1)
                    put("exportedAt", System.currentTimeMillis())
                    put("courses", JSONArray().apply { courses.forEach { put(it.toJson()) } })
                }.toString(2)
                withContext(Dispatchers.IO) {
                    contentResolver.openOutputStream(uri, "wt")?.use { it.write(payload.toByteArray(Charsets.UTF_8)) }
                        ?: throw IOException("无法写入所选文件")
                }
                courses.size
            }
            result.onSuccess { Toast.makeText(this@BackupActivity, "已导出 $it 门课程", Toast.LENGTH_SHORT).show() }
                .onFailure { Toast.makeText(this@BackupActivity, "备份失败：${it.message ?: "文件不可写"}", Toast.LENGTH_LONG).show() }
        }
    }

    private fun inspectBackup(uri: Uri) {
        lifecycleScope.launch {
            val result = runCatching {
                val bytes = withContext(Dispatchers.IO) {
                    contentResolver.openInputStream(uri)?.use { input ->
                        val out = java.io.ByteArrayOutputStream()
                        val buffer = ByteArray(8192)
                        var total = 0
                        while (true) {
                            val n = input.read(buffer)
                            if (n < 0) break
                            total += n
                            if (total > MAX_BACKUP_BYTES) throw IOException("备份文件超过 10 MB")
                            out.write(buffer, 0, n)
                        }
                        out.toByteArray()
                    } ?: throw IOException("无法读取所选文件")
                }
                if (bytes.isEmpty()) throw IOException("备份文件为空")
                val root = JSONObject(bytes.toString(Charsets.UTF_8))
                if (root.optString("format") != "appwidget-course-backup" || root.optInt("version") != 1) throw IOException("不支持的备份格式")
                val arr = root.optJSONArray("courses") ?: throw IOException("备份中缺少课程列表")
                if (arr.length() !in 1..MAX_COURSES) throw IOException("课程数量无效")
                (0 until arr.length()).map { index ->
                    val item = arr.optJSONObject(index) ?: throw IOException("第 ${index + 1} 条课程数据格式无效")
                    Course.fromJson(item).also { validate(it, index + 1) }
                }
            }
            result.onSuccess { previewAndRestore(uri, it) }
                .onFailure { Toast.makeText(this@BackupActivity, "备份文件无效：${it.message ?: "读取失败"}", Toast.LENGTH_LONG).show() }
        }
    }

    private fun previewAndRestore(uri: Uri, courses: List<Course>) {
        lifecycleScope.launch {
            val current = runCatching { withContext(Dispatchers.IO) { CourseRepository(this@BackupActivity).getAll().size } }.getOrElse {
                Toast.makeText(this@BackupActivity, "读取当前课表失败，未执行恢复", Toast.LENGTH_LONG).show()
                return@launch
            }
            AlertDialog.Builder(this@BackupActivity)
                .setTitle("恢复预览")
                .setMessage("备份包含 ${courses.size} 门课程；当前课表有 $current 门。\n恢复会合并课程并自动跳过重复项，不会覆盖现有课程。\n\n确认从所选文件恢复？")
                .setPositiveButton("确认恢复") { _, _ -> restore(courses) }
                .setNegativeButton("取消", null)
                .show()
        }
    }

    private fun restore(courses: List<Course>) {
        lifecycleScope.launch {
            val result = runCatching { withContext(Dispatchers.IO) { CourseRepository(this@BackupActivity).merge(courses) } }
            result.onSuccess { added ->
                WidgetRefreshHelper.refresh(this@BackupActivity)
                refreshSummary()
                Toast.makeText(this@BackupActivity, "恢复完成，新增 $added 门，重复课程已跳过", Toast.LENGTH_LONG).show()
            }.onFailure { Toast.makeText(this@BackupActivity, "恢复失败：${it.message ?: "存储不可用"}", Toast.LENGTH_LONG).show() }
        }
    }

    private fun validate(c: Course, row: Int) {
        if (c.name.isBlank() || c.name.length > 120 || c.teacher.length > 120 || c.location.length > 200 ||
            c.weekday !in 1..7 || c.startSlot !in 1..10 || c.endSlot !in c.startSlot..10 ||
            c.startWeek !in 1..20 || c.endWeek !in c.startWeek..20 || c.oddEven !in 0..2 || c.colorIndex !in 0..7
        ) throw IOException("第 $row 条课程字段超出范围")
    }

    private fun params() = LinearLayout.LayoutParams(ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT).apply { bottomMargin = dp(12) }
    private fun dp(value: Int) = (value * resources.displayMetrics.density).toInt()

    companion object {
        private const val MAX_BACKUP_BYTES = 10 * 1024 * 1024
        private const val MAX_COURSES = 500
    }
}
