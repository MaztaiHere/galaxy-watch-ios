package app.openfit.link.tiles

import android.content.Context
import androidx.wear.protolayout.ColorBuilders.argb
import androidx.wear.protolayout.DeviceParametersBuilders
import androidx.wear.protolayout.LayoutElementBuilders
import androidx.wear.protolayout.ResourceBuilders
import androidx.wear.protolayout.TimelineBuilders
import androidx.wear.protolayout.material.Text
import androidx.wear.protolayout.material.Typography
import androidx.wear.protolayout.material.layouts.PrimaryLayout
import androidx.wear.tiles.RequestBuilders
import androidx.wear.tiles.TileBuilders
import androidx.wear.tiles.TileService
import app.openfit.link.Summary
import com.google.common.util.concurrent.Futures
import com.google.common.util.concurrent.ListenableFuture

/** Today at a glance: recovery, sleep, HRV. Numbers come from the iPhone app over the link. */
class TodayTileService : TileService() {
    companion object {
        private const val VERSION = "1"
        fun refresh(ctx: Context) { getUpdater(ctx).requestUpdate(TodayTileService::class.java) }
    }

    override fun onTileRequest(request: RequestBuilders.TileRequest): ListenableFuture<TileBuilders.Tile> =
        Futures.immediateFuture(TileBuilders.Tile.Builder().setResourcesVersion(VERSION).setFreshnessIntervalMillis(15 * 60_000)
            .setTileTimeline(TimelineBuilders.Timeline.fromLayoutElement(layout(request.deviceConfiguration))).build())

    override fun onTileResourcesRequest(request: RequestBuilders.ResourcesRequest): ListenableFuture<ResourceBuilders.Resources> =
        Futures.immediateFuture(ResourceBuilders.Resources.Builder().setVersion(VERSION).build())

    private fun layout(device: DeviceParametersBuilders.DeviceParameters): LayoutElementBuilders.LayoutElement {
        val s = Summary.load(this)
        val grey = argb(0xFF8E8E93.toInt())
        return if (s == null) {
            PrimaryLayout.Builder(device)
                .setPrimaryLabelTextContent(Text.Builder(this, "TODAY").setTypography(Typography.TYPOGRAPHY_CAPTION2).setColor(grey).build())
                .setContent(Text.Builder(this, "Waiting for your iPhone").setTypography(Typography.TYPOGRAPHY_BODY1).setMaxLines(2).build())
                .setSecondaryLabelTextContent(Text.Builder(this, "Open OpenFit on the iPhone").setTypography(Typography.TYPOGRAPHY_CAPTION1).setColor(grey).build())
                .build()
        } else {
            PrimaryLayout.Builder(device)
                .setPrimaryLabelTextContent(Text.Builder(this, if (s.sample) "RECOVERY · SAMPLE" else "RECOVERY").setTypography(Typography.TYPOGRAPHY_CAPTION2).setColor(grey).build())
                .setContent(Text.Builder(this, "${s.recovery}").setTypography(Typography.TYPOGRAPHY_DISPLAY1).setColor(argb(0xFF30D158.toInt())).build())
                .setSecondaryLabelTextContent(Text.Builder(this, "Sleep ${s.sleepText} · HRV ${s.hrv}").setTypography(Typography.TYPOGRAPHY_CAPTION1).setMaxLines(2).build())
                .build()
        }
    }
}
