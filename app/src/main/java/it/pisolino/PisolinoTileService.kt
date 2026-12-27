package it.pisolino

import androidx.wear.protolayout.DimensionBuilders.expand
import androidx.wear.protolayout.DimensionBuilders.weight
import androidx.wear.protolayout.ResourceBuilders.AndroidImageResourceByResId
import androidx.wear.protolayout.ResourceBuilders.ImageResource
import androidx.wear.protolayout.TimelineBuilders.Timeline
import androidx.wear.protolayout.layout.column
import androidx.wear.protolayout.material3.Typography.BODY_MEDIUM
import androidx.wear.protolayout.material3.Typography.TITLE_LARGE
import androidx.wear.protolayout.material3.Typography.TITLE_MEDIUM
import androidx.wear.protolayout.material3.button
import androidx.wear.protolayout.material3.buttonGroup
import androidx.wear.protolayout.material3.icon
import androidx.wear.protolayout.material3.materialScopeWithResources
import androidx.wear.protolayout.material3.primaryLayout
import androidx.wear.protolayout.material3.text
import androidx.wear.protolayout.modifiers.clickable
import androidx.wear.protolayout.modifiers.loadAction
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
            when (requestParams.currentState.lastClickableId) {
                TOGGLE_ID -> SleepState.toggle(this)
                DIAPER_ID -> SleepState.recordDiaperChange(this)
            }

            val state = SleepState.snapshot(this)
            val nextNap = if (state.end == 0L || state.isRunning) "—" else
                "${SleepState.formatClock(state.nextNapEarly)} / ${SleepState.formatClock(state.nextNapLate)}"
            val sinceLast = if (state.end == 0L || state.isRunning) "—" else
                SleepState.formatSince(state.timeSinceLastNap)
            val status = if (state.isRunning) "Dorme" else "Sveglio"
            val action = if (state.isRunning) "■" else "▶"
            val diaperElapsed = if (state.diaperLast <= 0L) "—" else
                SleepState.formatDuration((state.now - state.diaperLast).coerceAtLeast(0L))

            val diaperIcon = ImageResource.Builder()
                .setAndroidResourceByResId(
                    AndroidImageResourceByResId.Builder()
                        .setResourceId(R.drawable.ic_diaper)
                        .build()
                )
                .build()

            val layout = materialScopeWithResources(
                this,
                requestParams.scope,
                requestParams.deviceConfiguration
            ) {
                primaryLayout(
                    mainSlot = {
                        column(
                            text(status.layoutString, typography = TITLE_MEDIUM),
                            text("☾  $nextNap".layoutString, typography = BODY_MEDIUM),
                            text("☀  $sinceLast".layoutString, typography = BODY_MEDIUM),
                            buttonGroup(
                                width = expand(),
                                height = 42f.dp,
                                spacing = 7f
                            ) {
                                buttonGroupItem {
                                    button(
                                        onClick = clickable(action = loadAction(), id = TOGGLE_ID),
                                        width = weight(1.15f),
                                        height = 42f.dp,
                                        labelContent = { text(action.layoutString, typography = TITLE_LARGE) }
                                    )
                                }
                                buttonGroupItem {
                                    button(
                                        onClick = clickable(action = loadAction(), id = DIAPER_ID),
                                        width = weight(1f),
                                        height = 42f.dp,
                                        iconContent = {
                                            icon(
                                                diaperIcon,
                                                width = 18f.dp,
                                                height = 18f.dp
                                            )
                                        },
                                        labelContent = { text(diaperElapsed.layoutString, typography = BODY_MEDIUM) }
                                    )
                                }
                            },
                            width = expand(),
                            height = expand()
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
        private const val TOGGLE_ID = "toggle_sleep"
        private const val DIAPER_ID = "record_diaper"
    }
}
