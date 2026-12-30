package com.smartcompose.coach

enum class PhotoScene(val displayName: String) {
    AUTO("自动识别"),
    PORTRAIT("家人单人像"),
    TRAVEL_PERSON("旅游人景合一"),
    ARCHITECTURE("建筑古镇"),
    LANDSCAPE("纯自然风景"),
    FOOD("聚餐美食"),
    KIDS("抓拍小朋友"),
    NIGHT_PORTRAIT("夜景人像")
}

enum class GridStyle {
    THIRDS,
    SYMMETRY,
    FLATLAY
}

enum class CoachStatus {
    GOOD,
    WARN,
    BAD
}

data class CoachState(
    val selectedMode: PhotoScene = PhotoScene.AUTO,
    val activeScene: PhotoScene = PhotoScene.PORTRAIT,
    val primaryTip: String = "对准拍摄画面，正在智能分析构图...",
    val vibeTip: String = "",
    val status: CoachStatus = CoachStatus.WARN,
    val score: Int = 72,
    val rollDeg: Float = 0f,
    val pitchDeg: Float = 0f,
    val hasSubject: Boolean = false,
    val subjectX: Float = 0.5f,
    val subjectY: Float = 0.45f,
    val targetX: Float = 0.333f,
    val targetY: Float = 0.38f,
    val gridStyle: GridStyle = GridStyle.THIRDS,
    val aiVisionActive: Boolean = false
)
