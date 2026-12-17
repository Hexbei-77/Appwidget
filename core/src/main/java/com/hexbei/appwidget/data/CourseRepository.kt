package com.hexbei.appwidget.data

import android.content.Context
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import org.json.JSONArray
import java.io.File
import java.io.FileOutputStream
import java.io.IOException
import java.nio.file.Files
import java.nio.file.StandardCopyOption

/** App-private JSON store. All read/modify/write operations are serialized and writes are atomic. */
class CourseRepository(context: Context) : CourseDao {

    private val file = File(context.filesDir, FILE_NAME)

    override suspend fun getAll(): List<Course> = withContext(Dispatchers.IO) {
        mutex.withLock { readAll() }
    }

    override suspend fun getById(id: Long): Course? = withContext(Dispatchers.IO) {
        mutex.withLock { readAll().firstOrNull { it.id == id } }
    }

    override suspend fun insert(course: Course): Long = withContext(Dispatchers.IO) {
        mutex.withLock {
            requireValid(course)
            val list = readAll().toMutableList()
            val newId = (list.maxOfOrNull { it.id } ?: 0L) + 1L
            if (newId <= 0L) throw IOException("课程编号已超出范围")
            list.add(course.copy(id = newId))
            writeAll(list)
            newId
        }
    }

    override suspend fun update(course: Course) = withContext(Dispatchers.IO) {
        mutex.withLock {
            requireValid(course)
            val list = readAll().toMutableList()
            val idx = list.indexOfFirst { it.id == course.id }
            if (idx >= 0) {
                list[idx] = course
                writeAll(list)
            }
        }
    }

    override suspend fun delete(id: Long) = withContext(Dispatchers.IO) {
        mutex.withLock {
            val list = readAll()
            if (list.any { it.id == id }) writeAll(list.filterNot { it.id == id })
        }
    }

    /** Merge courses by schedule identity; incoming IDs are ignored and freshly allocated. */
    suspend fun merge(incoming: List<Course>): Int = withContext(Dispatchers.IO) {
        mutex.withLock {
            if (incoming.size > MAX_COURSES) throw IOException("课程数量超出上限")
            incoming.forEach(::requireValid)
            val current = readAll().toMutableList()
            val keys = current.mapTo(mutableSetOf()) { it.identityKey() }
            var nextId = (current.maxOfOrNull { it.id } ?: 0L) + 1L
            var added = 0
            for (course in incoming) {
                if (keys.add(course.identityKey())) {
                    if (nextId <= 0L) throw IOException("课程编号已超出范围")
                    current.add(course.copy(id = nextId++))
                    added++
                }
            }
            if (added > 0) writeAll(current)
            added
        }
    }

    private fun readAll(): List<Course> {
        if (!file.exists()) return emptyList()
        try {
            val arr = JSONArray(file.readText(Charsets.UTF_8))
            if (arr.length() > MAX_COURSES) throw IOException("课程文件中的课程数量超出上限")
            return (0 until arr.length()).map { index ->
                val value = arr.optJSONObject(index) ?: throw IOException("课程文件格式无效")
                val course = try { Course.fromJson(value) } catch (e: Exception) {
                    throw IOException("课程文件格式无效", e)
                }
                requireValid(course)
                course
            }
        } catch (e: IOException) {
            throw e
        } catch (e: Exception) {
            throw IOException("课程文件已损坏，原文件已保留", e)
        }
    }

    private fun writeAll(list: List<Course>) {
        if (list.size > MAX_COURSES) throw IOException("课程数量超出上限")
        val parent = file.parentFile ?: throw IOException("课程存储目录不可用")
        if (!parent.exists() && !parent.mkdirs()) throw IOException("无法创建课程存储目录")
        val tmp = File(parent, "$FILE_NAME.tmp")
        val arr = JSONArray()
        list.sortedBy { it.id }.forEach { arr.put(it.toJson()) }
        try {
            FileOutputStream(tmp).use { stream ->
                stream.write(arr.toString().toByteArray(Charsets.UTF_8))
                stream.fd.sync()
            }
            try {
                Files.move(tmp.toPath(), file.toPath(), StandardCopyOption.ATOMIC_MOVE, StandardCopyOption.REPLACE_EXISTING)
            } catch (_: java.nio.file.AtomicMoveNotSupportedException) {
                Files.move(tmp.toPath(), file.toPath(), StandardCopyOption.REPLACE_EXISTING)
            }
        } catch (e: Exception) {
            tmp.delete()
            throw IOException("保存课程失败，原文件已保留", e)
        }
    }

    private fun requireValid(course: Course) {
        if (course.name.isBlank() || course.name.length > 120 || course.teacher.length > 120 || course.location.length > 200 || course.note.length > 2000 ||
            course.weekday !in 1..7 || course.startSlot !in 1..10 || course.endSlot !in course.startSlot..10 ||
            course.startWeek !in 1..20 || course.endWeek !in course.startWeek..20 || course.oddEven !in 0..2 || course.colorIndex !in 0..7
        ) throw IOException("课程字段无效或超出范围")
    }

    private fun Course.identityKey(): String = listOf(
        name.trim().lowercase(), weekday, startSlot, endSlot, startWeek, endWeek, oddEven
    ).joinToString("|")

    companion object {
        private const val FILE_NAME = "courses.json"
        private const val MAX_COURSES = 500
        private val mutex = Mutex()
    }
}
