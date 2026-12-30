package com.smartcompose.coach

import android.graphics.Bitmap
import android.graphics.Color
import com.google.mlkit.vision.common.InputImage
import com.google.mlkit.vision.face.Face
import com.google.mlkit.vision.face.FaceDetection
import com.google.mlkit.vision.face.FaceDetectorOptions
import kotlin.math.abs
import kotlin.math.hypot
import kotlin.math.max
import kotlin.math.min
import kotlin.math.roundToInt

class SceneAnalyzer {

    private val faceDetector = FaceDetection.getClient(
        FaceDetectorOptions.Builder()
            .setPerformanceMode(FaceDetectorOptions.PERFORMANCE_MODE_FAST)
            .setMinFaceSize(0.05f)
            .build()
    )

    private var prevFaceX: Float? = null
    private var prevFaceY: Float? = null
    private var lastFrameTs: Long = 0L

    data class FrameMetrics(
        val avgLum: Float,
        val highlightPct: Float,
        val darkPct: Float,
        val topLum: Float,
        val centerLum: Float,
        val skyRichness: Float,
        val groundRichness: Float,
        val verticalEdgeRatio: Float
    )

    fun analyzeFrame(
        bitmap: Bitmap,
        selectedMode: PhotoScene,
        rollDeg: Float,
        pitchDeg: Float,
        onResult: (CoachState) -> Unit
    ) {
        val metrics = computeFastMetrics(bitmap)
        val inputImage = InputImage.fromBitmap(bitmap, 0)
        val w = bitmap.width.toFloat().coerceAtLeast(1f)
        val h = bitmap.height.toFloat().coerceAtLeast(1f)

        faceDetector.process(inputImage)
            .addOnSuccessListener { faces ->
                val state = evaluate(
                    faces = faces,
                    imgW = w,
                    imgH = h,
                    metrics = metrics,
                    selectedMode = selectedMode,
                    rollDeg = rollDeg,
                    pitchDeg = pitchDeg,
                    aiVisionActive = true
                )
                onResult(state)
            }
            .addOnFailureListener {
                val state = evaluate(
                    faces = emptyList(),
                    imgW = w,
                    imgH = h,
                    metrics = metrics,
                    selectedMode = selectedMode,
                    rollDeg = rollDeg,
                    pitchDeg = pitchDeg,
                    aiVisionActive = true
                )
                onResult(state)
            }
    }

    fun evaluateSensorOnly(
        selectedMode: PhotoScene,
        rollDeg: Float,
        pitchDeg: Float
    ): CoachState {
        val scene = when {
            selectedMode != PhotoScene.AUTO -> selectedMode
            pitchDeg < -45f -> PhotoScene.FOOD
            else -> PhotoScene.PORTRAIT
        }

        val absRoll = abs(rollDeg)
        val gridStyle = when (scene) {
            PhotoScene.ARCHITECTURE -> GridStyle.SYMMETRY
            PhotoScene.FOOD -> GridStyle.FLATLAY
            else -> GridStyle.THIRDS
        }

        var tip = "水平与机位很稳，可以构图按快门"
        var status = CoachStatus.GOOD
        var score = 92

        if (scene == PhotoScene.FOOD) {
            if (pitchDeg < -78f) {
                tip = "已进入 90° 垂直俯拍 · 适合拍一桌美食"
                status = CoachStatus.GOOD
                score = 94
            } else if (pitchDeg in -58f..-32f) {
                tip = "45° 斜拍角度刚好 · 建议切 2x 拍单道菜特写"
                status = CoachStatus.GOOD
                score = 90
            } else {
                tip = "角度不上不下 · 要么端平 90° 拍全桌，要么压到 45° 拍特写"
                status = CoachStatus.WARN
                score = 72
            }
        } else if (absRoll > 2.0f) {
            tip = if (rollDeg > 0) {
                "画面向右歪了 ${String.format("%.1f", absRoll)}° · 逆时针放平手机"
            } else {
                "画面向左歪了 ${String.format("%.1f", absRoll)}° · 顺时针放平手机"
            }
            status = if (absRoll > 5f) CoachStatus.BAD else CoachStatus.WARN
            score = (95 - absRoll * 8).roundToInt().coerceIn(35, 85)
        } else if (scene in listOf(PhotoScene.PORTRAIT, PhotoScene.TRAVEL_PERSON, PhotoScene.KIDS) && pitchDeg < -6f) {
            tip = if (scene == PhotoScene.KIDS) {
                "机位偏高 · 蹲下来和小朋友眼睛齐平，拍出来更可爱"
            } else {
                "正在俯拍（${abs(pitchDeg).roundToInt()}°）· 手机放低到胸口高度防显矮"
            }
            status = CoachStatus.WARN
            score = 74
        }

        val vibe = defaultVibeTip(scene)
        return CoachState(
            selectedMode = selectedMode,
            activeScene = scene,
            primaryTip = tip,
            vibeTip = vibe,
            status = status,
            score = score,
            rollDeg = rollDeg,
            pitchDeg = pitchDeg,
            hasSubject = false,
            gridStyle = gridStyle,
            aiVisionActive = false
        )
    }

