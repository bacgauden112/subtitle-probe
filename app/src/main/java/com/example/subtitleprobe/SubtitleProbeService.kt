package com.example.subtitleprobe

import android.accessibilityservice.AccessibilityService
import android.util.Log
import android.view.accessibility.AccessibilityEvent
import android.view.accessibility.AccessibilityNodeInfo
import java.text.SimpleDateFormat
import java.util.Date
import java.util.Locale

/**
 * Service thăm dò: mỗi khi giao diện Netflix thay đổi, quét toàn bộ cây accessibility
 * và ghi lại mọi node có text / contentDescription. Chỉ ghi khi có chữ MỚI xuất hiện
 * để log không bị ngập.
 */
class SubtitleProbeService : AccessibilityService() {

    companion object {
        const val TAG = "SubProbe"
        const val NETFLIX = "com.netflix.mediaclient"
        private const val MAX_LINES = 300

        /** Log gần nhất, MainActivity đọc để hiển thị trên màn hình. */
        val logBuffer = ArrayDeque<String>()
        @Volatile var isRunning = false

        @Synchronized fun addLog(line: String) {
            logBuffer.addLast(line)
            while (logBuffer.size > MAX_LINES) logBuffer.removeFirst()
        }
        @Synchronized fun snapshot(): List<String> = logBuffer.toList()
        @Synchronized fun clear() = logBuffer.clear()
    }

    private val timeFmt = SimpleDateFormat("HH:mm:ss.SSS", Locale.US)
    private var lastSeen = emptySet<String>()
    private var lastScanAt = 0L

    override fun onServiceConnected() {
        isRunning = true
        log("=== Service đã bật. Mở Netflix, bật phụ đề Tiếng Việt và phát phim ===")
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent) {
        if (event.packageName?.toString() != NETFLIX) return

        // 1) Chữ đi kèm trực tiếp trong event (một số app đẩy phụ đề theo cách này)
        val evText = event.text?.joinToString(" ")?.trim().orEmpty()
        if (evText.isNotEmpty()) {
            log("EVENT ${AccessibilityEvent.eventTypeToString(event.eventType)} " +
                "[${event.className}] \"$evText\"")
        }

        // 2) Quét cả cây, giới hạn ~5 lần/giây
        val now = System.currentTimeMillis()
        if (now - lastScanAt < 200) return
        lastScanAt = now

        val root = rootInActiveWindow ?: return
        val found = linkedMapOf<String, String>() // key = text, value = mô tả node
        walk(root, 0, found)

        val current = found.keys
        val newOnes = current - lastSeen
        for (text in newOnes) log("NODE ${found[text]} \"$text\"")
        lastSeen = current
    }

    private fun walk(node: AccessibilityNodeInfo?, depth: Int, out: MutableMap<String, String>) {
        if (node == null || depth > 40) return
        val text = node.text?.toString()?.trim().orEmpty()
        val desc = node.contentDescription?.toString()?.trim().orEmpty()
        val info = "d=$depth cls=${node.className?.toString()?.substringAfterLast('.')} " +
            "id=${node.viewIdResourceName ?: "-"} vis=${node.isVisibleToUser}"
        if (text.isNotEmpty()) out.putIfAbsent(text, "$info (text)")
        if (desc.isNotEmpty() && desc != text) out.putIfAbsent(desc, "$info (desc)")
        for (i in 0 until node.childCount) walk(node.getChild(i), depth + 1, out)
    }

    private fun log(msg: String) {
        val line = "${timeFmt.format(Date())}  $msg"
        Log.d(TAG, line)
        addLog(line)
    }

    override fun onInterrupt() {}

    override fun onDestroy() {
        isRunning = false
        super.onDestroy()
    }
}
