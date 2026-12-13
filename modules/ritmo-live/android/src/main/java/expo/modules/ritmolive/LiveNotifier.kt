package expo.modules.ritmolive

import android.app.Notification
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.graphics.Paint
import android.graphics.Path
import android.graphics.PathMeasure
import android.graphics.RectF
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.widget.RemoteViews
import java.time.Duration
import java.time.Instant
import java.util.Calendar

/**
 * Builds and posts the ongoing focus notification. Shared by the module (calls
 * from JS) and RitmoLiveReceiver (the X on the card), so the last state is kept
 * in SharedPreferences and the notification can be rebuilt without the app.
 *
 * Two looks (1.12), chosen in Configuración → Temporizador en vivo:
 *  - "card" (optional): MRitmo's own card, like Foco. Black card, task on top,
 *    the time large (a system Chronometer, so it ticks with the app closed),
 *    pause / resume on the left, cancel on the right, the countdown as a ring
 *    around the card. A custom view cannot be a Live Update, so there is no
 *    status-bar chip or Now Bar in this mode.
 *  - "system" (default since 1.12.1, Sebas needs the Now Bar): the Live Update (chip + Now Bar). Android 17: MetricStyle with
 *    the countdown large. Android 16: ProgressStyle, where the system keeps the
 *    clock small in the header.
 */
object LiveNotifier {
  const val CHANNEL_ID = "ritmo_focus_live_v2"
  const val NOTIFICATION_ID = 4417
  private const val EXTRA_REQUEST_PROMOTED = "android.requestPromotedOngoing"
  private const val PREFS = "ritmo_live"

  const val ACTION_CANCEL_TAP = "expo.modules.ritmolive.CANCEL_TAP"
  const val ARM_MS = 3_000L

  data class Live(val title: String, val endsAt: Long?, val remainingMs: Long?, val totalMs: Long)

  var lastBuilt: Notification? = null
  var lastStyle: String = "none"

  /* ─── Stored state ─────────────────────────────────────────────────────── */

