package com.niklink.d5300.editor

import android.content.ContentValues
import android.content.Context
import android.graphics.Bitmap
import android.graphics.BitmapFactory
import android.graphics.Matrix
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.provider.MediaStore
import androidx.exifinterface.media.ExifInterface
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlin.math.max
import kotlin.math.min
import kotlin.math.pow
import kotlin.math.roundToInt

enum class EditPreset(val label: String, val shortDesc: String, val isAi: Boolean = false) {
    AI_AUTO("ادیت هوش مصنوعی", "تشخیص خودکار نور، رنگ و شفافیت", true),
    ORIGINAL("اصلی", "بدون تغییر"),
    HDR("HDR", "کنتراست و جزئیات دراماتیک"),
    VIVID("رنگ زنده", "شارپ و چشم‌نواز"),
    CINEMATIC("سینمایی", "سایه سرد و نور گرم"),
    WARM_SUNSET("غروب گرم", "طلایی و لطیف"),
    VINTAGE("وینتیج", "حس فیلم کلاسیک"),
    BW("سیاه و سفید", "مونوکروم پرکنتراست"),
}

data class EditAdjustments(
    val brightness: Float = 0f,
    val contrast: Float = 0f,
    val saturation: Float = 0f,
    val warmth: Float = 0f,
    val clarity: Float = 0f,
    val shadows: Float = 0f,
    val highlights: Float = 0f,
    val vignette: Float = 0f,
    val bwAmount: Float = 0f,
    val fade: Float = 0f,
    val tintTealOrange: Float = 0f,
    val wbGainR: Float = 1f,
    val wbGainG: Float = 1f,
    val wbGainB: Float = 1f,
)

data class AiAnalysisResult(
    val recipe: EditAdjustments,
    val summary: String,
    val avgLuma: Int,
    val dynamicRange: Int,
    val whiteBalanceNote: String,
)

data class SavedPhotoResult(
    val uri: Uri,
    val filename: String,
    val width: Int,
    val height: Int,
)

object PhotoEditorEngine {

    private fun clamp(v: Float, minVal: Float, maxVal: Float): Float =
        max(minVal, min(maxVal, v))

    private fun clampByte(v: Float): Int = v.roundToInt().coerceIn(0, 255)

    private fun readOrientationDegrees(context: Context, uri: Uri): Float {
        return try {
            context.contentResolver.openInputStream(uri)?.use { stream ->
                val exif = ExifInterface(stream)
                when (exif.getAttributeInt(ExifInterface.TAG_ORIENTATION, ExifInterface.ORIENTATION_NORMAL)) {
                    ExifInterface.ORIENTATION_ROTATE_90 -> 90f
                    ExifInterface.ORIENTATION_ROTATE_180 -> 180f
                    ExifInterface.ORIENTATION_ROTATE_270 -> 270f
                    else -> 0f
                }
            } ?: 0f
        } catch (_: Exception) {
            0f
        }
    }

    private fun applyRotationIfNeeded(bitmap: Bitmap, degrees: Float): Bitmap {
        if (degrees == 0f) return bitmap
        val matrix = Matrix().apply { postRotate(degrees) }
        val rotated = Bitmap.createBitmap(bitmap, 0, 0, bitmap.width, bitmap.height, matrix, true)
        if (rotated !== bitmap) bitmap.recycle()
        return rotated
    }

    suspend fun loadPreviewBitmap(context: Context, uri: Uri, maxDim: Int = 1280): Bitmap? =
        withContext(Dispatchers.IO) {
            val bounds = BitmapFactory.Options().apply { inJustDecodeBounds = true }
            context.contentResolver.openInputStream(uri)?.use {
                BitmapFactory.decodeStream(it, null, bounds)
            }
            if (bounds.outWidth <= 0 || bounds.outHeight <= 0) return@withContext null

            var sampleSize = 1
            val longest = max(bounds.outWidth, bounds.outHeight)
            while (longest / sampleSize > maxDim * 2) {
                sampleSize *= 2
            }

            val opts = BitmapFactory.Options().apply {
                inSampleSize = sampleSize
                inPreferredConfig = Bitmap.Config.ARGB_8888
            }
            val decoded = context.contentResolver.openInputStream(uri)?.use {
                BitmapFactory.decodeStream(it, null, opts)
            } ?: return@withContext null

            val scale = min(1f, maxDim.toFloat() / max(decoded.width, decoded.height).toFloat())
            val scaled = if (scale < 0.99f) {
                val w = max(1, (decoded.width * scale).roundToInt())
                val h = max(1, (decoded.height * scale).roundToInt())
                Bitmap.createScaledBitmap(decoded, w, h, true).also {
                    if (it !== decoded) decoded.recycle()
                }
            } else {
                decoded
            }

            val rotation = readOrientationDegrees(context, uri)
            applyRotationIfNeeded(scaled, rotation)
        }

