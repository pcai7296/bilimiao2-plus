package com.a10miaomiao.bilimiao.comm.entity.player

import kotlinx.serialization.Serializable

/**
 * x/player/v2 响应里与分段章节相关的字段。
 */
@Serializable
data class PlayerViewPointsData(
    val view_points: List<PlayerViewPoint> = emptyList(),
)

@Serializable
data class PlayerViewPoint(
    val type: Int = 0,
    val from: Long = 0L,
    val to: Long = 0L,
    val content: String = "",
)
