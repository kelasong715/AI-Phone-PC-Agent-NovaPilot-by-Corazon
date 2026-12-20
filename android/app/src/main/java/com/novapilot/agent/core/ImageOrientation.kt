package com.novapilot.agent.core

/** 由 EXIF Orientation（1..8）换算出的显示纠正方式，纯 Kotlin 便于 JVM 单测。 */
data class ImageOrientation(
    val rotationDegrees: Int,
    val flipHorizontal: Boolean
)

object ImageTransforms {
    val NORMAL = ImageOrientation(0, false)

    fun fromExifOrientation(orientation: Int): ImageOrientation = when (orientation) {
        2 -> ImageOrientation(0, true)      // 水平镜像
        3 -> ImageOrientation(180, false)   // 旋转 180°
        4 -> ImageOrientation(180, true)    // 垂直镜像 = 旋转 180° 后水平镜像
        5 -> ImageOrientation(90, true)     // 转置（沿主对角线镜像）
        6 -> ImageOrientation(90, false)    // 顺时针旋转 90°
        7 -> ImageOrientation(270, true)    // 反转置（沿副对角线镜像）
        8 -> ImageOrientation(270, false)   // 逆时针旋转 90°
        else -> NORMAL
    }
}