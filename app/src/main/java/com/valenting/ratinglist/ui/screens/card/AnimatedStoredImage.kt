package com.valenting.ratinglist.ui.screens.card

import android.content.Context
import android.graphics.drawable.Animatable
import android.graphics.drawable.Drawable
import android.view.View
import android.widget.ImageView
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.boundsInWindow
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.viewinterop.AndroidView
import com.valenting.ratinglist.data.images.LegacyGifDrawable

/** Use the platform drawable host, including its frame callbacks. It never
 * owns a tap/pan gesture: the surrounding Compose field or gallery does. */
@Composable
internal fun AnimatedStoredImage(drawable: Drawable, description: String, playing: Boolean, modifier: Modifier = Modifier) {
    var visible by remember { mutableStateOf(false) }
    AndroidView(factory = { PlaybackImageView(it) }, modifier = modifier
        .onGloballyPositioned { val bounds = it.boundsInWindow(); visible = bounds.width > 0f && bounds.height > 0f }
        .semantics { contentDescription = description; role = Role.Image }.testTag("animatedImage"),
        onReset = null,
        onRelease = { it.release() },
        update = { it.bind(drawable, playing && visible) })
}

internal class PlaybackImageView(context: Context) : ImageView(context) {
    private var requested = false
    init {
        scaleType = ScaleType.FIT_CENTER
        isClickable = false
        isFocusable = false
        isLongClickable = false
        isContextClickable = false
        importantForAccessibility = View.IMPORTANT_FOR_ACCESSIBILITY_NO
    }

    fun bind(image: Drawable, play: Boolean) {
        requested = play
        if (drawable !== image) {
            (drawable as? Animatable)?.stop()
            setLayerType(if (image is LegacyGifDrawable) View.LAYER_TYPE_SOFTWARE else View.LAYER_TYPE_NONE, null)
            setImageDrawable(image)
        }
        refreshPlayback()
    }

    fun release() { requested = false; (drawable as? Animatable)?.stop(); setImageDrawable(null) }
    private fun refreshPlayback() {
        val animation = drawable as? Animatable ?: return
        val shouldPlay = requested && isAttachedToWindow && isShown && windowVisibility == VISIBLE && hasWindowFocus()
        if (shouldPlay && !animation.isRunning) animation.start()
        else if (!shouldPlay && animation.isRunning) animation.stop()
    }
    override fun onAttachedToWindow() { super.onAttachedToWindow(); refreshPlayback() }
    override fun onDetachedFromWindow() { (drawable as? Animatable)?.stop(); super.onDetachedFromWindow() }
    override fun onWindowFocusChanged(hasWindowFocus: Boolean) { super.onWindowFocusChanged(hasWindowFocus); refreshPlayback() }
    override fun onWindowVisibilityChanged(visibility: Int) { super.onWindowVisibilityChanged(visibility); refreshPlayback() }
    override fun onVisibilityAggregated(isVisible: Boolean) { super.onVisibilityAggregated(isVisible); refreshPlayback() }
}
