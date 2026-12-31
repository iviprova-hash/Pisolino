package it.pisolino

import android.content.Intent
import androidx.wear.protolayout.DimensionBuilders.expand
import androidx.wear.protolayout.LayoutElementBuilders.HORIZONTAL_ALIGN_CENTER
import androidx.wear.protolayout.ResourceBuilders.AndroidImageResourceByResId
import androidx.wear.protolayout.ResourceBuilders.ImageResource
import androidx.wear.protolayout.TimelineBuilders.Timeline
import androidx.wear.protolayout.layout.box
import androidx.wear.protolayout.layout.column
import androidx.wear.protolayout.layout.row
import androidx.wear.protolayout.layout.spacer
import androidx.wear.protolayout.material3.ButtonColors
import androidx.wear.protolayout.material3.Typography.BODY_MEDIUM
import androidx.wear.protolayout.material3.Typography.TITLE_MEDIUM
import androidx.wear.protolayout.material3.icon
import androidx.wear.protolayout.material3.iconButton
import androidx.wear.protolayout.material3.materialScopeWithResources
import androidx.wear.protolayout.material3.primaryLayout
import androidx.wear.protolayout.material3.text
import androidx.wear.protolayout.modifiers.clickable
import androidx.wear.protolayout.modifiers.loadAction
import androidx.wear.protolayout.types.LayoutColor
import androidx.wear.protolayout.types.dp
import androidx.wear.protolayout.types.layoutString
import androidx.wear.tiles.EventBuilders
import androidx.wear.tiles.RequestBuilders
import androidx.wear.tiles.TileBuilders
import androidx.wear.tiles.TileService
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture

class PisolinoTileService : TileService() {
    override fun onRecentInteractionEventsAsync(
        events: List<EventBuilders.TileInteractionEvent>
    ): ListenableFuture<Void> {
        if (events.any { it.eventType == EventBuilders.TileInteractionEvent.ENTER }) {
            TileService.getUpdater(this).requestUpdate(PisolinoTileService::class.java)
        }
        return Futures.immediateFuture(null)
    }

