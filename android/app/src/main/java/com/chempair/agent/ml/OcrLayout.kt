package com.chempair.agent.ml

import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Matrix
import kotlin.math.abs
import kotlin.math.max
import kotlin.math.min

data class OcrCrop(
    val label: String,
    val score: Float,
    val x1: Float,
    val y1: Float,
    val x2: Float,
    val y2: Float,
    val order: Int,
    val image: Bitmap,
)

/**
 * Overlap filtering, neighboring text-block stitching, and upright orientation helpers
 * adapted from OpenBMB MiniCPM-OCR 1.0 Android demo (pure CPU/Bitmap).
 */
object OcrLayout {
    private val nonMerge = setOf(
        "image", "header_image", "footer_image", "chart", "seal", "table"
    )
    private val textLabels = setOf(
        "text", "content", "abstract", "reference", "reference_content",
        "vertical_text", "algorithm", "doc_title", "paragraph_title",
        "table", "figure_title", "footer", "header", "footnote", "aside_text",
    )

    private class Block(
        val label: String,
        val score: Float,
        val box: FloatArray,
        var image: Bitmap?,
    )

    fun crops(boxes: List<LayoutBox>, image: Bitmap): List<OcrCrop> {
        val filtered = filterOverlap(boxes)
        val cropped = filtered.map { box ->
            val crop = cropBitmap(image, box.x1.toInt(), box.y1.toInt(), box.x2.toInt(), box.y2.toInt())
            Block(box.label, box.score, floatArrayOf(box.x1, box.y1, box.x2, box.y2), crop)
        }
        val merged = merge(cropped)
        val out = ArrayList<OcrCrop>()
        for ((order, block) in merged.withIndex()) {
            val img = block.image ?: continue
            out.add(
                OcrCrop(
                    block.label, block.score,
                    block.box[0], block.box[1], block.box[2], block.box[3],
                    order, img,
                )
            )
        }
        return out
    }

    fun shouldRetry(boxes: List<LayoutBox>): Boolean {
        if (boxes.isEmpty()) return true
        val text = boxes.filter { textLabels.contains(it.label) }
        if (text.size < 3) return false
        val tall = text.count { (it.y2 - it.y1) > 2 * (it.x2 - it.x1) }
        return tall.toDouble() / text.size >= 0.6
    }

    fun score(boxes: List<LayoutBox>): Double {
        var total = 0.0
        for (b in boxes) {
            if (!textLabels.contains(b.label)) continue
            val w = max(0f, b.x2 - b.x1).toDouble()
            val h = max(0f, b.y2 - b.y1).toDouble()
            total += w * h * b.score
        }
        return total
    }

    fun downscale(image: Bitmap, maxSide: Int): Bitmap {
        val long = max(image.width, image.height)
        if (long <= maxSide) return image
        val scale = maxSide.toFloat() / long
        val w = max(1, (image.width * scale).toInt())
        val h = max(1, (image.height * scale).toInt())
        return Bitmap.createScaledBitmap(image, w, h, true)
    }

    fun rotate(image: Bitmap, degrees: Int): Bitmap {
        val m = Matrix().apply { postRotate(degrees.toFloat()) }
        return Bitmap.createBitmap(image, 0, 0, image.width, image.height, m, true)
    }

    private fun filterOverlap(raw: List<LayoutBox>): List<LayoutBox> {
        val boxes = raw.filter { it.label != "reference" }
        if (boxes.isEmpty()) return emptyList()
        val dropped = HashSet<Int>()
        for (i in boxes.indices) {
            val w = boxes[i].x2 - boxes[i].x1
            val h = boxes[i].y2 - boxes[i].y1
            if (w < 6 || h < 6) {
                dropped.add(i)
                continue
            }
            for (j in i + 1 until boxes.size) {
                if (i in dropped || j in dropped) continue
                val ov = smallOverlap(boxes[i], boxes[j])
                if (ov.ratio > 0.7) {
                    if (ov.areaI >= ov.areaJ) dropped.add(j) else dropped.add(i)
                }
            }
        }
        return boxes.filterIndexed { index, _ -> index !in dropped }
    }

