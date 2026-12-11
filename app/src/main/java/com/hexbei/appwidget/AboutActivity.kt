package com.hexbei.appwidget

import android.os.Bundle
import androidx.appcompat.app.AppCompatActivity

/**
 * 关于页：一句话介绍 App 功能和使用方法。
 * 凑齐"列表 / 详情 / 设置 / 关于"四个界面，满足课程设计指南的界面数量要求。
 */
class AboutActivity : AppCompatActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(R.layout.activity_about)
        title = "关于"
    }
}