    suspend fun loadFullResolutionBitmap(context: Context, uri: Uri): Bitmap? =
        withContext(Dispatchers.IO) {
            val opts = BitmapFactory.Options().apply {
                inSampleSize = 1
                inPreferredConfig = Bitmap.Config.ARGB_8888
                inMutable = false
            }
            val decoded = context.contentResolver.openInputStream(uri)?.use {
                BitmapFactory.decodeStream(it, null, opts)
            } ?: return@withContext null

            val rotation = readOrientationDegrees(context, uri)
            applyRotationIfNeeded(decoded, rotation)
        }

    fun analyzeAndComputeAiRecipe(bitmap: Bitmap): AiAnalysisResult {
        val w = bitmap.width
        val h = bitmap.height
        val total = w * h
        val step = max(1, total / 16000)

        val lumaHist = IntArray(256)
        var sumR = 0.0
        var sumG = 0.0
        var sumB = 0.0
        var sumLuma = 0.0
        var sumSat = 0.0
        var count = 0

        val row = IntArray(w)
        var idxGlobal = 0
        for (y in 0 until h) {
            bitmap.getPixels(row, 0, w, 0, y, w, 1)
            for (x in 0 until w) {
                if (idxGlobal % step == 0) {
                    val px = row[x]
                    val r = (px shr 16) and 0xFF
                    val g = (px shr 8) and 0xFF
                    val b = px and 0xFF
                    val luma = 0.2126 * r + 0.7152 * g + 0.0722 * b
                    lumaHist[luma.roundToInt().coerceIn(0, 255)]++
                    sumR += r
                    sumG += g
                    sumB += b
                    sumLuma += luma
                    val maxC = max(r, max(g, b))
                    val minC = min(r, min(g, b))
                    sumSat += if (maxC > 0) (maxC - minC).toDouble() / maxC.toDouble() else 0.0
                    count++
                }
                idxGlobal++
            }
        }

        if (count == 0) {
            return AiAnalysisResult(
                recipe = EditAdjustments(),
                summary = "آماده ویرایش دستی",
                avgLuma = 128,
                dynamicRange = 180,
                whiteBalanceNote = "متعادل",
            )
        }

        val avgLuma = (sumLuma / count).toFloat()
        val avgSat = (sumSat / count).toFloat()
        val avgR = (sumR / count).toFloat()
        val avgG = (sumG / count).toFloat()
        val avgB = (sumB / count).toFloat()

        val p2Target = count * 0.02f
        val p98Target = count * 0.98f
        var accum = 0
        var p2 = 0
        var p98 = 255
        for (bin in 0..255) {
            accum += lumaHist[bin]
            if (accum >= p2Target && p2 == 0) p2 = bin
            if (accum >= p98Target) {
                p98 = bin
                break
            }
        }
        val spread = max(40f, (p98 - p2).toFloat())

        val brightness = clamp((132f - avgLuma) / 290f, -0.14f, 0.24f)
        val shadows = if (avgLuma < 118f) clamp((122f - avgLuma) / 190f, 0.14f, 0.42f) else 0.12f
        val highlights = if (p98 > 240) clamp(-(p98 - 220f) / 120f, -0.28f, -0.06f) else -0.06f
        val contrast = clamp((215f - spread) / 310f + 0.10f, 0.10f, 0.34f)
        val saturation = clamp((0.46f - avgSat) * 0.9f + 0.16f, 0.14f, 0.42f)

        val grayAvg = (avgR + avgG + avgB) / 3f
        val rawGainR = if (avgR > 10f) grayAvg / avgR else 1f
        val rawGainG = if (avgG > 10f) grayAvg / avgG else 1f
        val rawGainB = if (avgB > 10f) grayAvg / avgB else 1f
        val wbGainR = clamp(1f + (rawGainR - 1f) * 0.42f, 0.90f, 1.14f)
        val wbGainG = clamp(1f + (rawGainG - 1f) * 0.42f, 0.93f, 1.08f)
        val wbGainB = clamp(1f + (rawGainB - 1f) * 0.42f, 0.90f, 1.14f)

        val warmth = if (avgB > avgR * 1.08f) 0.08f else 0.03f
        val clarity = if (spread < 190f) 0.50f else 0.34f

        val actions = mutableListOf<String>()
        if (brightness > 0.06f) actions.add("افزایش هوشمند نور")
        else if (brightness < -0.04f) actions.add("کنترل نورهای شدید")
        if (shadows >= 0.18f) actions.add("باز کردن سایه‌ها")
        if (contrast >= 0.16f) actions.add("بهبود کنتراست")
        if (saturation >= 0.20f) actions.add("تقویت رنگ‌های زنده")
        actions.add("شفافیت هوشمند")

        val wbNote = when {
            wbGainR > 1.04f -> "کمی گرم‌تر"
            wbGainB > 1.04f -> "خنثی‌سازی زردی"
            else -> "متعادل"
        }

        return AiAnalysisResult(
            recipe = EditAdjustments(
                brightness = brightness,
                contrast = contrast,
                saturation = saturation,
                warmth = warmth,
                clarity = clarity,
                shadows = shadows,
                highlights = highlights,
                vignette = 0.08f,
                tintTealOrange = 0.05f,
                wbGainR = wbGainR,
                wbGainG = wbGainG,
                wbGainB = wbGainB,
            ),
            summary = actions.joinToString(" · "),
            avgLuma = avgLuma.roundToInt(),
            dynamicRange = spread.roundToInt(),
            whiteBalanceNote = wbNote,
        )
    }

