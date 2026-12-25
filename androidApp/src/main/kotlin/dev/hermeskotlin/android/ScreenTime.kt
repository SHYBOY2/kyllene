package dev.hermeskotlin.android

import android.app.Activity
import android.app.AlertDialog
import android.app.Application
import android.content.Context
import android.content.Intent
import android.content.SharedPreferences
import android.graphics.Color
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.ViewGroup
import android.widget.Button
import android.widget.LinearLayout
import android.widget.ScrollView
import android.widget.TextView
import java.text.SimpleDateFormat
import java.util.Calendar
import java.util.Date
import java.util.Locale

/**
 * How long the app has been on screen each day, and a reminder over it once a daily limit the owner set is reached.
 * Only times are kept, on this phone.
 */
object ScreenTime : Application.ActivityLifecycleCallbacks {

    private const val TICK = 15_000L
    private const val SNOOZE = 5 * 60_000L
    private const val KEPT_DAYS = 14

    private lateinit var prefs: SharedPreferences
    private val handler = Handler(Looper.getMainLooper())
    private var started = 0
    private var since = 0L
    private var front: Activity? = null
    private var reminder: AlertDialog? = null

    fun install(app: Application) {
        prefs = app.getSharedPreferences("screen_time", Context.MODE_PRIVATE)
        app.registerActivityLifecycleCallbacks(this)
    }

    private fun day(back: Int = 0): String {
        val date = Calendar.getInstance().apply { add(Calendar.DAY_OF_YEAR, -back) }.time
        return SimpleDateFormat("yyyy-MM-dd", Locale.US).format(date)
    }

    /** Milliseconds used on the day [back] days ago. */
    private fun used(back: Int = 0): Long = prefs.getLong("used:" + day(back), 0)

    private var limit: Long
        get() = prefs.getLong("limit", 0)
        set(value) = prefs.edit().putLong("limit", value).remove("quiet").apply()

    private fun count() {
        val now = SystemClock.elapsedRealtime()
        if (since != 0L) {
            prefs.edit().putLong("used:" + day(), used() + (now - since)).remove("used:" + day(KEPT_DAYS)).apply()
        }
        since = if (started > 0) now else 0L
    }

    private val tick = object : Runnable {
        override fun run() {
            count()
            remind()
            handler.postDelayed(this, TICK)
        }
    }

    private fun remind() {
        val activity = front ?: return
        val most = limit
        val today = used()
        // "quiet" holds the day and the use at which to speak again.
        val quiet = prefs.getString("quiet", null)?.split(' ')
        val speakAt = if (quiet != null && quiet[0] == day()) quiet[1].toLong() else most
        if (most <= 0 || today < speakAt || reminder?.isShowing == true || activity is ScreenTimeActivity || activity.isFinishing) return
        reminder = AlertDialog.Builder(activity, android.R.style.Theme_DeviceDefault_Dialog_Alert)
            .setTitle("Time's up for today")
            .setMessage("You've used this app ${words(today)} today. Your limit is ${words(most)}.")
            .setCancelable(false)
            .setPositiveButton("Close app") { _, _ -> snooze(0); activity.moveTaskToBack(true) }
            .setNegativeButton("5 more minutes") { _, _ -> snooze(SNOOZE) }
            .setNeutralButton("Change limit") { _, _ -> snooze(TICK); open(activity) }
            .show()
    }

    private fun snooze(more: Long) {
        prefs.edit().putString("quiet", day() + " " + (used() + more)).apply()
    }

    fun open(context: Context) {
        context.startActivity(Intent(context, ScreenTimeActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
    }

    fun words(ms: Long): String {
        val minutes = ms / 60_000
        return if (minutes < 60) "$minutes min" else "${minutes / 60} h ${minutes % 60} min"
    }

    override fun onActivityStarted(activity: Activity) {
        if (started++ == 0) {
            since = SystemClock.elapsedRealtime()
            handler.postDelayed(tick, TICK)
        }
    }

    override fun onActivityStopped(activity: Activity) {
        if (--started <= 0) {
            started = 0
            handler.removeCallbacks(tick)
            count()
        }
    }

    override fun onActivityResumed(activity: Activity) {
        front = activity
        handler.post { count(); remind() }
    }

    override fun onActivityPaused(activity: Activity) {
        if (front === activity) front = null
        reminder?.dismiss()
        reminder = null
    }

    override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) = Unit
    override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) = Unit
    override fun onActivityDestroyed(activity: Activity) = Unit

    /** Today, the last week and the daily limit, for the settings screen. */
    fun page(activity: Activity): ScrollView {
        val scale = activity.resources.displayMetrics.density
        fun px(dp: Int) = (dp * scale).toInt()
        val column = LinearLayout(activity).apply {
            orientation = LinearLayout.VERTICAL
            setPadding(px(24), px(48), px(24), px(48))
        }
        fun text(words: String, size: Float, color: Int = Color.WHITE, gap: Int = 8) {
            column.addView(TextView(activity).apply {
                text = words
                textSize = size
                setTextColor(color)
                setPadding(0, px(gap), 0, 0)
            })
        }

        fun draw() {
            count()
            column.removeAllViews()
            text("Screen time", 24f, gap = 0)
            text("Today", 14f, Color.LTGRAY, 24)
            text(words(used()), 40f, gap = 0)
            text("Daily limit", 14f, Color.LTGRAY, 24)
            val choices = listOf(0, 15, 30, 45, 60, 90, 120, 180)
            for (minutes in choices) {
                val chosen = limit == minutes * 60_000L
                column.addView(Button(activity).apply {
                    text = (if (chosen) "✓  " else "") + if (minutes == 0) "No limit" else words(minutes * 60_000L)
                    isAllCaps = false
                    setOnClickListener { limit = minutes * 60_000L; draw() }
                }, ViewGroup.LayoutParams.MATCH_PARENT, ViewGroup.LayoutParams.WRAP_CONTENT)
            }
            text("Last 7 days", 14f, Color.LTGRAY, 24)
            for (back in 0..6) {
                val date = Date(System.currentTimeMillis() - back * 86_400_000L)
                val name = if (back == 0) "Today" else SimpleDateFormat("EEEE", Locale.getDefault()).format(date)
                text("$name:  ${words(used(back))}", 16f)
            }
        }
        draw()
        return ScrollView(activity).apply {
            setBackgroundColor(Color.BLACK)
            addView(column)
        }
    }
}

class ScreenTimeActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        setContentView(ScreenTime.page(this))
    }
}
