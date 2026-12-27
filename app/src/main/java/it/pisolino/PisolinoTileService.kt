package it.pisolino

import androidx.wear.protolayout.DimensionBuilders.expand
import androidx.wear.protolayout.TimelineBuilders.Timeline
import androidx.wear.protolayout.layout.column
import androidx.wear.protolayout.material3.Typography.BODY_SMALL
import androidx.wear.protolayout.material3.Typography.DISPLAY_SMALL
import androidx.wear.protolayout.material3.Typography.TITLE_MEDIUM
import androidx.wear.protolayout.material3.button
import androidx.wear.protolayout.material3.materialScopeWithResources
import androidx.wear.protolayout.material3.primaryLayout
import androidx.wear.protolayout.material3.text
import androidx.wear.protolayout.modifiers.clickable
import androidx.wear.protolayout.modifiers.loadAction
import androidx.wear.protolayout.types.dp
import androidx.wear.protolayout.types.layoutString
import androidx.wear.tiles.RequestBuilders
import androidx.wear.tiles.TileService
import androidx.wear.tiles.tile
import com.google.common.util.concurrent.Futures

class PisolinoTileService : TileService() {
    override fun onTileRequest(requestParams: RequestBuilders.TileRequest) = Futures.immediateFuture(
        run {
            // A Tile click requests a new layout and includes the clickable ID in state.
            if (requestParams.currentState.lastClickableId == TOGGLE_ID) {
                SleepState.toggle(this)
            }
            val state = SleepState.snapshot(this)
            val elapsed = if (state.start == 0L && state.end == 0L) "--:--" else SleepState.format(state.elapsed)
            val label = when {
                state.isRunning -> "Sta dormendo"
                state.end == 0L -> "Pronto per riposare?"
                else -> "Sveglio da"
            }
            val buttonLabel = if (state.isRunning) "■  STOP" else "▶  START"

            val layout = materialScopeWithResources(
                this,
                requestParams.scope,
                requestParams.deviceConfiguration
            ) {
                primaryLayout(
                    titleSlot = { text("PISOLINO  ·  zZz".layoutString) },
                    mainSlot = {
                        column(
                            text(label.layoutString, typography = TITLE_MEDIUM),
                            text(elapsed.layoutString, typography = DISPLAY_SMALL),
                            button(
                                onClick = clickable(action = loadAction(), id = TOGGLE_ID),
                                width = expand(),
                                height = 48f.dp,
                                labelContent = { text(buttonLabel.layoutString) }
                            ),
                            width = expand(),
                            height = expand()
                        )
                    },
                    bottomSlot = {
                        text(
                            if (state.isRunning) "Tocca per terminare".layoutString
                            else if (state.end != 0L) "Ultimo: ${SleepState.format(state.lastDuration)}".layoutString
                            else "Il tuo momento di relax".layoutString,
                            typography = BODY_SMALL
                        )
                    }
                )
            }
            tile(Timeline.fromLayoutElement(layout))
        }
    )

    companion object {
        private const val TOGGLE_ID = "toggle_sleep"
    }
}