    fun getPresetBaseRecipe(preset: EditPreset, aiRecipe: EditAdjustments): EditAdjustments {
        return when (preset) {
            EditPreset.AI_AUTO -> aiRecipe
            EditPreset.HDR -> EditAdjustments(
                contrast = 0.34f,
                shadows = 0.48f,
                highlights = -0.34f,
                saturation = 0.28f,
                clarity = 0.72f,
                vignette = 0.12f,
            )
            EditPreset.VIVID -> EditAdjustments(
                brightness = 0.04f,
                contrast = 0.20f,
                saturation = 0.44f,
                warmth = 0.05f,
                clarity = 0.38f,
                shadows = 0.10f,
            )
            EditPreset.CINEMATIC -> EditAdjustments(
                contrast = 0.24f,
                shadows = 0.18f,
                highlights = -0.18f,
                saturation = 0.06f,
                warmth = 0.04f,
                clarity = 0.28f,
                vignette = 0.26f,
                tintTealOrange = 0.36f,
            )
            EditPreset.WARM_SUNSET -> EditAdjustments(
                brightness = 0.05f,
                contrast = 0.14f,
                saturation = 0.24f,
                warmth = 0.28f,
                highlights = -0.14f,
                shadows = 0.12f,
                vignette = 0.14f,
            )
            EditPreset.VINTAGE -> EditAdjustments(
                contrast = 0.08f,
                saturation = -0.22f,
                warmth = 0.22f,
                fade = 0.16f,
                vignette = 0.34f,
                clarity = 0.12f,
            )
            EditPreset.BW -> EditAdjustments(
                bwAmount = 1f,
                contrast = 0.34f,
                clarity = 0.42f,
                shadows = 0.14f,
                highlights = -0.12f,
                vignette = 0.20f,
            )
            EditPreset.ORIGINAL -> EditAdjustments()
        }
    }

    fun combineAdjustments(
        base: EditAdjustments,
        manualBrightness: Float,
        manualContrast: Float,
        manualSaturation: Float,
        manualWarmth: Float,
        manualClarity: Float,
        intensity: Float,
    ): EditAdjustments {
        val k = clamp(intensity, 0f, 1f)
        return EditAdjustments(
            brightness = clamp(base.brightness * k + manualBrightness, -0.6f, 0.6f),
            contrast = clamp(base.contrast * k + manualContrast, -0.5f, 0.8f),
            saturation = clamp(base.saturation * k + manualSaturation, -1f, 1f),
            warmth = clamp(base.warmth * k + manualWarmth, -0.5f, 0.5f),
            clarity = clamp(base.clarity * k + manualClarity, 0f, 1f),
            shadows = clamp(base.shadows * k, 0f, 0.7f),
            highlights = clamp(base.highlights * k, -0.7f, 0f),
            vignette = clamp(base.vignette * k, 0f, 0.7f),
            bwAmount = clamp(base.bwAmount * k, 0f, 1f),
            fade = clamp(base.fade * k, 0f, 0.35f),
            tintTealOrange = clamp(base.tintTealOrange * k, 0f, 0.55f),
            wbGainR = 1f + (base.wbGainR - 1f) * k,
            wbGainG = 1f + (base.wbGainG - 1f) * k,
            wbGainB = 1f + (base.wbGainB - 1f) * k,
        )
    }

