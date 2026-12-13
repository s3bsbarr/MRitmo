package expo.modules.ritmolive

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.graphics.Color
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.Handler
import android.os.Looper
import android.provider.Settings
import android.view.WindowManager
import expo.modules.kotlin.modules.Module
import expo.modules.kotlin.modules.ModuleDefinition
import java.time.Duration
import java.time.Instant

/**
 * Ongoing focus-timer notification, built to qualify as a Live Update
 * (status-bar chip + Samsung Now Bar on One UI 8 and 9):
 *  - ongoing, with a title, not colorized, no custom views, not a group summary
 *  - Android 17+: MetricStyle with one countdown metric. The system draws it
 *    large and counts it down by itself; it is the Live Update template meant
 *    for timers. Built by reflection so the module still compiles with SDK 36.
 *  - Android 16: ProgressStyle (the style Google's own Live Update sample uses)
 *  - promotion requested through the API and the extra
 *  - POST_PROMOTED_NOTIFICATIONS declared in the manifest
 * Below Android 16 it is a regular ongoing notification with a system countdown.
 * Tapping it opens MRitmo's full-screen timer (ritmo://foco/completo).
 */
typealias Live = LiveNotifier.Live

class RitmoLiveModule : Module() {
  private val context: Context
    get() = requireNotNull(appContext.reactContext) { "React context unavailable" }

  private val handler = Handler(Looper.getMainLooper())
  private var current: Live? = null

  /** While a block runs, refresh the progress bar every 30 s (the countdown itself is drawn by the system). */
  private val tick = object : Runnable {
    override fun run() {
      val live = current ?: return
      val endsAt = live.endsAt ?: return
      if (System.currentTimeMillis() >= endsAt) return
      post(live)
      handler.postDelayed(this, 30_000L)
    }
  }

  override fun definition() = ModuleDefinition {
    Name("RitmoLive")

    Function("start") { title: String, endsAt: Double, totalMs: Double ->
      handler.removeCallbacks(tick)
      current = Live(title, endsAt.toLong(), null, totalMs.toLong())
      post(current!!)
      handler.postDelayed(tick, 30_000L)
    }

    Function("pause") { title: String, remainingMs: Double, totalMs: Double ->
      handler.removeCallbacks(tick)
      current = Live(title, null, remainingMs.toLong(), totalMs.toLong())
      post(current!!)
    }

    Function("stop") {
      handler.removeCallbacks(tick)
      current = null
      LiveNotifier.save(context, null)
      LiveNotifier.cancel(context)
    }

    /** 1.12.3: day % and the character for the Now Bar; used by the next start/pause. */
    Function("setExtras") { dayPercent: Int, rows: String, light: String, dark: String ->
      LiveNotifier.setExtras(context, dayPercent, rows, light, dark)
    }

    /** 1.12: "card" (MRitmo's own card, default) or "system" (Live Update: chip + Now Bar). */
    Function("getStyle") {
      if (LiveNotifier.cardStyle(context)) "card" else "system"
    }

    Function("setStyle") { style: String ->
      LiveNotifier.setCardStyle(context, style != "system")
      current?.let { post(it) }
    }

    /** What the system decided about our timer, to show in Settings and debug the Now Bar. */
    Function("diagnose") {
      val sdk = Build.VERSION.SDK_INT
      val canPost: Boolean? = if (sdk >= 36) callBool(manager(), "canPostPromotedNotifications") else null
      val promotable: Boolean? = if (sdk >= 36) LiveNotifier.lastBuilt?.let { callBool(it, "hasPromotableCharacteristics") } else null
      var active = false
      var promoted: Boolean? = null
      try {
        val sbn = manager().activeNotifications.firstOrNull { it.id == NOTIFICATION_ID }
        if (sbn != null) {
          active = true
          val flag = try { Notification::class.java.getField("FLAG_PROMOTED_ONGOING").getInt(null) } catch (_: Exception) { 0x00040000 }
          promoted = (sbn.notification.flags and flag) != 0
        }
      } catch (_: Exception) {
      }
      mapOf(
        "sdk" to sdk,
        "style" to LiveNotifier.lastStyle,
        "manufacturer" to Build.MANUFACTURER,
        "canPost" to canPost,
        "promotable" to promotable,
        "active" to active,
        "promoted" to promoted,
      )
    }

    /** Opens the phone's email app (its inbox, not a new message). Throws if there is none. */
    Function("openEmailApp") {
      val intent = Intent.makeMainSelectorActivity(Intent.ACTION_MAIN, Intent.CATEGORY_APP_EMAIL)
        .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
      requireNotNull(intent.resolveActivity(context.packageManager)) { "No email app" }
      context.startActivity(intent)
    }

    /** Keeps the screen on while the full-screen timer is open. */
    Function("keepScreenOn") { on: Boolean ->
      val activity = appContext.currentActivity ?: return@Function
      activity.runOnUiThread {
        if (on) activity.window.addFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
        else activity.window.clearFlags(WindowManager.LayoutParams.FLAG_KEEP_SCREEN_ON)
      }
    }

    /** Opens the per-app Live Updates switch (Android 16), or the app's notification settings. */
    Function("openPromotionSettings") {
      val pkg = context.packageName
      val candidates = listOf(
        Intent("android.settings.APP_NOTIFICATION_PROMOTION_SETTINGS").putExtra(Settings.EXTRA_APP_PACKAGE, pkg),
        Intent(Settings.ACTION_APP_NOTIFICATION_SETTINGS).putExtra(Settings.EXTRA_APP_PACKAGE, pkg),
        Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$pkg")),
      )
      val intent = candidates.first { it.resolveActivity(context.packageManager) != null }
      intent.addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
      context.startActivity(intent)
    }
  }

  private fun callBool(target: Any, method: String): Boolean? =
    try { target.javaClass.getMethod(method).invoke(target) as Boolean } catch (_: Exception) { null }

  private fun manager() = LiveNotifier.manager(context)

  private fun post(live: Live) {
    LiveNotifier.save(context, live)
    LiveNotifier.post(context, live)
  }

  companion object {
    private const val NOTIFICATION_ID = LiveNotifier.NOTIFICATION_ID
  }
}