    private data class Overlap(val ratio: Double, val areaI: Double, val areaJ: Double)

    private fun smallOverlap(a: LayoutBox, b: LayoutBox): Overlap {
        val iw = max(0f, min(a.x2, b.x2) - max(a.x1, b.x1)).toDouble()
        val ih = max(0f, min(a.y2, b.y2) - max(a.y1, b.y1)).toDouble()
        val ia = iw * ih
        val areaI = abs((a.x2 - a.x1) * (a.y2 - a.y1)).toDouble()
        val areaJ = abs((b.x2 - b.x1) * (b.y2 - b.y1)).toDouble()
        val smaller = min(areaI, areaJ)
        return Overlap(if (smaller > 0) ia / smaller else 0.0, areaI, areaJ)
    }

    private fun unionOverlap(a: FloatArray, b: FloatArray): Double {
        val iw = max(0f, min(a[2], b[2]) - max(a[0], b[0])).toDouble()
        val ih = max(0f, min(a[3], b[3]) - max(a[1], b[1])).toDouble()
        val ia = iw * ih
        val a1 = max(0.0, ((a[2] - a[0]) * (a[3] - a[1])).toDouble())
        val a2 = max(0.0, ((b[2] - b[0]) * (b[3] - b[1])).toDouble())
        val ref = a1 + a2 - ia
        return if (ref > 0) ia / ref else 0.0
    }

    private fun projectionOverlapX(a: FloatArray, b: FloatArray): Double {
        val overlap = min(a[2], b[2]) - max(a[0], b[0])
        if (overlap <= 0) return 0.0
        val ref = max(a[2], b[2]) - min(a[0], b[0])
        return if (ref > 0) overlap / ref.toDouble() else 0.0
    }

    private fun cropBitmap(image: Bitmap, x1: Int, y1: Int, x2: Int, y2: Int): Bitmap? {
        val left = x1.coerceIn(0, image.width)
        val top = y1.coerceIn(0, image.height)
        val right = x2.coerceIn(0, image.width)
        val bottom = y2.coerceIn(0, image.height)
        val w = right - left
        val h = bottom - top
        if (w <= 0 || h <= 0) return null
        return Bitmap.createBitmap(image, left, top, w, h)
    }

