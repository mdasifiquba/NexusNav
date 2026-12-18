package com.example.mycompose.mouse.ui

import android.app.PendingIntent
import android.appwidget.AppWidgetManager
import android.appwidget.AppWidgetProvider
import android.content.ComponentName
import android.content.Context
import android.content.Intent
import android.util.Log
import android.view.View
import android.widget.RemoteViews
import androidx.core.service.quicksettings.PendingIntentActivityWrapper
import com.example.mycompose.mouse.R
import com.example.mycompose.mouse.capture.LiveSessionService

/**
 * Home screen 1x1 widget providing one-tap voice + screen session start/stop.
 */
class StartWidget : AppWidgetProvider() {

    override fun onUpdate(context: Context, appWidgetManager: AppWidgetManager, appWidgetIds: IntArray) {
        appWidgetManager.updateAppWidget(appWidgetIds, buildRemoteViews(context))
    }

    override fun onReceive(context: Context, intent: Intent) {
        if (intent.action == ACTION_TOGGLE_STOP) {
            LiveSessionService.activeInstance?.endSession()
            refresh(context)
            return
        }
        super.onReceive(context, intent)
    }

    companion object {
        private const val TAG = "MouseStartWidget"
        private const val ACTION_TOGGLE_STOP = "com.example.mycompose.mouse.WIDGET_STOP"

        fun requestPin(context: Context): Boolean {
            val manager = AppWidgetManager.getInstance(context)
            val provider = ComponentName(context, StartWidget::class.java)
            return manager.isRequestPinAppWidgetSupported &&
                manager.requestPinAppWidget(provider, null, null)
        }

        fun hasPinnedWidget(context: Context): Boolean {
            val manager = AppWidgetManager.getInstance(context)
            val provider = ComponentName(context, StartWidget::class.java)
            return manager.getAppWidgetIds(provider).isNotEmpty()
        }

        fun refresh(context: Context) {
            try {
                val manager = AppWidgetManager.getInstance(context)
                val provider = ComponentName(context, StartWidget::class.java)
                manager.updateAppWidget(provider, buildRemoteViews(context))
            } catch (e: RuntimeException) {
                Log.w(TAG, "Widget refresh failed: ${e.javaClass.simpleName}")
            }
        }

        fun startAction(context: Context): PendingIntentActivityWrapper {
            val intent = Intent()
                .setClassName(context, "${context.packageName}.WidgetStart")
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)
            return PendingIntentActivityWrapper(context, 0, intent, 0, false)
        }

        private fun stopPendingIntent(context: Context): PendingIntent {
            val intent = Intent(context, StartWidget::class.java).setAction(ACTION_TOGGLE_STOP)
            return PendingIntent.getBroadcast(
                context,
                1,
                intent,
                PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
            )
        }

        private fun buildRemoteViews(context: Context): RemoteViews {
            val live = LiveSessionService.activeInstance != null
            val tapIntent = if (live) {
                stopPendingIntent(context)
            } else {
                checkNotNull(startAction(context).pendingIntent)
            }
            return RemoteViews(context.packageName, R.layout.start_widget).apply {
                setViewVisibility(R.id.widget_start, View.VISIBLE)
                setFloat(R.id.widget_icon, "setAlpha", if (live) 0.45f else 1.0f)
                setContentDescription(
                    R.id.widget_start,
                    context.getString(if (live) R.string.stop_voice else R.string.widget_name),
                )
                setOnClickPendingIntent(R.id.widget_start, tapIntent)
            }
        }
    }
}
