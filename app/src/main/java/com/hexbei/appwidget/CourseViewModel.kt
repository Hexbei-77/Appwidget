package com.hexbei.appwidget

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.hexbei.appwidget.data.Course
import com.hexbei.appwidget.data.CourseRepository
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch

class CourseViewModel(app: Application) : AndroidViewModel(app) {
    private val repo = CourseRepository(app)
    private val _courses = MutableStateFlow<List<Course>>(emptyList())
    val courses: StateFlow<List<Course>> = _courses.asStateFlow()
    private val _loadError = MutableStateFlow<String?>(null)
    val loadError: StateFlow<String?> = _loadError.asStateFlow()

    init { refresh() }

    fun refresh() {
        viewModelScope.launch {
            runCatching { repo.getAll() }
                .onSuccess { _courses.value = it; _loadError.value = null }
                .onFailure { _loadError.value = it.message ?: "课程数据读取失败" }
        }
    }

    fun delete(id: Long) {
        viewModelScope.launch {
            runCatching { repo.delete(id) }.onSuccess { refresh() }
                .onFailure { _loadError.value = it.message ?: "课程删除失败" }
        }
    }

    suspend fun getById(id: Long): Course? = repo.getById(id)
}