    private fun merge(blocks: List<Block>): List<Block> {
        if (blocks.isEmpty()) return emptyList()
        val toMerge = ArrayList<Pair<Int, Block>>()
        val fixed = HashMap<Int, Block>()
        for ((idx, block) in blocks.withIndex()) {
            if (block.label in nonMerge) fixed[idx] = block else toMerge.add(idx to block)
        }
        fun aligned(a: Float, b: Float) = abs(a - b) <= 5f
        fun alignment(bbox: FloatArray, prev: FloatArray): String = when {
            aligned(bbox[0], prev[0]) -> "left"
            aligned(bbox[2], prev[2]) -> "right"
            else -> "center"
        }
        fun overlapsFixed(bi: Int, pi: Int): Boolean {
            val pb = blocks[pi].box
            val bb = blocks[bi].box
            val span = floatArrayOf(
                min(pb[0], bb[0]), min(pb[1], bb[1]), max(pb[2], bb[2]), max(pb[3], bb[3])
            )
            for ((oi, ob) in blocks.withIndex()) {
                if (oi == bi || oi == pi || ob.label !in nonMerge) continue
                if (unionOverlap(span, ob.box) > 0) return true
            }
            return false
        }

        data class Group(val idx: List<Int>, val aligns: List<String>)
        val groups = ArrayList<Group>()
        var curIdx = ArrayList<Int>()
        var curAlign = ArrayList<String>()
        for (i in toMerge.indices) {
            val item = toMerge[i]
            if (curIdx.isEmpty()) {
                curIdx = arrayListOf(item.first)
                curAlign = arrayListOf()
                continue
            }
            val prev = toMerge[i - 1]
            val prevBox = prev.second.box
            val box = item.second.box
            val iouH = projectionOverlapX(box, prevBox)
            val isCross = iouH == 0.0 &&
                item.second.label == "text" && item.second.label == prev.second.label &&
                box[0] > prevBox[2] && box[1] < prevBox[3] &&
                (box[0] - prevBox[2]) < max(prevBox[2] - prevBox[0], box[2] - box[0]) * 0.3f
            val isUp = iouH > 0 &&
                (item.second.label == "text" || item.second.label == "vertical_text") &&
                item.second.label == prev.second.label &&
                box[3] >= prevBox[1] &&
                abs(box[1] - prevBox[3]) < max(prevBox[3] - prevBox[1], box[3] - box[1]) * 0.5f &&
                (aligned(box[0], prevBox[0]) != aligned(box[2], prevBox[2])) &&
                overlapsFixed(item.first, prev.first)
            if (isCross || isUp) {
                curIdx.add(item.first)
                curAlign.add(if (isCross) "center" else alignment(box, prevBox))
            } else {
                groups.add(Group(curIdx, curAlign))
                curIdx = arrayListOf(item.first)
                curAlign = arrayListOf()
            }
        }
        if (curIdx.isNotEmpty()) groups.add(Group(curIdx, curAlign))

        val result = ArrayList<Block>()
        val used = HashSet<Int>()
        var idx = 0
        while (idx < blocks.size) {
            var found = false
            for (range in groups) {
                val start = range.idx.minOrNull() ?: 0
                val end = range.idx.maxOrNull() ?: 0
                if (idx != start || range.idx.any { it in used }) continue
                found = true
                val imgs = range.idx.mapNotNull { blocks[it].image }
                val w = imgs.maxOfOrNull { it.width } ?: 0
                val h = imgs.sumOf { it.height }
                val tooTall = w == 0 || imgs.size != range.idx.size || h.toDouble() / w >= 3.0
                if (tooTall) {
                    for (bi in range.idx) {
                        result.add(blocks[bi])
                        used.add(bi)
                    }
                } else {
                    val stitched = mergeImages(imgs, range.aligns)
                    for ((j, bi) in range.idx.withIndex()) {
                        val b = blocks[bi]
                        b.image = if (j == 0) stitched else null
                        result.add(b)
                        used.add(bi)
                    }
                }
                if (end > start) {
                    for (ni in (start + 1) until end) {
                        val extra = fixed[ni] ?: continue
                        result.add(extra)
                        used.add(ni)
                    }
                }
                idx = end + 1
                break
            }
            if (found) continue
            fixed[idx]?.let {
                result.add(it)
                used.add(idx)
            }
            idx += 1
        }
        return result
    }

    private fun mergeImages(images: List<Bitmap>, aligns: List<String>): Bitmap {
        if (images.size <= 1) return images[0]
        val offsets = IntArray(images.size)
        var mergedW = images[0].width
        for (i in 1 until images.size) {
            val img2W = images[i].width
            val stepW = max(mergedW, img2W)
            val align = aligns.getOrElse(i - 1) { "left" }
            val shift: Int
            val place: Int
            when (align) {
                "center" -> {
                    shift = (stepW - mergedW) / 2
                    place = (stepW - img2W) / 2
                }
                "right" -> {
                    shift = stepW - mergedW
                    place = stepW - img2W
                }
                else -> {
                    shift = 0
                    place = 0
                }
            }
            for (k in 0 until i) offsets[k] += shift
            offsets[i] = place
            mergedW = stepW
        }
        val totalH = images.sumOf { it.height }
        val out = Bitmap.createBitmap(mergedW, totalH, Bitmap.Config.ARGB_8888)
        val canvas = Canvas(out)
        canvas.drawColor(Color.WHITE)
        var y = 0
        for (i in images.indices) {
            canvas.drawBitmap(images[i], offsets[i].toFloat(), y.toFloat(), null)
            y += images[i].height
        }
        return out
    }
}
