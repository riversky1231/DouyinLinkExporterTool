package com.douyin.linkexporter

enum class WorkType {
    VIDEO,
    IMAGE
}

data class WorkItem(
    val id: String,
    val type: WorkType,
    val shareUrl: String
)
