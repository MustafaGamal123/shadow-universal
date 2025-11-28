package com.example.my_project

data class PortraitConfig(
    val backgroundStartColor: Int,
    val backgroundEndColor: Int,
    val blurRadius: Float = 15f,
    val confidenceThreshold: Float = 0.5f,
    val smoothEdges: Boolean = true,
    val shadowIntensity: Float = 0.5f,
    val shadowBlur: Float = 20f,
    val shadowOffsetX: Float = 10f,
    val shadowOffsetY: Float = 10f
)
