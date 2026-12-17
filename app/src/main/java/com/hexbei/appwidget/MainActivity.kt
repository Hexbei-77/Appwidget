package com.hexbei.appwidget

import android.content.Intent
import android.os.Bundle
import android.text.InputType
import android.view.View
import android.widget.EditText
import android.widget.LinearLayout
import android.widget.RadioButton
import android.widget.RadioGroup
import android.widget.TextView
import android.widget.Toast
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.activity.viewModels
import androidx.appcompat.app.AlertDialog
import androidx.appcompat.app.AppCompatActivity
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.lifecycleScope
import androidx.lifecycle.repeatOnLifecycle
import androidx.recyclerview.widget.LinearLayoutManager
import androidx.recyclerview.widget.RecyclerView
import com.google.android.material.floatingactionbutton.FloatingActionButton
import com.hexbei.appwidget.data.Course
import com.hexbei.appwidget.data.CourseFileParser
import com.hexbei.appwidget.data.CourseRepository
import com.hexbei.appwidget.data.AiCourseParser
import com.hexbei.appwidget.net.ShareRepository
import com.tom_roush.pdfbox.android.PDFBoxResourceLoader
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import android.content.pm.ShortcutInfo
import android.content.pm.ShortcutManager
import android.graphics.drawable.Icon
import java.util.Calendar

/**
 * 主界面：课程列表页（App 是"配角"，只负责录课和进设置）。
 * 主角是桌面小组件：这里改动课程后立即调用 WidgetRefreshHelper 刷新所有组件。
 *
 * 数据走 CourseViewModel：列表数据不写在 Activity 里，旋转屏幕不丢；
 * 点列表项进 CourseDetailActivity 看详情（"列表 → 详情"导航）。
 */
class MainActivity : AppCompatActivity() {

    private lateinit var adapter: CourseAdapter
    private val viewModel: CourseViewModel by viewModels()

    /** 课表文件选择（SAF 免权限，支持 PDF / Word / CSV） */
    private val filePicker = registerForActivityResult(
        ActivityResultContracts.OpenDocument()
    ) { uri ->
        if (uri != null) importFile(uri)
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContentView(R.layout.activity_main)

        // pdfbox 需要先初始化资源加载器
        PDFBoxResourceLoader.init(applicationContext)

        ViewCompat.setOnApplyWindowInsetsListener(findViewById(R.id.main)) { v, insets ->
            val systemBars = insets.getInsets(WindowInsetsCompat.Type.systemBars())
            v.setPadding(systemBars.left, systemBars.top, systemBars.right, systemBars.bottom)
            insets
        }

        val recycler = findViewById<RecyclerView>(R.id.rvCourses)
        // 点列表项：进详情页（删除也挪到详情页里）
        adapter = CourseAdapter(onClick = { course ->
            startActivity(Intent(this, CourseDetailActivity::class.java).apply {
                putExtra(CourseDetailActivity.EXTRA_COURSE_ID, course.id)
            })
        })
        recycler.layoutManager = LinearLayoutManager(this)
        recycler.adapter = adapter

        findViewById<FloatingActionButton>(R.id.fabAdd).setOnClickListener { showAddDialog() }
        findViewById<TextView>(R.id.tvImportPdf).setOnClickListener { pickFile() }
        findViewById<TextView>(R.id.tvSettings).setOnClickListener {
            startActivity(Intent(this, SettingsActivity::class.java))
        }
        findViewById<TextView>(R.id.tvAbout).setOnClickListener {
            startActivity(Intent(this, AboutActivity::class.java))
        }
        findViewById<TextView>(R.id.tvShare).setOnClickListener { shareSchedule() }
        findViewById<TextView>(R.id.tvImportCode).setOnClickListener { importByCode() }
        attachBackupEntry()

        // 订阅 ViewModel 里的课程列表：数据一变就刷新界面（生命周期感知，切后台不跑）
        lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                viewModel.courses.collect { list ->
                    adapter.submitList(list)
                    findViewById<TextView>(R.id.tvEmpty).visibility =
                        if (list.isEmpty()) View.VISIBLE else View.GONE
                    pushDynamicShortcuts(list)
                }
            }
        }

