package com.lenid.zoh.main

import android.content.Context
import android.view.View
import android.widget.TextView
import com.lenid.zoh.R
import com.lenid.zoh.utils.AppLog
import com.lenid.zoh.view.HomePagesHintView
import kotlin.math.roundToInt

/** Measures the visible home content and builds the one-time widget pages hint for that layout. */
internal object HomePagesHintLayout {
    fun create(
        ctx: Context,
        root: View,
        card: View,
        compactHome: Boolean,
        rightHandDrive: Boolean,
        onClosed: (HomePagesHintView.Reason) -> Unit,
    ): HomePagesHintView {
        val res = ctx.resources
        val density = res.displayMetrics.density
        val small = compactHome || res.configuration.screenHeightDp < PAGES_HINT_SMALL_HEIGHT_DP
        val cardBox = card.boundsInHome(root)
        val padH = res.getDimensionPixelSize(R.dimen.home_card_padding_h)
        val padV = res.getDimensionPixelSize(R.dimen.home_card_padding_v)
        val interior = HomePagesHintPolicy.Box(cardBox.left + padH, cardBox.top + padV, cardBox.right - padH, cardBox.bottom - padV)
        val occupied = listOf(
            R.id.home_primary_icon_tile, R.id.home_countdown, R.id.home_primary_progress,
            R.id.home_primary_actions, R.id.home_info,
        ).mapNotNull { id -> root.findViewById<View>(id)?.takeIf { it.isShown && it.width > 0 }?.let { it.boundsInHome(root) } } +
            listOf(R.id.home_primary_kicker, R.id.home_primary_title, R.id.home_primary_subtitle, R.id.home_primary_detail)
                .mapNotNull { id -> root.findViewById<TextView>(id)?.takeIf { it.isShown && it.width > 0 }?.let { textBox(root, it) } }
        val margin = (16 * density).toInt()
        val screen = HomePagesHintPolicy.Box(0, 0, root.width, root.height)
        val gap = (12 * density).toInt()
        val minSize = (PAGES_HINT_MIN_SPOT_DP * density).toInt()
        val maxWidth = ((if (small) 280 else 360) * density).toInt()
        val maxHeight = ((if (small) 220 else 290) * density).toInt()
        val regions = listOf(HomePagesHintPolicy.Region(interior, occupied)) +
            listOfNotNull(mainPageRegion(root, cardBox, screen, margin))
        val spot = HomePagesHintPolicy.bestSpot(regions, rightHandDrive, minSize, maxWidth, maxHeight, gap)
        val placement = spot?.let {
            HomePagesHintPolicy.place(
                spot = it,
                maxWidth = maxWidth,
                maxHeight = maxHeight,
                minSize = minSize,
                preferredSize = (PAGES_HINT_PREFERRED_SPOT_DP * density).toInt(),
                bounds = pagesHintBounds(root, cardBox, margin),
                callouts = pagesHintCallouts(ctx, root.width - 2 * margin),
                gap = (18 * density).toInt(),
                arrowInset = HomePagesHintView.arrowInset(ctx),
                rightHandDrive = rightHandDrive,
            )
        }
        return if (placement != null) {
            AppLog.i(
                "HomeFragment: showing the pages hint, ${placement.hole.width}x${placement.hole.height}px, " +
                    "callout ${placement.side.name.lowercase()}"
            )
            HomePagesHintView(
                ctx, placement.hole, placement.callout, placement.side,
                small = small, look = HomePagesHintView.Look(small = placement.calloutSize > 0),
                onClosed = onClosed,
            )
        } else {
            centredHint(ctx, root, small, screen, margin, onClosed)
        }
    }

    private fun centredHint(
        ctx: Context,
        root: View,
        small: Boolean,
        screen: HomePagesHintPolicy.Box,
        margin: Int,
        onClosed: (HomePagesHintView.Reason) -> Unit,
    ): HomePagesHintView {
        // No empty spot anywhere a long press reaches the menu: the hint still says where to.
        val looks = listOf(
            HomePagesHintView.Look(small = false, withArt = true),
            HomePagesHintView.Look(small = false, withArt = true, artBeside = true),
            HomePagesHintView.Look(small = true, withArt = true),
            HomePagesHintView.Look(small = true, withArt = true, artBeside = true),
        )
        val room = root.width - 2 * margin
        val sizes = looks.map { look ->
            // Beside the art the text needs the room, so the callout takes the whole width.
            val width = if (look.artBeside) room else HomePagesHintView.calloutWidth(ctx, look.small, room)
            HomePagesHintView.calloutSize(ctx, look, width, holeless = true)
        }
        val (box, index) = HomePagesHintPolicy.centredCallout(screen, margin, sizes)
        AppLog.i("HomeFragment: showing the pages hint without a spotlight, ${looks[index]}")
        return HomePagesHintView(ctx, null, box, null, small = small, look = looks[index], onClosed = onClosed)
    }