  private fun prefs(context: Context) = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)

  fun cardStyle(context: Context) = prefs(context).getString("style", "system") == "card"

  fun setCardStyle(context: Context, card: Boolean) {
    prefs(context).edit().putString("style", if (card) "card" else "system").apply()
  }

  fun save(context: Context, live: Live?) {
    val e = prefs(context).edit()
    if (live == null) e.remove("title").remove("endsAt").remove("remaining").remove("total").remove("armedUntil")
    else e.putString("title", live.title)
      .putLong("endsAt", live.endsAt ?: -1L)
      .putLong("remaining", live.remainingMs ?: -1L)
      .putLong("total", live.totalMs)
    e.apply()
  }

  fun load(context: Context): Live? {
    val p = prefs(context)
    val title = p.getString("title", null) ?: return null
    val endsAt = p.getLong("endsAt", -1L).takeIf { it >= 0 }
    val remaining = p.getLong("remaining", -1L).takeIf { it >= 0 }
    return Live(title, endsAt, remaining, p.getLong("total", 1L))
  }

  /** 1.12.3: the day's % (second metric) and the character sprite (large icon). */
  fun setExtras(context: Context, dayPercent: Int, rows: String, light: String, dark: String) {
    prefs(context).edit()
      .putInt("dayPercent", dayPercent)
      .putString("spriteRows", rows)
      .putString("spriteLight", light)
      .putString("spriteDark", dark)
      .apply()
  }

  private fun dayPercent(context: Context) = prefs(context).getInt("dayPercent", -1)

  /** The character as pixel art (nearest neighbour), colored for the shade's light or dark mode. */
  private fun avatarBitmap(context: Context): Bitmap? = try {
    val p = prefs(context)
    val rows = p.getString("spriteRows", null)?.split("\n")?.filter { it.isNotEmpty() }
    val colorsRaw = p.getString(if (isNight(context)) "spriteDark" else "spriteLight", null)
    if (rows.isNullOrEmpty() || colorsRaw == null) null
    else {
      val colors = colorsRaw.split(",").mapNotNull { pair ->
        val i = pair.indexOf('=')
        if (i != 1) null else pair[0] to Color.parseColor(pair.substring(2))
      }.toMap()
      val w = rows.maxOf { it.length }
      val h = rows.size
      val px = 6
      val side = maxOf(w, h) * px
      val bmp = Bitmap.createBitmap(side, side, Bitmap.Config.ARGB_8888)
      val canvas = Canvas(bmp)
      val paint = Paint().apply { isAntiAlias = false; style = Paint.Style.FILL }
      val ox = (side - w * px) / 2f
      val oy = (side - h * px) / 2f
      rows.forEachIndexed { y, row ->
        row.forEachIndexed { x, ch ->
          val color = colors[ch]
          if (ch != '.' && color != null) {
            paint.color = color
            canvas.drawRect(ox + x * px, oy + y * px, ox + (x + 1) * px, oy + (y + 1) * px, paint)
          }
        }
      }
      bmp
    }
  } catch (_: Throwable) {
    null
  }

  fun armedUntil(context: Context) = prefs(context).getLong("armedUntil", 0L)

  fun setArmedUntil(context: Context, at: Long) {
    prefs(context).edit().putLong("armedUntil", at).apply()
  }

  /* ─── Posting ──────────────────────────────────────────────────────────── */

  fun manager(context: Context) = context.getSystemService(Context.NOTIFICATION_SERVICE) as NotificationManager

  fun cancel(context: Context) {
    manager(context).cancel(NOTIFICATION_ID)
  }

  private fun ensureChannel(context: Context) {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.O) return
    val m = manager(context)
    if (m.getNotificationChannel(CHANNEL_ID) != null) return
    // DEFAULT importance: Live Updates are refused for IMPORTANCE_MIN channels.
    val channel = NotificationChannel(CHANNEL_ID, "Foco en curso", NotificationManager.IMPORTANCE_DEFAULT).apply {
      description = "Temporizador de la tarea en curso, en la barra de estado y la Now Bar."
      setSound(null, null)
      enableVibration(false)
      setShowBadge(false)
    }
    m.createNotificationChannel(channel)
  }

  private fun openAppIntent(context: Context): PendingIntent {
    val intent = Intent(Intent.ACTION_VIEW, Uri.parse("ritmo://foco/completo")).apply {
      setPackage(context.packageName)
      addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_SINGLE_TOP)
    }
    val launch = if (intent.resolveActivity(context.packageManager) != null) intent
      else context.packageManager.getLaunchIntentForPackage(context.packageName) ?: intent
    return PendingIntent.getActivity(context, 0, launch, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
  }

  /** The timer widget's click path, which runs MRitmo's JS in the background (same as the widget buttons). */
  fun widgetClick(context: Context, action: String): Intent {
    val pkg = context.packageName
    return Intent("$pkg.WIDGET_CLICK_LIVE_$action").apply {
      setClassName(pkg, "$pkg.widget.RitmoFoco")
      putExtra("widgetId", -1)
      putExtra("clickAction", action)
      putExtra("clickActionData", Bundle())
    }
  }

  private fun actionIntent(context: Context, action: String, requestCode: Int): PendingIntent =
    PendingIntent.getBroadcast(context, requestCode, widgetClick(context, action), PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)

  /** The X goes to our own receiver first: one tap arms it, the second cancels. */
  private fun cancelTapIntent(context: Context): PendingIntent {
    val intent = Intent(ACTION_CANCEL_TAP).setClass(context, RitmoLiveReceiver::class.java)
    return PendingIntent.getBroadcast(context, 45, intent, PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE)
  }

  @Suppress("DEPRECATION")
  private fun action(context: Context, label: String, action: String, requestCode: Int): Notification.Action =
    Notification.Action.Builder(0, label, actionIntent(context, action, requestCode)).build()

  private fun smallIcon(context: Context): Int {
    val id = context.resources.getIdentifier("notification_icon", "drawable", context.packageName)
    return if (id != 0) id else android.R.drawable.ic_lock_idle_alarm
  }

  private fun isNight(context: Context) =
    (context.resources.configuration.uiMode and Configuration.UI_MODE_NIGHT_MASK) == Configuration.UI_MODE_NIGHT_YES

  /** MRitmo's ink: black on a light shade, white on a dark one (white on white hid the bar before 1.12). */
  private fun ink(context: Context) = if (isNight(context)) Color.WHITE else 0xFF0A0A0B.toInt()

  @Suppress("DEPRECATION")
  fun post(context: Context, live: Live) {
    ensureChannel(context)
    val now = System.currentTimeMillis()
    val card = cardStyle(context)
    val armed = card && armedUntil(context) > now
    val builder = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) Notification.Builder(context, CHANNEL_ID) else Notification.Builder(context)

    builder
      .setSmallIcon(smallIcon(context))
      .setContentTitle(live.title)
      .setContentIntent(openAppIntent(context))
      .setOngoing(true)
      .setOnlyAlertOnce(true)
      .setColorized(false)
      .setColor(ink(context))
      .setCategory(Notification.CATEGORY_PROGRESS)
      .setVisibility(Notification.VISIBILITY_PUBLIC)

    val remaining: Long
    if (live.endsAt != null) {
      remaining = (live.endsAt - now).coerceAtLeast(0L)
      builder
        // The end time is the one thing the small system clock does not say.
        .setContentText("Termina ${clockLabel(live.endsAt)}")
        .setWhen(live.endsAt)
        .setShowWhen(!card)
        .setUsesChronometer(!card)
        .addAction(action(context, "+5 min", "PLUS5", 41))
      // On the card, pause / resume is the round button on the left.
      if (!card) builder.addAction(action(context, "Pausar", "PAUSE", 42))
      builder.addAction(action(context, "Terminé", "DONE", 43))
      if (!card && Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) builder.setChronometerCountDown(true)
      if (remaining > 0 && Build.VERSION.SDK_INT >= Build.VERSION_CODES.O) builder.setTimeoutAfter(remaining + 60_000L)
    } else {
      remaining = live.remainingMs ?: 0L
      val minutes = (remaining + 59_999L) / 60_000L
      builder
        .setContentText("En pausa · quedan $minutes min")
        .setShowWhen(false)
      if (!card) builder.addAction(action(context, "Seguir", "START", 44))
      builder.addAction(action(context, "Terminé", "DONE", 43))
    }

    lastStyle = "standard"
    if (!card) avatarBitmap(context)?.let { builder.setLargeIcon(android.graphics.drawable.Icon.createWithBitmap(it)) }
    if (card) applyCard(context, builder, live, remaining, armed)
    else if (Build.VERSION.SDK_INT >= 36) applyLiveUpdate(context, builder, live, remaining)
    else builder.extras.putBoolean(EXTRA_REQUEST_PROMOTED, true)

    val notification = builder.build()
    lastBuilt = notification
    manager(context).notify(NOTIFICATION_ID, notification)
  }

  /* ─── Card (1.12) ──────────────────────────────────────────────────────── */

  private fun clockLabel(at: Long): String {
    val cal = Calendar.getInstance().apply { timeInMillis = at }
    val h = cal.get(Calendar.HOUR_OF_DAY)
    val m = cal.get(Calendar.MINUTE)
    val h12 = if (h % 12 == 0) 12 else h % 12
    return "$h12:${m.toString().padStart(2, '0')} ${if (h >= 12) "p. m." else "a. m."}"
  }

  private fun shortMinutes(ms: Long): String {
    val m = Math.round(ms / 60_000.0)
    if (m < 60) return "${m}m"
    val rest = m % 60
    return if (rest == 0L) "${m / 60}h" else "${m / 60}h ${rest}m"
  }

  @Suppress("DEPRECATION")
  private fun applyCard(context: Context, builder: Notification.Builder, live: Live, remaining: Long, armed: Boolean) {
    val pkg = context.packageName
    val running = live.endsAt != null
    val base = SystemClock.elapsedRealtime() + remaining
    val left = (remaining.toFloat() / live.totalMs.coerceAtLeast(1L)).coerceIn(0f, 1f)

    val big = RemoteViews(pkg, R.layout.ritmo_live_card)
    big.setTextViewText(R.id.ritmo_live_title, live.title)
    big.setChronometer(R.id.ritmo_live_clock, base, null, running)
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) big.setChronometerCountDown(R.id.ritmo_live_clock, true)

    // Left: pause while running (quiet), play when paused (filled, the main action).
    if (running) {
      big.setImageViewResource(R.id.ritmo_live_primary, R.drawable.ritmo_live_ic_pause)
      big.setInt(R.id.ritmo_live_primary, "setBackgroundResource", R.drawable.ritmo_live_circle_soft)
      big.setInt(R.id.ritmo_live_primary, "setColorFilter", Color.WHITE)
      big.setOnClickPendingIntent(R.id.ritmo_live_primary, actionIntent(context, "PAUSE", 42))
      big.setContentDescription(R.id.ritmo_live_primary, "Pausar")
    } else {
      big.setImageViewResource(R.id.ritmo_live_primary, R.drawable.ritmo_live_ic_play)
      big.setInt(R.id.ritmo_live_primary, "setBackgroundResource", R.drawable.ritmo_live_circle_white)
      big.setInt(R.id.ritmo_live_primary, "setColorFilter", 0xFF0A0A0B.toInt())
      big.setOnClickPendingIntent(R.id.ritmo_live_primary, actionIntent(context, "START", 44))
      big.setContentDescription(R.id.ritmo_live_primary, "Seguir")
    }

    // Right: cancel. First tap arms it (solid red), the second within 3 s cancels.
    big.setInt(R.id.ritmo_live_cancel, "setBackgroundResource", if (armed) R.drawable.ritmo_live_circle_red else R.drawable.ritmo_live_circle_red_soft)
    big.setInt(R.id.ritmo_live_cancel, "setColorFilter", if (armed) Color.WHITE else 0xFFFF453A.toInt())
    big.setOnClickPendingIntent(R.id.ritmo_live_cancel, cancelTapIntent(context))
    big.setContentDescription(R.id.ritmo_live_cancel, if (armed) "Confirmar cancelar el foco" else "Cancelar el foco")

    val meta = when {
      armed -> "Toca la X otra vez para cancelar"
      running -> "${clockLabel(live.endsAt!!)} · bloque de ${shortMinutes(live.totalMs)}"
      else -> "En pausa"
    }
    big.setTextViewText(R.id.ritmo_live_meta, meta)
    big.setTextColor(R.id.ritmo_live_meta, if (armed) 0xFFFF453A.toInt() else 0x8CFFFFFF.toInt())
    big.setViewVisibility(R.id.ritmo_live_meta_icon, if (armed) android.view.View.GONE else android.view.View.VISIBLE)
    big.setImageViewResource(R.id.ritmo_live_meta_icon, if (running) R.drawable.ritmo_live_ic_bell else R.drawable.ritmo_live_ic_pause)
    big.setInt(R.id.ritmo_live_meta_icon, "setColorFilter", 0x8CFFFFFF.toInt())

    ringBitmap(context, left)?.let { big.setImageViewBitmap(R.id.ritmo_live_ring, it) }

    val small = RemoteViews(pkg, R.layout.ritmo_live_small)
    small.setTextViewText(R.id.ritmo_live_title, live.title)
    small.setChronometer(R.id.ritmo_live_clock, base, null, running)
    if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.N) small.setChronometerCountDown(R.id.ritmo_live_clock, true)

    builder
      .setStyle(Notification.DecoratedCustomViewStyle())
      .setCustomContentView(small)
      .setCustomBigContentView(big)
    lastStyle = "card"
  }

  /**
   * The countdown ring as an 8-bit alpha mask (tinted white by the layout):
   * the track at 16 %, the time left fully lit, draining clockwise from the
   * top center. Sized to the card's real proportions, at 75 % density to keep
   * the notification light.
   */
  private fun ringBitmap(context: Context, left: Float): Bitmap? = try {
    val dm = context.resources.displayMetrics
    val scale = dm.density * 0.75f
    val widthDp = (dm.widthPixels / dm.density - 64f).coerceIn(240f, 520f)
    val w = (widthDp * scale).toInt()
    val h = (172f * scale).toInt()
    val bmp = Bitmap.createBitmap(w, h, Bitmap.Config.ALPHA_8)
    val canvas = Canvas(bmp)
    val stroke = 4.5f * scale
    val inset = 8f * scale + stroke / 2f
    val r = 30f * scale - inset
    val rect = RectF(inset, inset, w - inset, h - inset)

    // Clockwise from the top center, like the app's card.
    val path = Path().apply {
      moveTo(w / 2f, rect.top)
      lineTo(rect.right - r, rect.top)
      arcTo(RectF(rect.right - 2 * r, rect.top, rect.right, rect.top + 2 * r), 270f, 90f)
      lineTo(rect.right, rect.bottom - r)
      arcTo(RectF(rect.right - 2 * r, rect.bottom - 2 * r, rect.right, rect.bottom), 0f, 90f)
      lineTo(rect.left + r, rect.bottom)
      arcTo(RectF(rect.left, rect.bottom - 2 * r, rect.left + 2 * r, rect.bottom), 90f, 90f)
      lineTo(rect.left, rect.top + r)
      arcTo(RectF(rect.left, rect.top, rect.left + 2 * r, rect.top + 2 * r), 180f, 90f)
      close()
    }
    val paint = Paint(Paint.ANTI_ALIAS_FLAG).apply {
      style = Paint.Style.STROKE
      strokeWidth = stroke
      strokeCap = Paint.Cap.ROUND
    }
    paint.alpha = 41
    canvas.drawPath(path, paint)
    if (left > 0.002f) {
      val measure = PathMeasure(path, false)
      val length = measure.length
      val lit = Path()
      measure.getSegment((1f - left) * length, length, lit, true)
      paint.alpha = 255
      canvas.drawPath(lit, paint)
    }
    bmp
  } catch (_: Throwable) {
    null
  }

  /* ─── System Live Update ───────────────────────────────────────────────── */

  /**
   * Android 17 (One UI 9): MetricStyle with a single countdown metric, so the
   * time fills the expanded Live Update. Built by reflection (compiles with SDK 36).
   */
  private fun applyMetricStyle(context: Context, builder: Notification.Builder, live: Live, remaining: Long): Boolean {
    if (Build.VERSION.SDK_INT < 37) return false
    return try {
      val metricCls = Class.forName("android.app.Notification\$Metric")
      val valueCls = Class.forName("android.app.Notification\$Metric\$MetricValue")
      val diffCls = Class.forName("android.app.Notification\$Metric\$TimeDifference")
      val styleCls = Class.forName("android.app.Notification\$MetricStyle")
      val format = diffCls.getField("FORMAT_CHRONOMETER").getInt(null)
      val value = if (live.endsAt != null) {
        diffCls.getMethod("forTimer", Instant::class.java, Int::class.javaPrimitiveType)
          .invoke(null, Instant.ofEpochMilli(live.endsAt), format)
      } else {
        diffCls.getMethod("forPausedTimer", Duration::class.java, Int::class.javaPrimitiveType)
          .invoke(null, Duration.ofMillis(remaining), format)
      }
      val label = if (live.endsAt != null) "Quedan" else "En pausa"
      // The label is a CharSequence (looking it up as String made this fail until 1.12.2,
      // so Android 17 phones fell back to the progress bar).
      val metric = metricCls.getConstructor(valueCls, CharSequence::class.java).newInstance(value, label)
      val style = styleCls.getConstructor().newInstance()
      styleCls.getMethod("addMetric", metricCls).invoke(style, metric)
      // 1.12.3: the day's % beside the countdown (Android gives both the same width).
      val pct = dayPercent(context)
      if (pct >= 0) {
        try {
          val textCls = Class.forName("android.app.Notification\$Metric\$FixedText")
          val dayValue = textCls.getConstructor(CharSequence::class.java).newInstance("$pct %")
          val dayMetric = metricCls.getConstructor(valueCls, CharSequence::class.java).newInstance(dayValue, "Día")
          styleCls.getMethod("addMetric", metricCls).invoke(style, dayMetric)
        } catch (_: Throwable) {
        }
      }
      // The countdown is the metric the status-bar chip should show.
      try {
        styleCls.getMethod("setCriticalMetric", Int::class.javaPrimitiveType).invoke(style, 0)
      } catch (_: Throwable) {
      }
      builder.setStyle(style as Notification.Style)
      // The big metric already counts down: no second, small clock in the header (1.12.3).
      builder.setUsesChronometer(false).setShowWhen(false)
      lastStyle = "metric"
      true
    } catch (_: Throwable) {
      false
    }
  }

  private fun applyLiveUpdate(context: Context, builder: Notification.Builder, live: Live, remaining: Long) {
    val total = live.totalMs.coerceAtLeast(1L)
    val done = ((total - remaining).coerceIn(0L, total) * 1000L / total).toInt()
    if (!applyMetricStyle(context, builder, live, remaining)) {
      try {
        val style = Notification.ProgressStyle()
          .setStyledByProgress(true)
          .setProgressSegments(listOf(Notification.ProgressStyle.Segment(1000).setColor(ink(context))))
          .setProgress(done)
        builder.setStyle(style)
        lastStyle = "progress"
      } catch (_: Throwable) {
      }
    }

    // setRequestPromotedOngoing arrived in API 36.1; the extra works on 36.0 too.
    builder.extras.putBoolean(EXTRA_REQUEST_PROMOTED, true)
    try {
      builder.javaClass.getMethod("setRequestPromotedOngoing", Boolean::class.javaPrimitiveType).invoke(builder, true)
    } catch (_: Exception) {
    }

    if (live.endsAt == null) {
      val minutes = (remaining + 59_999L) / 60_000L
      try {
        builder.setShortCriticalText("${minutes}m")
      } catch (_: Throwable) {
      }
    }
  }
}
