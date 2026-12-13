package expo.modules.ritmolive

import android.content.BroadcastReceiver
import android.content.Context
import android.content.Intent
import android.os.Handler
import android.os.Looper

/**
 * The X on the notification card. One tap arms it for 3 s (red, "Toca la X otra
 * vez para cancelar"); a second tap in that window cancels the focus through the
 * same background path as the other buttons (CANCEL), so the app, widgets and
 * notification stay in sync. Works with MRitmo closed.
 */
class RitmoLiveReceiver : BroadcastReceiver() {
  override fun onReceive(context: Context, intent: Intent) {
    if (intent.action != LiveNotifier.ACTION_CANCEL_TAP) return
    val app = context.applicationContext
    val now = System.currentTimeMillis()

    if (LiveNotifier.armedUntil(app) > now) {
      LiveNotifier.setArmedUntil(app, 0L)
      LiveNotifier.save(app, null)
      LiveNotifier.cancel(app)
      app.sendBroadcast(LiveNotifier.widgetClick(app, "CANCEL"))
      return
    }

    val live = LiveNotifier.load(app) ?: return
    LiveNotifier.setArmedUntil(app, now + LiveNotifier.ARM_MS)
    LiveNotifier.post(app, live)

    // Disarm after 3 s if nothing happened (the receiver may stay alive ~10 s with goAsync).
    val pending = goAsync()
    Handler(Looper.getMainLooper()).postDelayed({
      try {
        if (LiveNotifier.armedUntil(app) in 1..System.currentTimeMillis()) {
          LiveNotifier.setArmedUntil(app, 0L)
          LiveNotifier.load(app)?.let { LiveNotifier.post(app, it) }
        }
      } finally {
        pending.finish()
      }
    }, LiveNotifier.ARM_MS + 100L)
  }
}