    /**
     * Memory-efficient row-by-row processing (safe even on 24MP Nikon D5300 images).
     */
    fun applyAdjustments(source: Bitmap, adj: EditAdjustments): Bitmap {
        val w = source.width
        val h = source.height
        val result = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)

        val brightShift = adj.brightness * 255f
        val contrastFactor = 1f + adj.contrast
        val satFactor = 1f + adj.saturation
        val warmR = 1f + adj.warmth * 0.28f
        val warmB = 1f - adj.warmth * 0.28f
        val cx = w * 0.5f
        val cy = h * 0.5f
        val maxDistSq = max(1f, cx * cx + cy * cy)

        val row = IntArray(w)
        var prevRow = IntArray(w)
        var currRow = IntArray(w)
        var nextRow = IntArray(w)

        fun processRow(inRow: IntArray, outRow: IntArray, y: Int) {
            val dy = y - cy
            val dySq = dy * dy
            for (x in 0 until w) {
                val px = inRow[x]
                val a = (px ushr 24) and 0xFF
                var r = ((px shr 16) and 0xFF) * adj.wbGainR
                var g = ((px shr 8) and 0xFF) * adj.wbGainG
                var b = (px and 0xFF) * adj.wbGainB

                val luma0 = (0.2126f * r + 0.7152f * g + 0.0722f * b) / 255f
                if (adj.shadows > 0.001f) {
                    val shadowWeight = (1f - clamp(luma0, 0f, 1f)).pow(2f)
                    val lift = shadowWeight * adj.shadows * 78f
                    r += lift
                    g += lift
                    b += lift
                }
                if (adj.highlights < -0.001f) {
                    val hiWeight = clamp(luma0, 0f, 1f).pow(2.2f)
                    val pull = hiWeight * adj.highlights * 85f
                    r += pull
                    g += pull
                    b += pull
                }

                r = (r + brightShift - 128f) * contrastFactor + 128f
                g = (g + brightShift - 128f) * contrastFactor + 128f
                b = (b + brightShift - 128f) * contrastFactor + 128f

                r *= warmR
                b *= warmB

                if (adj.tintTealOrange > 0.001f) {
                    val lumN = clamp((0.2126f * r + 0.7152f * g + 0.0722f * b) / 255f, 0f, 1f)
                    val amt = adj.tintTealOrange * 30f
                    val cool = (1f - lumN) * amt
                    val warm = lumN * amt
                    r = r - cool * 0.45f + warm * 0.85f
                    g = g + cool * 0.18f + warm * 0.28f
                    b = b + cool * 0.75f - warm * 0.55f
                }

                val gray = 0.2126f * r + 0.7152f * g + 0.0722f * b
                r = gray + (r - gray) * satFactor
                g = gray + (g - gray) * satFactor
                b = gray + (b - gray) * satFactor

                if (adj.bwAmount > 0.001f) {
                    val mono = 0.299f * r + 0.587f * g + 0.114f * b
                    r += (mono - r) * adj.bwAmount
                    g += (mono - g) * adj.bwAmount
                    b += (mono - b) * adj.bwAmount
                }

                if (adj.fade > 0.001f) {
                    val fadeFloor = adj.fade * 52f
                    val scale = 1f - adj.fade * 0.16f
                    r = fadeFloor + r * scale
                    g = fadeFloor * 0.96f + g * scale
                    b = fadeFloor * 0.88f + b * scale
                }

                if (adj.vignette > 0.001f) {
                    val dx = x - cx
                    val distNorm = (dx * dx + dySq) / maxDistSq
                    val vFactor = 1f - distNorm.pow(1.35f) * adj.vignette
                    r *= vFactor
                    g *= vFactor
                    b *= vFactor
                }

                outRow[x] = (a shl 24) or (clampByte(r) shl 16) or (clampByte(g) shl 8) or clampByte(b)
            }
        }

        if (adj.clarity <= 0.05f || h < 3 || w < 3) {
            for (y in 0 until h) {
                source.getPixels(row, 0, w, 0, y, w, 1)
                processRow(row, currRow, y)
                result.setPixels(currRow, 0, w, 0, y, w, 1)
            }
            return result
        }

