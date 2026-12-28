package expo.modules.ritmolive

import android.content.ContentProvider
import android.content.ContentValues
import android.content.Context
import android.content.pm.PackageManager
import android.database.Cursor
import android.database.MatrixCursor
import android.database.sqlite.SQLiteDatabase
import android.net.Uri
import android.os.Binder
import android.os.Build
import org.json.JSONArray
import org.json.JSONObject
import java.util.Calendar

/**
 * 1.14 · Today's tasks and habits for Inmerso, Sebas's launcher, inside the phone.
 *
 * Tasks are private (CONTEXTO §2), so this is as narrow as it can be:
 *  - read only, and only today: title, minutes, time and whether it is done.
 *  - only for the package com.sebas.inmerso signed with Inmerso's own key. Any
 *    other app gets a SecurityException, even one that copies the package name.
 *
 * It reads AsyncStorage's own database (RKStorage) instead of keeping a copy, so
 * it is right whoever made the last change: the app, a widget, a notification or
 * an order from Claude. If AsyncStorage is ever upgraded or switched to its
 * "next" storage, check the file and table names below.
 */
class TodayProvider : ContentProvider() {
  override fun onCreate() = true

  private fun trusted(context: Context): Boolean {
    if (Build.VERSION.SDK_INT < Build.VERSION_CODES.P || callingPackage != READER) return false
    return context.packageManager.hasSigningCertificate(Binder.getCallingUid(), READER_KEY, PackageManager.CERT_INPUT_SHA256)
  }

  override fun query(uri: Uri, projection: Array<out String>?, selection: String?, args: Array<out String>?, order: String?): Cursor {
    val context = context ?: throw SecurityException("Sin contexto")
    if (!trusted(context)) throw SecurityException("Las tareas de MRitmo son privadas")
    val out = MatrixCursor(arrayOf("kind", "title", "minutes", "at", "done"))
    val today = dayKey()
    stored(context) { read ->
      read(TASKS)?.let { raw ->
        each(raw) { t ->
          if (t.optString("day") == today) {
            out.addRow(arrayOf<Any?>("task", t.optString("title"), t.optInt("minutes"), if (t.isNull("at")) null else t.optLong("at"), if (t.optBoolean("done")) 1 else 0))
          }
        }
      }
      read(HABITS)?.let { raw ->
        each(raw) { h ->
          val checks = h.optJSONArray("checks") ?: JSONArray()
          val done = (0 until checks.length()).any { checks.optString(it) == today }
          out.addRow(arrayOf<Any?>("habit", h.optString("title"), 0, if (h.isNull("time")) null else atToday(h.optString("time")), if (done) 1 else 0))
        }
      }
    }
    return out
  }

  private fun each(raw: String, use: (JSONObject) -> Unit) {
    val list = runCatching { JSONArray(raw) }.getOrNull() ?: return
    for (i in 0 until list.length()) list.optJSONObject(i)?.let(use)
  }

  private fun stored(context: Context, use: ((String) -> String?) -> Unit) {
    val file = context.getDatabasePath("RKStorage")
    if (!file.exists()) return
    // Read-write only so SQLite can open a write-ahead log; nothing here writes.
    val db = SQLiteDatabase.openDatabase(file.path, null, SQLiteDatabase.OPEN_READWRITE or SQLiteDatabase.NO_LOCALIZED_COLLATORS)
    db.use {
      use { key ->
        it.rawQuery("SELECT value FROM catalystLocalStorage WHERE key = ?", arrayOf(key)).use { c -> if (c.moveToFirst()) c.getString(0) else null }
      }
    }
  }

  private fun dayKey(): String {
    val c = Calendar.getInstance()
    return String.format(java.util.Locale.US, "%04d-%02d-%02d", c.get(Calendar.YEAR), c.get(Calendar.MONTH) + 1, c.get(Calendar.DAY_OF_MONTH))
  }

  private fun atToday(time: String): Long? {
    val (h, m) = time.split(":").mapNotNull { it.toIntOrNull() }.takeIf { it.size == 2 } ?: return null
    return Calendar.getInstance().apply {
      set(Calendar.HOUR_OF_DAY, h); set(Calendar.MINUTE, m); set(Calendar.SECOND, 0); set(Calendar.MILLISECOND, 0)
    }.timeInMillis
  }

  override fun getType(uri: Uri): String? = null
  override fun insert(uri: Uri, values: ContentValues?): Uri? = null
  override fun delete(uri: Uri, selection: String?, args: Array<out String>?) = 0
  override fun update(uri: Uri, values: ContentValues?, selection: String?, args: Array<out String>?) = 0

  private companion object {
    const val TASKS = "ritmo.tasks.v1"
    const val HABITS = "ritmo.habits.v1"
    const val READER = "com.sebas.inmerso"

    /** SHA-256 of Inmerso's signing certificate (public by nature: it is inside its APK). */
    val READER_KEY: ByteArray = "1ee4b1a118d36447eaa53375ab684c780b4579534a50c0568d33a7a3b37be91a"
      .chunked(2).map { it.toInt(16).toByte() }.toByteArray()
  }
}