lifecycleScope.launch {
            repeatOnLifecycle(Lifecycle.State.STARTED) {
                viewModel.loadError.collect { message ->
                    if (message != null) {
                        val empty = findViewById<TextView>(R.id.tvEmpty)
                        if (viewModel.courses.value.isEmpty()) {
                            empty.text = "课表读取失败：$message"
                            empty.visibility = View.VISIBLE
                        }
                        Toast.makeText(this@MainActivity, "课表读取失败：$message", Toast.LENGTH_LONG).show()
                    } else {
                        findViewById<TextView>(R.id.tvEmpty).text = "还没有课程\n点右下角 + 添加第一门课吧"
                    }
                }
            }
        }

        handleDeepLink(intent)
    }

    /** App 已经在后台时再点组件 / 快捷方式，走这里 */
    override fun onNewIntent(intent: Intent) {
        super.onNewIntent(intent)
        setIntent(intent)
        handleDeepLink(intent)
    }

    /** 每次回到前台都重画一遍桌面组件，避免组件停留在旧的空白快照 */
    override fun onResume() {
        super.onResume()
        viewModel.refresh()
        WidgetRefreshHelper.refresh(this)
    }

    /** Show the P6 launcher action only in the enhanced build. */
    private fun attachBackupEntry() {
        if (BuildConfig.FLAVOR != "enhanced") return
        val header = (findViewById<TextView>(R.id.tvAbout).parent as? LinearLayout)?.parent as? LinearLayout ?: return
        val button = TextView(this).apply {
            text = "课表备份助手"
            textSize = 13f
            setTextColor(0xFF6750A4.toInt())
            setPadding(12, 10, 12, 10)
            setBackgroundResource(R.drawable.chip_action)
            setOnClickListener {
                startActivity(Intent().setClassName(this@MainActivity, "$packageName.BackupActivity"))
            }
        }
        header.addView(button)
    }
    /**
     * 解析深链：appwidget://course/{action}
     * 这个方法是 C6"深度链接"的落点——组件点击、快捷方式、adb / 浏览器都能走到同一套分发。
     */
    private fun handleDeepLink(intent: Intent?) {
        val uri = intent?.data ?: return
        if (uri.scheme != WidgetIntents.SCHEME || uri.host != WidgetIntents.HOST) return
        when (uri.pathSegments.firstOrNull()) {
            "settings" -> startActivity(Intent(this, SettingsActivity::class.java))
            "add" -> showAddDialog()
            "import" -> pickFile()
            null -> Unit
            else -> showDeepLinkHint(uri.pathSegments.first())
        }
    }

    /** 组件点击进来时，用一句 Toast 把"它想让你看的信息"直接给出来 */
    private fun showDeepLinkHint(action: String) {
        lifecycleScope.launch {
            val courses = withContext(Dispatchers.IO) { CourseRepository(this@MainActivity).getAll() }
            val week = CurrentWeekStore.get(this@MainActivity)
            val today = ScheduleEngine.todayWeekday()
            val now = Calendar.getInstance()
            val msg = when (action) {
                "today" -> {
                    val list = ScheduleEngine.coursesToday(courses, week, today)
                    if (list.isEmpty()) "今天（第 ${week} 周 周${today}）没有课"
                    else "今天有 ${list.size} 节课：" + list.joinToString("｜") {
                        "${it.name} ${SlotTime.range(it.startSlot, it.endSlot)}"
                    }
                }
                "next" -> {
                    val ongoing = ScheduleEngine.ongoingCourse(courses, week, today, now)
                    val upcoming = ScheduleEngine.upcomingClass(courses, week, now)
                    when {
                        ongoing != null ->
                            "正在上：${ongoing.name}｜${ongoing.location.ifBlank { "地点待定" }}"
                        upcoming != null ->
                            "下一节：${upcoming.course.name}｜${SlotTime.range(upcoming.course.startSlot, upcoming.course.endSlot)}｜${upcoming.course.location.ifBlank { "地点待定" }}"
                        else -> "今天后面没有课了"
                    }
                }
                "week" -> {
                    val (c, s) = ScheduleEngine.weekStats(courses, week)
                    "第 $week 周共 $c 门课、$s 节课"
                }
                "progress" -> {
                    val (d, t) = ScheduleEngine.weekProgress(courses, week)
                    "本周已上 $d / $t 节"
                }
                else -> "已打开课程表"
            }
            Toast.makeText(this@MainActivity, msg, Toast.LENGTH_LONG).show()
        }
    }

    /**
     * C6"快捷方式"的动态部分：长按桌面图标，第一项永远显示"下一节/上课中"的实时课程。
     * 课程数据一变（列表刷新时）就重新推送，属于 ShortcutManager 动态快捷方式。
     */
    private fun pushDynamicShortcuts(courses: List<Course>) {
        try {
            val sm = getSystemService(ShortcutManager::class.java) ?: return
            val week = CurrentWeekStore.get(this)
            val today = ScheduleEngine.todayWeekday()
            val now = Calendar.getInstance()
            val ongoing = ScheduleEngine.ongoingCourse(courses, week, today, now)
            val upcoming = ScheduleEngine.upcomingClass(courses, week, now)
            val target = ongoing ?: upcoming?.course
            val shortLabel: String
            val longLabel: String
            if (target == null) {
                shortLabel = "今天没课"
                longLabel = "今天没有待上的课，点开查看整周课表"
            } else {
                val prefix = if (ongoing != null) "上课中" else "下一节"
                shortLabel = "$prefix${target.name}".take(10)
                longLabel = "$prefix ${target.name}｜${SlotTime.range(target.startSlot, target.endSlot)}｜${target.location.ifBlank { "地点待定" }}"
            }
            val intent = Intent(Intent.ACTION_VIEW, WidgetIntents.uri("next")).setPackage(packageName)
            val info = ShortcutInfo.Builder(this, "shortcut_next")
                .setShortLabel(shortLabel)
                .setLongLabel(longLabel)
                .setIcon(Icon.createWithResource(this, R.drawable.ic_shortcut_today))
                .setIntent(intent)
                .build()
            sm.setDynamicShortcuts(listOf(info))
        } catch (e: Exception) {
            // 快捷方式属于增强项，推送失败不影响录课和小组件
        }
    }

    /** 添加课程对话框（完整字段） */
    private fun showAddDialog() {
        val wrap = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(48, 16, 48, 0)
        }
        val etName = EditText(this).apply { hint = "课程名（如：物联网传感）" }
        val etWeekday = EditText(this).apply {
            hint = "星期几（1=周一 … 7=周日）"; inputType = InputType.TYPE_CLASS_NUMBER
        }
        val etStart = EditText(this).apply {
            hint = "第几节开始（1-10）"; inputType = InputType.TYPE_CLASS_NUMBER
        }
        val etEnd = EditText(this).apply {
            hint = "第几节结束（如 4）"; inputType = InputType.TYPE_CLASS_NUMBER
        }
        val etLocation = EditText(this).apply { hint = "教室（如：学楼10楼503，选填）" }
        val etTeacher = EditText(this).apply { hint = "教师（选填）" }
        val etWeeks = EditText(this).apply {
            hint = "起止周（如 1-16，默认整学期）"; inputType = InputType.TYPE_CLASS_NUMBER
        }

        val radioEvery = RadioButton(this).apply { text = "每周" }
        val radioOdd = RadioButton(this).apply { text = "单周" }
        val radioEven = RadioButton(this).apply { text = "双周" }
        val weekGroup = RadioGroup(this).apply {
            orientation = RadioGroup.HORIZONTAL
            addView(radioEvery)
            addView(radioOdd)
            addView(radioEven)
            check(radioEvery.id)
        }

        wrap.addView(etName); wrap.addView(etWeekday)
        wrap.addView(etStart); wrap.addView(etEnd)
        wrap.addView(etLocation); wrap.addView(etTeacher); wrap.addView(etWeeks)
        wrap.addView(weekGroup)

        AlertDialog.Builder(this)
            .setTitle("加一门课")
            .setView(wrap)
            .setPositiveButton("保存") { _, _ ->
                val name = etName.text.toString().trim()
                val weekday = etWeekday.text.toString().toIntOrNull()
                val start = etStart.text.toString().toIntOrNull()
                val end = etEnd.text.toString().toIntOrNull() ?: start
                val location = etLocation.text.toString().trim()
                val teacher = etTeacher.text.toString().trim()
                val (startWeek, endWeek) = parseWeeks(etWeeks.text.toString().trim())
                val oddEven = when (weekGroup.checkedRadioButtonId) {
                    radioOdd.id -> 1
                    radioEven.id -> 2
                    else -> 0
                }

                if (name.isEmpty() || weekday == null || weekday !in 1..7 ||
                    start == null || start !in 1..10 || end == null || end !in start..10
                ) {
                    Toast.makeText(this, "请把课程名、星期、节次填对", Toast.LENGTH_SHORT).show()
                    return@setPositiveButton
                }
                lifecycleScope.launch {
                    val colorIndex = withContext(Dispatchers.IO) {
                        CourseRepository(this@MainActivity).getAll().size
                    } % ThemePalette.courseColors.size
                    withContext(Dispatchers.IO) {
                        CourseRepository(this@MainActivity).insert(
                            Course(
                                name = name,
                                teacher = teacher,
                                location = location,
                                weekday = weekday,
                                startSlot = start,
                                endSlot = end,
                                startWeek = startWeek,
                                endWeek = endWeek,
                                oddEven = oddEven,
                                colorIndex = colorIndex
                            )
                        )
                    }
                    viewModel.refresh()
                    WidgetRefreshHelper.refresh(this@MainActivity)
                    Toast.makeText(this@MainActivity, "已添加，桌面小组件已刷新", Toast.LENGTH_SHORT).show()
                }
            }
            .setNegativeButton("取消", null)
            .show()
    }

    /** 解析 "1-16" / "3~18" 起止周，默认整学期 */
    private fun parseWeeks(input: String): Pair<Int, Int> {
        val p = input.split(Regex("[-~至]"))
        val start = p.getOrNull(0)?.toIntOrNull() ?: 1
        val end = p.getOrNull(1)?.toIntOrNull() ?: 16
        return start.coerceIn(1, 20) to end.coerceIn(start, 20)
    }

    /** 选择课表文件（PDF / Word / CSV） */
    private fun pickFile() {
        filePicker.launch(
            arrayOf(
                "application/pdf",
                "application/vnd.openxmlformats-officedocument.wordprocessingml.document",
                "text/csv",
                "text/plain",
                "application/octet-stream"
            )
        )
    }

    /** 读取选中的文件，按格式解析；本地识别不出时再尝试云端归一化 */
    private fun importFile(uri: android.net.Uri) {
        lifecycleScope.launch {
            val readResult = runCatching {
                withContext(Dispatchers.IO) {
                    contentResolver.openInputStream(uri)?.use { input ->
                        val output = java.io.ByteArrayOutputStream()
                        val buffer = ByteArray(8192)
                        var total = 0
                        while (true) {
                            val count = input.read(buffer)
                            if (count < 0) break
                            total += count
                            if (total > 20 * 1024 * 1024) throw IllegalArgumentException("文件超过 20 MB")
                            output.write(buffer, 0, count)
                        }
                        output.toByteArray()
                    }
                }
            }
            val bytes = readResult.getOrNull()
            if (readResult.isFailure || bytes == null || bytes.isEmpty()) {
                Toast.makeText(this@MainActivity, "文件为空、读取失败或超过 20 MB", Toast.LENGTH_SHORT).show()
                return@launch
            }
            val type = detectExtension(bytes)
            var parsed = withContext(Dispatchers.IO) {
                try {
                    when (type) {
                        "pdf" -> PdfCourseParser.parse(bytes.inputStream())
                        else -> CourseFileParser.parse(type, bytes)
                    }
                } catch (e: Exception) {
                    emptyList()
                }
            }
            // 本地规则没识别出来，且不是 PDF 时，有大模型 key 就走云端归一化，失败保持空
            if (parsed.isEmpty() && type == "csv") {
                val raw = bytes.toString(Charsets.UTF_8)
                val ai = withContext(Dispatchers.IO) { AiCourseParser.normalize(raw) }
                if (!ai.isNullOrEmpty()) parsed = ai
            }
            if (parsed.isEmpty()) {
                Toast.makeText(this@MainActivity, "没有识别出课程，请手动添加", Toast.LENGTH_SHORT).show()
                return@launch
            }
            confirmImport(parsed)
        }
    }

    /** 按文件头判断类型：%PDF 开头是 PDF，PK 开头是 docx(zip)，其余按 CSV 文本处理 */
    private fun detectExtension(bytes: ByteArray): String {
        val head = bytes.take(4).joinToString("") {
            it.toInt().and(0xFF).toString(16).padStart(2, '0')
        }
        return when {
            head.startsWith("25504446") -> "pdf"
            head.startsWith("504b") -> "docx"
            else -> "csv"
        }
    }

    /** 通用导入确认：识别到一批课程，问用户是否导入（已存在的不重复导入） */
    private fun confirmImport(parsed: List<Course>) {
        AlertDialog.Builder(this@MainActivity)
            .setTitle("导入课表")
            .setMessage("识别到 ${parsed.size} 门课，确定导入吗？\n（已存在的不重复导入，识别不到的可手动添加）")
            .setPositiveButton("导入") { _, _ ->
                lifecycleScope.launch {
                    val result = runCatching {
                        withContext(Dispatchers.IO) { CourseRepository(this@MainActivity).merge(parsed) }
                    }
                    result.onSuccess { added ->
                        viewModel.refresh()
                        WidgetRefreshHelper.refresh(this@MainActivity)
                        Toast.makeText(this@MainActivity, "导入完成，新增 $added 门（重复课程已跳过）", Toast.LENGTH_SHORT).show()
                    }.onFailure {
                        Toast.makeText(this@MainActivity, "导入失败：${it.message ?: "课程文件或存储不可用"}", Toast.LENGTH_LONG).show()
                    }
                }
            }
            .setNegativeButton("取消", null)
            .show()
    }

    /** 分享当前课表：上传到云端，生成分享码给对方 */
    private fun shareSchedule() {
        val current = viewModel.courses.value
        if (current.isEmpty()) {
            Toast.makeText(this, "课表还是空的，先添加课程再分享", Toast.LENGTH_SHORT).show()
            return
        }
        val progress = AlertDialog.Builder(this).setMessage("正在上传课表…").show()
        lifecycleScope.launch {
            val result = runCatching { ShareRepository.upload(current) }
            progress.dismiss()
            result.onSuccess { code ->
                AlertDialog.Builder(this@MainActivity)
                    .setTitle("分享码")
                    .setMessage("把下面的码发给对方，对方在「码导入」里输入即可拉取课表：\n\n$code")
                    .setPositiveButton("复制") { _, _ ->
                        val cm = getSystemService(android.content.ClipboardManager::class.java)
                        cm?.setPrimaryClip(
                            android.content.ClipData.newPlainText("分享码", code)
                        )
                        Toast.makeText(this@MainActivity, "已复制分享码", Toast.LENGTH_SHORT).show()
                    }
                    .setNegativeButton("关闭", null)
                    .show()
            }.onFailure {
                Toast.makeText(this@MainActivity, "分享失败，请检查网络后重试", Toast.LENGTH_SHORT).show()
            }
        }
    }

    /** 凭分享码从云端拉取对方的课表 */
    private fun importByCode() {
        val et = EditText(this).apply { hint = "输入对方给的分享码" }
        val wrap = LinearLayout(this).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(48, 16, 48, 0)
            addView(et)
        }
        AlertDialog.Builder(this)
            .setTitle("输码导入")
            .setView(wrap)
            .setPositiveButton("导入") { _, _ ->
                val code = et.text.toString().trim()
                if (code.isEmpty()) return@setPositiveButton
                val progress = AlertDialog.Builder(this@MainActivity).setMessage("正在拉取课表…").show()
                lifecycleScope.launch {
                    val result = runCatching { ShareRepository.download(code) }
                    progress.dismiss()
                    result.onSuccess { parsed ->
                        if (parsed.isEmpty()) {
                            Toast.makeText(this@MainActivity, "没有取到课程", Toast.LENGTH_SHORT).show()
                            return@onSuccess
                        }
                        confirmImport(parsed)
                    }.onFailure {
                        Toast.makeText(this@MainActivity, "导入失败，请检查分享码或网络", Toast.LENGTH_SHORT).show()
                    }
                }
            }
            .setNegativeButton("取消", null)
            .show()
    }
}
