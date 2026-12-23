package dev.hermeskotlin.ui.focusfeed

import android.app.DownloadManager
import android.content.Context
import android.net.Uri
import android.os.Build
import android.os.Environment
import android.os.Handler
import android.os.Looper

/** Files from the feed's server into the phone's Downloads, by Android's own download service. */
internal class FocusFiles(
    private val context: Context,
    private val say: (key: String, state: String, percent: Int, error: String) -> Unit,
) {
    private val manager = context.getSystemService(DownloadManager::class.java)
    private val main = Handler(Looper.getMainLooper())
    private val running = mutableMapOf<String, Long>()

    private val look = object : Runnable {
        override fun run() {
            for ((key, id) in running.toMap()) check(key, id)
            if (running.isNotEmpty()) main.postDelayed(this, 700)
        }
    }

    fun save(key: String, url: String, name: String, mime: String) {
        if (Build.VERSION.SDK_INT < Build.VERSION_CODES.Q) return say(key, "failed", 0, "Saving needs Android 10 or later.")
        if (key in running) return
        runCatching {
            manager.enqueue(
                DownloadManager.Request(Uri.parse(url))
                    .setTitle(name)
                    .setMimeType(mime)
                    .setNotificationVisibility(DownloadManager.Request.VISIBILITY_VISIBLE_NOTIFY_COMPLETED)
                    .setDestinationInExternalPublicDir(Environment.DIRECTORY_DOWNLOADS, "Focus Feed/$name"),
            )
        }.onSuccess {
            running[key] = it
            main.removeCallbacks(look)
            main.post(look)
        }.onFailure { say(key, "failed", 0, "The phone's download service refused the file.") }
    }

    fun drop(key: String) {
        running.remove(key)?.let { manager.remove(it) }
    }

    /** What is on its way still arrives; only nobody asks about it any more. */
    fun end() {
        main.removeCallbacks(look)
        running.clear()
    }

    private fun check(key: String, id: Long) {
        manager.query(DownloadManager.Query().setFilterById(id)).use { row ->
            if (row == null || !row.moveToFirst()) {
                running.remove(key)
                return say(key, "failed", 0, "The download was cancelled.")
            }
            fun number(column: String) = row.getLong(row.getColumnIndexOrThrow(column))
            when (number(DownloadManager.COLUMN_STATUS).toInt()) {
                DownloadManager.STATUS_SUCCESSFUL -> {
                    running.remove(key)
                    say(key, "done", 100, "")
                }
                DownloadManager.STATUS_FAILED -> {
                    running.remove(key)
                    val why = when (number(DownloadManager.COLUMN_REASON).toInt()) {
                        DownloadManager.ERROR_INSUFFICIENT_SPACE -> "There is not enough space on the phone."
                        else -> "The phone could not fetch the file. Check the connection and try again."
                    }
                    say(key, "failed", 0, why)
                }
                else -> {
                    val all = number(DownloadManager.COLUMN_TOTAL_SIZE_BYTES)
                    val got = number(DownloadManager.COLUMN_BYTES_DOWNLOADED_SO_FAR)
                    say(key, "going", if (all > 0) (got * 100 / all).toInt() else 0, "")
                }
            }
        }
    }
}