    private fun evaluate(
        faces: List<Face>,
        imgW: Float,
        imgH: Float,
        metrics: FrameMetrics,
        selectedMode: PhotoScene,
        rollDeg: Float,
        pitchDeg: Float,
        aiVisionActive: Boolean
    ): CoachState {
        // Pick primary face (largest)
        val mainFace = faces.maxByOrNull { it.boundingBox.width() * it.boundingBox.height() }
        val hasFace = mainFace != null
        val faceCx = if (mainFace != null) mainFace.boundingBox.centerX() / imgW else 0.5f
        val faceCy = if (mainFace != null) mainFace.boundingBox.centerY() / imgH else 0.45f
        val faceH = if (mainFace != null) mainFace.boundingBox.height() / imgH else 0f
        val faceTop = if (mainFace != null) mainFace.boundingBox.top / imgH else 0.2f
        val headYaw = mainFace?.headEulerAngleY ?: 0f // > 0 looking left on screen, < 0 looking right

        // Track subject motion speed (useful for detecting active kids)
        val now = System.currentTimeMillis()
        var motionSpeed = 0f
        if (hasFace && prevFaceX != null && prevFaceY != null && lastFrameTs > 0L) {
            val dt = ((now - lastFrameTs) / 1000f).coerceAtLeast(0.1f)
            motionSpeed = hypot(faceCx - prevFaceX!!, faceCy - prevFaceY!!) / dt
        }
        if (hasFace) {
            prevFaceX = faceCx
            prevFaceY = faceCy
            lastFrameTs = now
        }

        // 1. Auto-detect scene among our 7 pro-photographer scenes
        val isNight = metrics.avgLum < 76f || (metrics.darkPct > 0.55f && metrics.highlightPct > 0.02f)
        val scene = if (selectedMode != PhotoScene.AUTO) {
            selectedMode
        } else {
            when {
                pitchDeg < -45f && !hasFace -> PhotoScene.FOOD
                hasFace && isNight -> PhotoScene.NIGHT_PORTRAIT
                hasFace && (motionSpeed > 0.18f || (faceCy > 0.58f && faceH < 0.16f && pitchDeg < -8f)) -> PhotoScene.KIDS
                hasFace && faceH < 0.13f -> PhotoScene.TRAVEL_PERSON
                hasFace -> PhotoScene.PORTRAIT
                metrics.verticalEdgeRatio > 1.38f -> PhotoScene.ARCHITECTURE
                else -> PhotoScene.LANDSCAPE
            }
        }

        val gridStyle = when (scene) {
            PhotoScene.ARCHITECTURE -> GridStyle.SYMMETRY
            PhotoScene.FOOD -> GridStyle.FLATLAY
            else -> GridStyle.THIRDS
        }

        // 2. Compute ideal target coordinates based on scene + face gaze direction (lead room!)
        var targetX = 0.5f
        var targetY = 0.36f
        when (scene) {
            PhotoScene.PORTRAIT, PhotoScene.NIGHT_PORTRAIT -> {
                targetX = when {
                    headYaw > 10f -> 0.64f  // Facing left -> put person on right third
                    headYaw < -10f -> 0.36f // Facing right -> put person on left third
                    else -> if (faceCx >= 0.5f) 0.62f else 0.38f
                }
                targetY = 0.34f
            }
            PhotoScene.TRAVEL_PERSON -> {
                targetX = if (faceCx < 0.5f) 0.333f else 0.667f
                targetY = 0.46f
            }
            PhotoScene.KIDS -> {
                targetX = if (faceCx < 0.5f) 0.36f else 0.64f
                targetY = 0.42f
            }
            PhotoScene.ARCHITECTURE -> {
                targetX = 0.5f
                targetY = 0.5f
            }
            PhotoScene.LANDSCAPE -> {
                targetX = 0.5f
                targetY = if (metrics.skyRichness >= metrics.groundRichness) 0.667f else 0.333f
            }
            PhotoScene.FOOD -> {
                targetX = 0.5f
                targetY = 0.5f
            }
            PhotoScene.AUTO -> {
                targetX = 0.5f
                targetY = 0.4f
            }
        }

        // 3. Single Highest-Priority Pro-Photographer Instruction (Lighting/Angle -> Cut Safety -> Framing -> Focal/EV)
        val absRoll = abs(rollDeg)
        val isBacklit = (metrics.topLum - metrics.centerLum) > 55f && metrics.centerLum < 98f
        val isHarshBright = metrics.highlightPct > 0.14f || metrics.avgLum > 175f

        var primaryTip = "构图与光影都很棒！稳住按快门"
        var status = CoachStatus.GOOD
        var vibeTip = defaultVibeTip(scene)

        when (scene) {
            PhotoScene.FOOD -> {
                when {
                    pitchDeg < -78f -> {
                        primaryTip = "90° 垂直俯拍已对齐 · 适合拍全桌美食"
                        status = CoachStatus.GOOD
                    }
                    pitchDeg in -58f..-32f -> {
                        primaryTip = "45° 立体视角很赞 · 切 2x 拍单道菜更有质感"
                        status = CoachStatus.GOOD
                    }
                    else -> {
                        primaryTip = "角度偏尴 · 端平 90° 拍全桌，或压低 45° 切 2x 拍特写"
                        status = CoachStatus.WARN
                    }
                }
            }

            PhotoScene.NIGHT_PORTRAIT -> {
                when {
                    absRoll > 2.5f -> {
                        primaryTip = if (rollDeg > 0) "画面歪了 ${String.format("%.1f", absRoll)}° · 逆时针放平" else "画面歪了 ${String.format("%.1f", absRoll)}° · 顺时针放平"
                        status = CoachStatus.WARN
                    }
                    metrics.centerLum < 52f -> {
                        primaryTip = "人脸偏暗 · 让家人面对路灯或橱窗借光，别开直闪"
                        status = CoachStatus.BAD
                    }
                    metrics.highlightPct > 0.08f -> {
                        primaryTip = "背景灯牌略过曝 · 点屏幕把小太阳往下拉暗一点"
                        status = CoachStatus.WARN
                    }
                    hasFace && faceTop < 0.08f -> {
                        primaryTip = "头顶太贴边 · 镜头微抬或退后半步"
                        status = CoachStatus.BAD
                    }
                    else -> {
                        primaryTip = "夜景光线刚好 · 优先用 1x/2x，按快门后稳住 1~2 秒"
                        status = CoachStatus.GOOD
                    }
                }
            }

            PhotoScene.KIDS -> {
                when {
                    pitchDeg < -8f -> {
                        primaryTip = "机位偏高 · 蹲下来和小朋友眼睛齐平，画面立刻生动"
                        status = CoachStatus.WARN
                    }
                    absRoll > 3.5f -> {
                        primaryTip = "手机拿歪了 · 稍微放平，长按快门连拍抓动态"
                        status = CoachStatus.WARN
                    }
                    hasFace && (faceCx < 0.14f || faceCx > 0.86f || faceTop < 0.06f) -> {
                        primaryTip = "快出画了 · 在小朋友移动方向前方多留出空间"
                        status = CoachStatus.BAD
                    }
                    else -> {
                        primaryTip = "视角很棒！建议开动态照片或连拍抓自然瞬间"
                        status = CoachStatus.GOOD
                    }
                }
            }

            PhotoScene.ARCHITECTURE -> {
                when {
                    absRoll > 1.6f -> {
                        primaryTip = if (rollDeg > 0) "建筑向右歪了 ${String.format("%.1f", absRoll)}° · 务必放平" else "建筑向左歪了 ${String.format("%.1f", absRoll)}° · 务必放平"
                        status = CoachStatus.BAD
                    }
                    isHarshBright -> {
                        primaryTip = "天空高光偏刺眼 · 下拉小太阳曝光压暗更有建筑质感"
                        status = CoachStatus.WARN
                    }
                    else -> {
                        primaryTip = "中轴线横平竖直 · 构图非常大气，可以按快门"
                        status = CoachStatus.GOOD
                    }
                }
            }

            PhotoScene.LANDSCAPE -> {
                when {
                    absRoll > 1.8f -> {
                        primaryTip = if (rollDeg > 0) "地平线向右歪了 ${String.format("%.1f", absRoll)}° · 放平手机" else "地平线向左歪了 ${String.format("%.1f", absRoll)}° · 放平手机"
                        status = CoachStatus.BAD
                    }
                    isHarshBright -> {
                        primaryTip = "画面偏亮发灰 · 下拉小太阳曝光留住云层与色彩层次"
                        status = CoachStatus.WARN
                    }
                    metrics.skyRichness >= metrics.groundRichness * 1.12f -> {
                        primaryTip = "天空云彩很有层次 · 镜头微抬，把地平线压到下三分线"
                        status = CoachStatus.GOOD
                    }
                    else -> {
                        primaryTip = "前景/地面更出彩 · 镜头略压，把地平线抬到上三分线"
                        status = CoachStatus.GOOD
                    }
                }
            }

            PhotoScene.PORTRAIT, PhotoScene.TRAVEL_PERSON, PhotoScene.AUTO -> {
                val dist = hypot(faceCx - targetX, faceCy - targetY)
                when {
                    absRoll > 2.2f -> {
                        primaryTip = if (rollDeg > 0) "画面向右歪了 ${String.format("%.1f", absRoll)}° · 逆时针放平" else "画面向左歪了 ${String.format("%.1f", absRoll)}° · 顺时针放平"
                        status = if (absRoll > 5f) CoachStatus.BAD else CoachStatus.WARN
                    }
                    pitchDeg < -6f -> {
                        primaryTip = "正在俯拍（${abs(pitchDeg).roundToInt()}°）· 手机放低到胸/腰部防显矮"
                        status = CoachStatus.WARN
                    }
                    isBacklit -> {
                        primaryTip = "检测到逆光人脸偏暗 · 建议转身顺光，或拉暗拍剪影"
                        status = CoachStatus.WARN
                        vibeTip = "氛围灵感：顺势拉暗曝光拍侧身剪影也很有大片感"
                    }
                    hasFace && faceTop < 0.06f -> {
                        primaryTip = "头顶太贴边快被切 · 镜头微抬或退后半步"
                        status = CoachStatus.BAD
                    }
                    hasFace && dist > 0.14f -> {
                        primaryTip = if (faceCx > targetX) {
                            "人物偏右 · 手机向右微移，把人放进三分绿框"
                        } else {
                            "人物偏左 · 手机向左微移，把人放进三分绿框"
                        }
                        status = CoachStatus.WARN
                    }
                    isHarshBright -> {
                        primaryTip = "光线偏硬/过亮 · 进树荫或下拉小太阳曝光更有相机质感"
                        status = CoachStatus.WARN
                    }
                    scene == PhotoScene.PORTRAIT -> {
                        primaryTip = "构图很棒！建议切三星 2x/3x 长焦拍人更有单反压缩感"
                        status = CoachStatus.GOOD
                    }
                    else -> {
                        primaryTip = "人景比例很舒服！保持水平直接按快门"
                        status = CoachStatus.GOOD
                    }
                }
            }
        }

        // Compute clean 0-100 score
        val levelPart = max(0f, 100f - absRoll * 10f)
        val posPart = if (hasFace) max(30f, 100f - hypot(faceCx - targetX, faceCy - targetY) * 180f) else 88f
        val pitchPart = if (scene == PhotoScene.FOOD) 90f else max(40f, 100f - max(0f, -pitchDeg - 3f) * 5f)
        val lightPart = if (isBacklit || isHarshBright) 72f else 95f
        val score = (levelPart * 0.30f + posPart * 0.30f + pitchPart * 0.20f + lightPart * 0.20f)
            .roundToInt().coerceIn(40, 99)

        return CoachState(
            selectedMode = selectedMode,
            activeScene = scene,
            primaryTip = primaryTip,
            vibeTip = vibeTip,
            status = status,
            score = score,
            rollDeg = rollDeg,
            pitchDeg = pitchDeg,
            hasSubject = hasFace,
            subjectX = faceCx,
            subjectY = faceCy,
            targetX = targetX,
            targetY = targetY,
            gridStyle = gridStyle,
            aiVisionActive = aiVisionActive
        )
    }