        // Low-memory 3-row rolling unsharp mask for crystal-clear sharpening
        val strength = adj.clarity * 0.65f
        val sharpRow = IntArray(w)

        source.getPixels(row, 0, w, 0, 0, w, 1)
        processRow(row, prevRow, 0)
        result.setPixels(prevRow, 0, w, 0, 0, w, 1)

        source.getPixels(row, 0, w, 0, 1, w, 1)
        processRow(row, currRow, 1)

        for (y in 1 until h - 1) {
            source.getPixels(row, 0, w, 0, y + 1, w, 1)
            processRow(row, nextRow, y + 1)

            sharpRow[0] = currRow[0]
            sharpRow[w - 1] = currRow[w - 1]
            for (x in 1 until w - 1) {
                val p = currRow[x]
                val a = (p ushr 24) and 0xFF
                val r = (p shr 16) and 0xFF
                val g = (p shr 8) and 0xFF
                val b = p and 0xFF

                val pt = prevRow[x]
                val pb = nextRow[x]
                val pl = currRow[x - 1]
                val pr = currRow[x + 1]

                val avgR = (((pt shr 16) and 0xFF) + ((pb shr 16) and 0xFF) + ((pl shr 16) and 0xFF) + ((pr shr 16) and 0xFF)) * 0.25f
                val avgG = (((pt shr 8) and 0xFF) + ((pb shr 8) and 0xFF) + ((pl shr 8) and 0xFF) + ((pr shr 8) and 0xFF)) * 0.25f
                val avgB = ((pt and 0xFF) + (pb and 0xFF) + (pl and 0xFF) + (pr and 0xFF)) * 0.25f

                val sr = clampByte(r + (r - avgR) * strength)
                val sg = clampByte(g + (g - avgG) * strength)
                val sb = clampByte(b + (b - avgB) * strength)
                sharpRow[x] = (a shl 24) or (sr shl 16) or (sg shl 8) or sb
            }
            result.setPixels(sharpRow, 0, w, 0, y, w, 1)

            val tmp = prevRow
            prevRow = currRow
            currRow = nextRow
            nextRow = tmp
        }

        result.setPixels(currRow, 0, w, 0, h - 1, w, 1)
        return result
    }

    suspend fun saveEditedFullResolution(
        context: Context,
        sourceUri: Uri,
        preset: EditPreset,
        finalAdjustments: EditAdjustments,
    ): SavedPhotoResult = withContext(Dispatchers.IO) {
        val fullOriginal = loadFullResolutionBitmap(context, sourceUri)
            ?: throw IllegalStateException("خواندن فایل اصلی برای ذخیره ممکن نشد.")

        val edited = applyAdjustments(fullOriginal, finalAdjustments)
        val width = edited.width
        val height = edited.height
        if (edited !== fullOriginal) fullOriginal.recycle()

        val suffix = if (preset == EditPreset.AI_AUTO) "ai_edit" else preset.name.lowercase()
        val filename = "NikLink_${System.currentTimeMillis()}_$suffix.jpg"

        val values = ContentValues().apply {
            put(MediaStore.MediaColumns.DISPLAY_NAME, filename)
            put(MediaStore.MediaColumns.MIME_TYPE, "image/jpeg")
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                put(MediaStore.MediaColumns.RELATIVE_PATH, "${Environment.DIRECTORY_PICTURES}/NikonD5300/Edited")
                put(MediaStore.MediaColumns.IS_PENDING, 1)
            }
        }

        val resolver = context.contentResolver
        val outUri = resolver.insert(MediaStore.Images.Media.EXTERNAL_CONTENT_URI, values)
            ?: run {
                edited.recycle()
                throw IllegalStateException("ایجاد فایل در گالری ناموفق بود.")
            }

        try {
            resolver.openOutputStream(outUri)?.use { stream ->
                val ok = edited.compress(Bitmap.CompressFormat.JPEG, 98, stream)
                if (!ok) throw IllegalStateException("ذخیره تصویر JPEG ناموفق بود.")
            } ?: throw IllegalStateException("امکان باز کردن مسیر ذخیره وجود ندارد.")

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
                val done = ContentValues().apply {
                    put(MediaStore.MediaColumns.IS_PENDING, 0)
                }
                resolver.update(outUri, done, null, null)
            }
            SavedPhotoResult(outUri, filename, width, height)
        } catch (e: Exception) {
            resolver.delete(outUri, null, null)
            throw e
        } finally {
            edited.recycle()
        }
    }
}
