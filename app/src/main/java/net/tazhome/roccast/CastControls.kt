package net.tazhome.roccast

import android.Manifest
import android.appwidget.AppWidgetManager
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import android.service.quicksettings.TileService
import androidx.core.content.ContextCompat
import androidx.core.content.edit

/**
 * Shared cast controls for the app screen, the Quick Settings tile and the widget:
 * the last receiver used, start/stop intents, and refreshing the tile and widgets
 * when the cast state changes.
 */
object CastControls {

    private const val PREFS = "cast"

    /** The receiver the last cast went to, or null if the app has never cast. */
    fun lastReceiver(context: Context): Receiver? {
        val p = context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
        val host = p.getString("lastHost", null) ?: return null
        return Receiver(p.getString("lastName", host) ?: host, host, p.getInt("lastPort", 10001))
    }

    /** Name a quick cast would go to: the last receiver, else the one picked in the app. */
    fun quickTargetName(context: Context): String? =
        lastReceiver(context)?.name
            ?: context.getSharedPreferences(PREFS, Context.MODE_PRIVATE)
                .getString("receiver", null)?.takeIf { it != "manual" }

    fun saveLastReceiver(context: Context, r: Receiver) {
        context.getSharedPreferences(PREFS, Context.MODE_PRIVATE).edit {
            putString("lastName", r.name)
            putString("lastHost", r.host)
            putInt("lastPort", r.port)
        }
        refreshSurfaces(context)
    }

    /** Runtime permissions casting needs that aren't granted yet. */
    fun missingPermissions(context: Context): List<String> {
        val needed = mutableListOf(Manifest.permission.RECORD_AUDIO)
        if (Build.VERSION.SDK_INT >= 33) needed += Manifest.permission.POST_NOTIFICATIONS
        if (Build.VERSION.SDK_INT >= 37) needed += Manifest.permission.ACCESS_LOCAL_NETWORK
        return needed.filter {
            ContextCompat.checkSelfPermission(context, it) != PackageManager.PERMISSION_GRANTED
        }
    }

    /** Start the cast service with a granted projection. Must be called from the foreground. */
    fun start(context: Context, resultCode: Int, data: Intent, r: Receiver) {
        saveLastReceiver(context, r)
        val intent = Intent(context, CastService::class.java)
            .setAction(CastService.ACTION_START)
            .putExtra(CastService.EXTRA_RESULT_CODE, resultCode)
            .putExtra(CastService.EXTRA_RESULT_DATA, data)
            .putExtra(CastService.EXTRA_NAME, r.name)
            .putExtra(CastService.EXTRA_HOST, r.host)
            .putExtra(CastService.EXTRA_PORT, r.port)
        ContextCompat.startForegroundService(context, intent)
    }

    fun stopIntent(context: Context): Intent =
        Intent(context, CastService::class.java).setAction(CastService.ACTION_STOP)

    /** Opens the consent prompt and casts to the last receiver. */
    fun quickStartIntent(context: Context): Intent =
        Intent(context, QuickCastActivity::class.java)
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_NO_ANIMATION)

    /** Update the Quick Settings tile and all home screen widgets. */
    fun refreshSurfaces(context: Context) {
        val app = context.applicationContext
        runCatching {
            TileService.requestListeningState(app, ComponentName(app, CastTileService::class.java))
        }
        val awm = AppWidgetManager.getInstance(app)
        val ids = awm.getAppWidgetIds(ComponentName(app, CastWidget::class.java))
        if (ids.isNotEmpty()) CastWidget.update(app, awm, ids)
    }
}