    private fun defaultVibeTip(scene: PhotoScene): String = when (scene) {
        PhotoScene.PORTRAIT -> "建议：切 2x/3x 长焦退两步，避开头顶后方杂物"
        PhotoScene.TRAVEL_PERSON -> "姿势灵感：让家人侧身看风景或往前走两步抓拍，比直视更自然"
        PhotoScene.ARCHITECTURE -> "技巧：对齐建筑中轴线，切 1x 或超广角更有气势"
        PhotoScene.LANDSCAPE -> "技巧：下拉一点小太阳曝光，保留云层与色彩层次"
        PhotoScene.FOOD -> "技巧：清理桌边纸巾杂物，只保留主角餐盘"
        PhotoScene.KIDS -> "抓拍灵感：别喊看镜头，轻声叫名字抓拍回头或玩耍瞬间"
        PhotoScene.NIGHT_PORTRAIT -> "夜景灵感：人物离背景灯牌远一点，更容易拍出柔和光斑"
        PhotoScene.AUTO -> ""
    }

    private fun computeFastMetrics(bitmap: Bitmap): FrameMetrics {
        val w = bitmap.width
        val h = bitmap.height
        val pixels = IntArray(w * h)
        bitmap.getPixels(pixels, 0, w, 0, 0, w, h)

        var sumLum = 0f
        var hiCount = 0
        var darkCount = 0
        var topSum = 0f
        var topN = 0
        var centerSum = 0f
        var centerN = 0
        var skyEdge = 0f
        var groundEdge = 0f
        var vertEdge = 0f
        var horizEdge = 0f

        val step = 2
        var sampled = 0
        for (y in step until h - step step step) {
            for (x in step until w - step step step) {
                val c = pixels[y * w + x]
                val lum = 0.299f * Color.red(c) + 0.587f * Color.green(c) + 0.114f * Color.blue(c)
                sumLum += lum
                sampled++
                if (lum > 232f) hiCount++
                if (lum < 48f) darkCount++
                if (y < h * 0.30f) { topSum += lum; topN++ }
                if (x > w * 0.28f && x < w * 0.72f && y > h * 0.25f && y < h * 0.72f) {
                    centerSum += lum; centerN++
                }

                val cRight = pixels[y * w + (x + step)]
                val cDown = pixels[(y + step) * w + x]
                val lumR = 0.299f * Color.red(cRight) + 0.587f * Color.green(cRight) + 0.114f * Color.blue(cRight)
                val lumD = 0.299f * Color.red(cDown) + 0.587f * Color.green(cDown) + 0.114f * Color.blue(cDown)
                val gx = abs(lum - lumR)
                val gy = abs(lum - lumD)
                vertEdge += gx
                horizEdge += gy
                if (y < h * 0.40f) skyEdge += (gx + gy) else if (y > h * 0.60f) groundEdge += (gx + gy)
            }
        }

        val n = sampled.coerceAtLeast(1).toFloat()
        return FrameMetrics(
            avgLum = sumLum / n,
            highlightPct = hiCount / n,
            darkPct = darkCount / n,
            topLum = topSum / topN.coerceAtLeast(1),
            centerLum = centerSum / centerN.coerceAtLeast(1),
            skyRichness = skyEdge / n,
            groundRichness = groundEdge / n,
            verticalEdgeRatio = vertEdge / horizEdge.coerceAtLeast(1f)
        )
    }

    fun close() {
        faceDetector.close()
    }
}