    override fun onTileRequest(requestParams: RequestBuilders.TileRequest) = Futures.immediateFuture(
        run {
            // Wear OS may replay lastClickableId while refreshing a Tile.
            // Persist consumption before changing state so every tap is idempotent.
            val tilePrefs = getSharedPreferences("tile_actions", MODE_PRIVATE)
            val clickableParts = requestParams.currentState.lastClickableId.split(":")
            val actionId = clickableParts.firstOrNull().orEmpty()
            val actionToken = clickableParts.getOrNull(1)?.toLongOrNull()
            synchronized(tilePrefs) {
                val issued = tilePrefs.getLong("issued_token", 0L)
                val consumed = tilePrefs.getLong("consumed_token", 0L)
                if (actionToken != null && actionToken == issued && actionToken > consumed) {
                    if (tilePrefs.edit().putLong("consumed_token", actionToken).commit()) {
                        when (actionId) {
                            START_ID -> SleepState.startNap(this)
                            STOP_ID -> SleepState.stopNap(this)
                            DIAPER_NOW_ID -> SleepState.recordDiaperNow(this)
                        }
                    }
                }
            }
            when (requestParams.currentState.lastClickableId) {
                EDIT_DIAPER_ID -> startActivity(
                    Intent(this, DiaperEditorActivity::class.java).addFlags(
                        Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_CLEAR_TOP
                    )
                )
                MOON_ID, SUN_ID -> Unit
            }

            val state = SleepState.snapshot(this)
            val nextNap = if (state.end == 0L || state.isRunning) "—" else
                "${SleepState.formatClock(state.nextNapEarly)} / ${SleepState.formatClock(state.nextNapLate)}"
            val sinceLast = if (state.end == 0L || state.isRunning) "—" else
                SleepState.formatSince(state.timeSinceLastNap)
            val status = if (state.isRunning) "Dorme" else "Sveglio"
            val diaperElapsed = if (state.diaperLast <= 0L) "—" else
                SleepState.formatDuration((state.now - state.diaperLast).coerceAtLeast(0L))

            fun imageResource(resourceId: Int): ImageResource =
                ImageResource.Builder()
                    .setAndroidResourceByResId(
                        AndroidImageResourceByResId.Builder()
                            .setResourceId(resourceId)
                            .build()
                    )
                    .build()

            val moonIcon = imageResource(R.drawable.ic_moon)
            val sunIcon = imageResource(R.drawable.ic_sun)
            val diaperIcon = imageResource(R.drawable.ic_diaper)
            val playIcon = imageResource(if (state.isRunning) R.drawable.ic_stop else R.drawable.ic_play)
            val babyIcon = imageResource(R.drawable.ic_baby_face)
            val darkButtonColors = ButtonColors(
                containerColor = LayoutColor(0xFF202329.toInt()),
                iconColor = LayoutColor(0xFFFFFFFF.toInt()),
                labelColor = LayoutColor(0xFFFFFFFF.toInt()),
                secondaryLabelColor = LayoutColor(0xFFFFFFFF.toInt())
            )
            val editorClickable = clickable(action = loadAction(), id = EDIT_DIAPER_ID)
            val tileToken = synchronized(tilePrefs) {
                val next = tilePrefs.getLong("issued_token", 0L) + 1L
                tilePrefs.edit().putLong("issued_token", next).commit()
                next
            }

            val layout = materialScopeWithResources(
                this,
                requestParams.scope,
                requestParams.deviceConfiguration
            ) {
                primaryLayout(
                    mainSlot = {
                        column(
                            text(status.layoutString, typography = TITLE_MEDIUM),
                            spacer(height = 3f.dp),
                            // Three equal 48dp columns (144dp total) leave a safe
                            // horizontal margin inside the 40mm circular display.
                            row(
                                column(
                                    iconButton(
                                        onClick = clickable(action = loadAction(), id = MOON_ID),
                                        width = 44f.dp,
                                        height = 44f.dp,
                                        colors = darkButtonColors,
                                        iconContent = { icon(moonIcon, width = 27.5f.dp, height = 27.5f.dp, tintColor = LayoutColor(0xFF9AAEFF.toInt())) }
                                    ),
                                    text(nextNap.replace(" / ", "\n").layoutString, typography = BODY_MEDIUM, maxLines = 2),
                                    width = 48f.dp,
                                    horizontalAlignment = HORIZONTAL_ALIGN_CENTER
                                ),
                                column(
                                    iconButton(
                                        onClick = clickable(action = loadAction(), id = SUN_ID),
                                        width = 44f.dp,
                                        height = 44f.dp,
                                        colors = darkButtonColors,
                                        iconContent = { icon(sunIcon, width = 27.5f.dp, height = 27.5f.dp, tintColor = LayoutColor(0xFFFFC857.toInt())) }
                                    ),
                                    text(sinceLast.layoutString, typography = BODY_MEDIUM, maxLines = 2),
                                    width = 48f.dp,
                                    horizontalAlignment = HORIZONTAL_ALIGN_CENTER
                                ),
                                column(
                                    iconButton(
                                        onClick = editorClickable,
                                        width = 44f.dp,
                                        height = 44f.dp,
                                        colors = darkButtonColors,
                                        iconContent = { icon(diaperIcon, width = 29f.dp, height = 29f.dp, tintColor = LayoutColor(0xFFFF8F9C.toInt())) }
                                    ),
                                    text(diaperElapsed.layoutString, typography = BODY_MEDIUM, maxLines = 2),
                                    width = 48f.dp,
                                    horizontalAlignment = HORIZONTAL_ALIGN_CENTER
                                ),
                                verticalAlignment = androidx.wear.protolayout.LayoutElementBuilders.VERTICAL_ALIGN_CENTER
                            ),
                            spacer(height = 5f.dp),
                            row(
                                iconButton(
                                    onClick = clickable(
                                        action = loadAction(),
                                        id = "${if (state.isRunning) STOP_ID else START_ID}:$tileToken"
                                    ),
                                    width = 48f.dp,
                                    height = 48f.dp,
                                    iconContent = { icon(playIcon, width = 23.75f.dp, height = 23.75f.dp) }
                                ),
                                spacer(width = 16f.dp),
                                iconButton(
                                    onClick = clickable(action = loadAction(), id = "$DIAPER_NOW_ID:$tileToken"),
                                    width = 48f.dp,
                                    height = 48f.dp,
                                    iconContent = { icon(babyIcon, width = 25f.dp, height = 25f.dp) }
                                ),
                                verticalAlignment = androidx.wear.protolayout.LayoutElementBuilders.VERTICAL_ALIGN_CENTER
                            ),
                            width = expand(),
                            height = expand(),
                            horizontalAlignment = HORIZONTAL_ALIGN_CENTER
                        )
                    }
                )
            }

            TileBuilders.Tile.Builder()
                .setTileTimeline(Timeline.fromLayoutElement(layout))
                .setFreshnessIntervalMillis(30 * 60 * 1000L)
                .build()
        }
    )

    companion object {
        private const val START_ID = "start_sleep"
        private const val STOP_ID = "stop_sleep"
        private const val DIAPER_NOW_ID = "record_diaper_now"
        private const val EDIT_DIAPER_ID = "edit_diaper_elapsed"
        private const val MOON_ID = "moon_future_action"
        private const val SUN_ID = "sun_future_action"
    }
}
