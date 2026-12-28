package app.coco.messenger.ui.screens

import android.content.Context
import androidx.compose.runtime.getValue
import androidx.compose.runtime.setValue
import app.coco.core.common.CocoTime

/** "14:05" today, "Dec 16" this year, "Dec 16, 2025" before that (core:common CocoTime). */
fun formatTime(context: Context, millis: Long): String = CocoTime.short(context, millis)