    /**
     * The main page around the card, which also opens the page menu on a long press: what is
     * drawn there is the card, the favorites row and the widget row (whose scroller keeps the
     * touches for itself, so it counts whole). Kept [margin] inside the screen.
     */
    private fun mainPageRegion(
        root: View,
        card: HomePagesHintPolicy.Box,
        screen: HomePagesHintPolicy.Box,
        margin: Int,
    ): HomePagesHintPolicy.Region? {
        val page = root.findViewById<View>(R.id.home_page_main)?.takeIf { it.isShown && it.width > 0 } ?: return null
        val box = page.boundsInHome(root)
        val interior = HomePagesHintPolicy.Box(
            maxOf(box.left, screen.left + margin), maxOf(box.top, screen.top + margin),
            minOf(box.right, screen.right - margin), minOf(box.bottom, screen.bottom - margin)
        )
        if (interior.width <= 0 || interior.height <= 0) return null
        val drawn = listOf(R.id.home_favorites, R.id.home_widgets_scroll)
            .mapNotNull { id -> root.findViewById<View>(id)?.takeIf { it.isShown && it.width > 0 }?.let { it.boundsInHome(root) } }
        return HomePagesHintPolicy.Region(interior, listOf(card) + drawn)
    }

    /**
     * The callout sizes to try: the regular one, then the small one, which on a narrow portrait
     * screen also narrows to the room there is, down to [PAGES_HINT_MIN_CALLOUT_DP].
     */
    private fun pagesHintCallouts(ctx: Context, room: Int): List<HomePagesHintPolicy.Size> {
        val minWidth = (PAGES_HINT_MIN_CALLOUT_DP * ctx.resources.displayMetrics.density).toInt()
        return listOf(false, true).mapNotNull { small ->
            val width = HomePagesHintView.calloutWidth(ctx, small, room)
            if (width < minWidth) null else HomePagesHintView.calloutSize(ctx, HomePagesHintView.Look(small), width, holeless = false)
        }
    }

    /**
     * Where the hint's callout may go, in order: inside the card, then anywhere but over the
     * driver bar. Both keep [margin] from the screen's edges.
     */
    private fun pagesHintBounds(root: View, card: HomePagesHintPolicy.Box, margin: Int): List<HomePagesHintPolicy.Box> {
        val screen = HomePagesHintPolicy.Box(margin, margin, root.width - margin, root.height - margin)
        fun clip(box: HomePagesHintPolicy.Box) = HomePagesHintPolicy.Box(
            maxOf(box.left, screen.left), maxOf(box.top, screen.top),
            minOf(box.right, screen.right), minOf(box.bottom, screen.bottom)
        )
        val inCard = clip(card)
        val bar = root.findViewById<View>(R.id.home_driver_bar)?.takeIf { it.isShown && it.width > 0 }?.let { it.boundsInHome(root) }
            ?: return listOf(inCard)
        // The side of the screen the bar is not on, as seen from the card.
        val clearOfBar = when {
            bar.right <= card.left -> screen.copy(left = maxOf(screen.left, bar.right))
            bar.left >= card.right -> screen.copy(right = minOf(screen.right, bar.left))
            bar.top >= card.bottom -> screen.copy(bottom = minOf(screen.bottom, bar.top))
            bar.bottom <= card.top -> screen.copy(top = maxOf(screen.top, bar.bottom))
            else -> inCard
        }
        return listOf(inCard, clip(clearOfBar)).distinct()
    }

    /** A text by the room its lines take, not its view, which spans the card. */
    private fun textBox(root: View, text: TextView): HomePagesHintPolicy.Box {
        val box = text.boundsInHome(root)
        val layout = text.layout ?: return box
        if (layout.lineCount == 0) return box
        var lineLeft = Float.MAX_VALUE
        var lineRight = 0f
        for (i in 0 until layout.lineCount) {
            lineLeft = minOf(lineLeft, layout.getLineLeft(i))
            lineRight = maxOf(lineRight, layout.getLineRight(i))
        }
        val offset = text.compoundPaddingLeft - text.scrollX
        return HomePagesHintPolicy.Box(
            box.left + offset + lineLeft.toInt(), box.top,
            box.left + offset + lineRight.roundToInt(), box.bottom
        )
    }

    /** Below this height the pages hint uses its smaller callout, as on an 800x480 unit. */
    private const val PAGES_HINT_SMALL_HEIGHT_DP = 520
    /** Narrower than this the callout's title would break into too many lines. */
    private const val PAGES_HINT_MIN_CALLOUT_DP = 240
    /** The smallest empty spot the hint lights up; the hand and ring shrink to fit it. */
    private const val PAGES_HINT_MIN_SPOT_DP = 64
    /** Below this the spotlight only shrinks when no callout, small or narrow, fits otherwise. */
    private const val PAGES_HINT_PREFERRED_SPOT_DP = 120
}

internal fun View.boundsInHome(root: View): HomePagesHintPolicy.Box {
    val rootAt = IntArray(2)
    val childAt = IntArray(2)
    root.getLocationInWindow(rootAt)
    getLocationInWindow(childAt)
    val left = childAt[0] - rootAt[0]
    val top = childAt[1] - rootAt[1]
    return HomePagesHintPolicy.Box(left, top, left + width, top + height)
}
