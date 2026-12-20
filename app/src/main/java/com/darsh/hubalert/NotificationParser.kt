package com.darsh.hubalert

import android.app.Notification
import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.drawable.BitmapDrawable
import android.graphics.drawable.Drawable
import android.graphics.drawable.Icon
import android.os.Build
import android.os.Bundle
import android.service.notification.StatusBarNotification

/** Pulls the text and the snapshot out of another app's notification. */
object NotificationParser {

    class Parsed(
        val title: String,
        val text: String,
        val allText: String,
        val photo: Bitmap?,
        /** "photo" (big picture), "thumbnail" (large icon) or "none". */
        val photoKind: String,
    )

    fun parse(ctx: Context, sbn: StatusBarNotification): Parsed {
        val n = sbn.notification
        val ex = n.extras ?: Bundle()

        val title = (ex.getCharSequence(Notification.EXTRA_TITLE_BIG)
            ?: ex.getCharSequence(Notification.EXTRA_TITLE))?.toString().orEmpty().trim()
        val text = (ex.getCharSequence(Notification.EXTRA_BIG_TEXT)
            ?: ex.getCharSequence(Notification.EXTRA_TEXT))?.toString().orEmpty().trim()

        val parts = mutableListOf(title, text)
        listOf(
            Notification.EXTRA_TITLE, Notification.EXTRA_TEXT, Notification.EXTRA_SUB_TEXT,
            Notification.EXTRA_SUMMARY_TEXT, Notification.EXTRA_INFO_TEXT,
        ).forEach { k -> ex.getCharSequence(k)?.let { parts += it.toString() } }
        ex.getCharSequenceArray(Notification.EXTRA_TEXT_LINES)?.forEach { parts += it.toString() }
        n.tickerText?.let { parts += it.toString() }
        val allText = parts.map { it.trim() }.filter { it.isNotEmpty() }.distinct().joinToString("\n")

        var photo = bitmapFrom(ctx, ex, Notification.EXTRA_PICTURE)
        if (photo == null && Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
            photo = bitmapFrom(ctx, ex, Notification.EXTRA_PICTURE_ICON)
        }
        if (photo != null) return Parsed(title, text, allText, photo, "photo")

        val thumb = bitmapFrom(ctx, ex, Notification.EXTRA_LARGE_ICON_BIG)
            ?: n.getLargeIcon()?.let { iconToBitmap(ctx, it) }
            ?: bitmapFrom(ctx, ex, Notification.EXTRA_LARGE_ICON)
        return Parsed(title, text, allText, thumb, if (thumb != null) "thumbnail" else "none")
    }

    @Suppress("DEPRECATION")
    private fun bitmapFrom(ctx: Context, ex: Bundle, key: String): Bitmap? = try {
        when (val v = ex.get(key)) {
            is Bitmap -> v
            is Icon -> iconToBitmap(ctx, v)
            else -> null
        }
    } catch (e: Exception) {
        null
    }

    private fun iconToBitmap(ctx: Context, icon: Icon): Bitmap? = try {
        icon.loadDrawable(ctx)?.let { drawableToBitmap(it) }
    } catch (e: Exception) {
        null
    }

    private fun drawableToBitmap(d: Drawable): Bitmap? {
        if (d is BitmapDrawable && d.bitmap != null) return d.bitmap
        val w = (if (d.intrinsicWidth > 0) d.intrinsicWidth else 512).coerceAtMost(2048)
        val h = (if (d.intrinsicHeight > 0) d.intrinsicHeight else 512).coerceAtMost(2048)
        val b = Bitmap.createBitmap(w, h, Bitmap.Config.ARGB_8888)
        val c = Canvas(b)
        d.setBounds(0, 0, w, h)
        d.draw(c)
        return b
    }
}
