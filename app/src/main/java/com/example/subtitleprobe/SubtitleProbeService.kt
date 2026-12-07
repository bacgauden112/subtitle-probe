package com.example.subtitleprobe

import android.accessibilityservice.AccessibilityService
import android.graphics.Rect
import android.os.Handler
import android.os.Looper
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
        private const val MAX_LINES = 2000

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

    private val handler = Handler(Looper.getMainLooper())
    private var inPlayer = false
    private var pollCount = 0

    /** Khi đang ở trình phát: tự quét mỗi 400ms, không phụ thuộc Netflix có bắn sự kiện hay không. */
    private val poller = object : Runnable {
        override fun run() {
            if (!inPlayer) return
            scan("POLL")
            pollCount++
            // Dump toàn bộ cây ở giây thứ ~5 và ~20 sau khi vào trình phát
            if (pollCount == 12 || pollCount == 50) dumpTree()
            handler.postDelayed(this, 400)
        }
    }

    override fun onAccessibilityEvent(event: AccessibilityEvent) {
        if (event.packageName?.toString() != NETFLIX) return

        if (event.eventType == AccessibilityEvent.TYPE_WINDOW_STATE_CHANGED) {
            val cls = event.className?.toString().orEmpty()
            val nowInPlayer = cls.contains("PlayerActivity")
            if (nowInPlayer && !inPlayer) {
                inPlayer = true; pollCount = 0
                log("=== Vào trình phát: bắt đầu quét 400ms/lần ===")
                handler.removeCallbacks(poller); handler.post(poller)
            } else if (!nowInPlayer && cls.startsWith("com.netflix") && inPlayer) {
                inPlayer = false
                log("=== Rời trình phát: dừng quét ===")
            }
        }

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
        scan("NODE")
    }

    /** Chỉ quét cửa sổ của Netflix (tránh lẫn Trung tâm điều khiển / launcher). */
    private fun netflixRoot(): AccessibilityNodeInfo? {
        rootInActiveWindow?.let { if (it.packageName?.toString() == NETFLIX) return it }
        return windows.firstNotNullOfOrNull { w ->
            w.root?.takeIf { it.packageName?.toString() == NETFLIX }
        }
    }

    private fun scan(tag: String) {
        val root = netflixRoot() ?: return
        val found = linkedMapOf<String, String>() // key = text, value = mô tả node
        walk(root, 0, found)
        val current = found.keys
        val newOnes = current - lastSeen
        for (text in newOnes) log("$tag ${found[text]} \"$text\"")
        lastSeen = current
    }

    /** Ghi TẤT CẢ node (kể cả không có chữ) kèm class, id, toạ độ — để tìm view phụ đề. */
    private fun dumpTree() {
        val root = netflixRoot() ?: return
        log("=== DUMP cây giao diện trình phát ===")
        var count = 0
        val rect = Rect()
        fun visit(n: AccessibilityNodeInfo?, d: Int) {
            if (n == null || d > 40 || count > 400) return
            count++
            n.getBoundsInScreen(rect)
            val t = n.text?.toString()?.take(60)
            val c = n.contentDescription?.toString()?.take(60)
            log("DUMP ${"  ".repeat(minOf(d, 20))}d=$d ${n.className?.toString()?.substringAfterLast('.')} " +
                "id=${n.viewIdResourceName ?: "-"} [${rect.left},${rect.top},${rect.right},${rect.bottom}] " +
                "ch=${n.childCount} vis=${n.isVisibleToUser}" +
                (if (!t.isNullOrBlank()) " text=\"$t\"" else "") +
                (if (!c.isNullOrBlank()) " desc=\"$c\"" else ""))
            for (i in 0 until n.childCount) visit(n.getChild(i), d + 1)
        }
        visit(root, 0)
        log("=== HẾT DUMP ($count node) ===")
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
        inPlayer = false
        handler.removeCallbacksAndMessages(null)
        super.onDestroy()
    }
}
