package com.valenting.ratinglist.ui.screens.card

import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.unit.dp
import kotlin.math.abs
import com.valenting.ratinglist.domain.CardDragIntent
import com.valenting.ratinglist.domain.cardDragIntent

/** The parent decides at Initial pass, before the vertical list can consume diagonal drags.
 * Vertical drags are never consumed here; small motions and multi-touch never change card. */
internal fun Modifier.cardDetailSwipe(cardId: String, onSwipe: (Boolean) -> Unit): Modifier = pointerInput(cardId) {
    awaitEachGesture {
        val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
        var intent = CardDragIntent.UNDECIDED
        while (true) {
            val event = awaitPointerEvent(PointerEventPass.Initial)
            if (event.changes.size != 1) break
            val change = event.changes.single()
            if (change.id != down.id) break
            val distance = change.position - down.position
            if (intent == CardDragIntent.UNDECIDED) {
                intent = cardDragIntent(distance.x, distance.y, viewConfiguration.touchSlop)
            }
            if (intent == CardDragIntent.VERTICAL) break
            if (intent == CardDragIntent.HORIZONTAL) {
                change.consume()
                if (!change.pressed && abs(distance.x) >= 48.dp.toPx()) onSwipe(distance.x < 0f)
            }
            if (!change.pressed) break
        }
    }
}
