package it.pisolino

import androidx.wear.protolayout.DimensionBuilders.expand
import androidx.wear.protolayout.ResourceBuilders.AndroidImageResourceByResId
import androidx.wear.protolayout.ResourceBuilders.ImageResource
import androidx.wear.protolayout.TimelineBuilders.Timeline
import androidx.wear.protolayout.layout.column
import androidx.wear.protolayout.layout.row
import androidx.wear.protolayout.layout.spacer
import androidx.wear.protolayout.material3.Typography.TITLE_LARGE
import androidx.wear.protolayout.material3.Typography.TITLE_MEDIUM
import androidx.wear.protolayout.material3.icon
import androidx.wear.protolayout.material3.iconButton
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
            // Tile events may be delivered more than once. Start/stop are deliberately
            // separate idempotent operations, so a duplicate tap cannot toggle twice.
            when (requestParams.currentState.lastClickableId) {
                START_ID -> SleepState.startNap(this)
                STOP_ID -> SleepState.stopNap(this)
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

            val babyIcon = ImageResource.Builder()
                .setAndroidResourceByResId(
                    AndroidImageResourceByResId.Builder()
                        .setResourceId(R.drawable.ic_baby_face)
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
                            row(
                                text("☾".layoutString, typography = TITLE_LARGE),
                                text(nextNap.layoutString, typography = TITLE_LARGE),
                                width = expand()
                            ),
                            row(
                                text("☀".layoutString, typography = TITLE_LARGE),
                                text(sinceLast.layoutString, typography = TITLE_LARGE),
                                width = expand()
                            ),
                            row(
                                icon(diaperIcon, width = 32f.dp, height = 32f.dp),
                                text(diaperElapsed.layoutString, typography = TITLE_LARGE),
                                width = expand()
                            ),
                            spacer(height = 14f.dp),
                            row(
                                iconButton(
                                    onClick = clickable(
                                        action = loadAction(),
                                        id = if (state.isRunning) STOP_ID else START_ID
                                    ),
                                    width = 58f.dp,
                                    height = 58f.dp,
                                    iconContent = { text(action.layoutString, typography = TITLE_LARGE) }
                                ),
                                iconButton(
                                    onClick = clickable(action = loadAction(), id = DIAPER_ID),
                                    width = 58f.dp,
                                    height = 58f.dp,
                                    iconContent = {
                                        icon(babyIcon, width = 34f.dp, height = 34f.dp)
                                    }
                                ),
                                width = expand()
                            ),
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
        private const val START_ID = "start_sleep"
        private const val STOP_ID = "stop_sleep"
        private const val DIAPER_ID = "record_diaper"
    }
}
