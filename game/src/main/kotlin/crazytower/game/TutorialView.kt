package crazytower.game

import crazytower.core.I18n
import crazytower.core.tr
import crazytower.game.ui.Panel
import crazytower.game.ui.TextButton
import crazytower.game.ui.label
import crazytower.game.ui.wrappedLabel
import korlibs.korge.view.*
import korlibs.math.geom.Point
import korlibs.math.geom.Rectangle
import kotlin.math.PI
import kotlin.math.sin

/**
 * The tutorial on screen: a card with Bodo's explanation and the one thing to do now, and
 * pulsing yellow frames around the places that thing happens (a button, a list entry, a floor
 * of the tower). [locate] is the HUD's answer to where a [Highlight] is right now, or null when
 * it isn't on screen (the build list is closed, nothing of that kind built yet).
 */
class TutorialView(
    private val game: GameController,
    private val sim: crazytower.core.Simulation,
    private val locate: (Highlight) -> Rectangle?,
) : Container() {
    private val frames = container()
    private val card = container()
    private var cardKey: List<Any?>? = null
    private var time = 0.0

    val panelWidth = 340.0
    var panelHeight = 0.0
        private set

    /** The card's rectangle on screen while it shows, so clicks on it don't reach the tower. */
    val cardRect: Rectangle? get() = if (visible && card.visible) Rectangle(x + card.x, y + card.y, panelWidth, panelHeight) else null

    /**
     * Shows the current step. [place] puts the card somewhere it covers little, given its size;
     * [hidden] hides it while something else needs the screen (the pause menu, a celebration).
     */
    fun sync(dtSeconds: Double, hidden: Boolean, place: (Double, Double) -> Point) {
        val tutorial = game.tutorial
        val step = tutorial?.step
        visible = step != null && !hidden
        if (step == null || tutorial == null || hidden) return
        time += dtSeconds
        val action = step.action(sim, game)
        val cheering = tutorial.sinceDone < CHEER_SECONDS
        val key = listOf(tutorial.index, I18n.language, action, cheering)
        if (key != cardKey) {
            cardKey = key
            rebuild(tutorial, step, action, cheering)
        }
        val at = place(panelWidth, panelHeight)
        card.xy(at.x, at.y)
        syncFrames(step.highlights(sim, game).mapNotNull(locate))
    }

    private fun rebuild(tutorial: Tutorial, step: TutorialStep, action: String?, cheering: Boolean) {
        card.removeChildren()
        val w = panelWidth
        val bg = Panel(w, 100.0).addTo(card)
        Panel(w, 4.0, Theme.GOLD, 0.0).addTo(card)
        card.label(tr("ANLEITUNG · ${tutorial.index + 1} / ${tutorial.steps.size}", "TUTORIAL · ${tutorial.index + 1} / ${tutorial.steps.size}"), 12.0, Theme.GOLD, Theme.bodyBold).xy(18.0, 14.0)
        if (cheering) {
            val done = card.label(tr("Geschafft!", "Done!"), 13.0, Theme.GOOD, Theme.bodyBold)
            done.xy(w - 18.0 - done.width, 13.0)
        }
        var y = 38.0
        val title = card.wrappedLabel(step.title(), w - 36.0, 18.0, Theme.TEXT, Theme.bodyBold).xy(18.0, y)
        y += title.height + 8.0
        val body = card.wrappedLabel(step.body(), w - 36.0, 14.0, Theme.TEXT_DIM).xy(18.0, y)
        y += body.height + 12.0
        if (action != null) {
            // the one thing to do now, in the colour of the frames that show where
            val box = Panel(w - 36.0, 40.0, Theme.INK, 6.0).addTo(card).xy(18.0, y)
            val bar = Panel(4.0, 40.0, Theme.GOLD, 0.0).addTo(card).xy(18.0, y)
            val text = card.wrappedLabel(action, w - 64.0, 14.0, Theme.GOLD, Theme.bodyBold).xy(32.0, y + 10.0)
            val boxHeight = text.height + 20.0
            box.resize(w - 36.0, boxHeight)
            bar.resize(4.0, boxHeight)
            y += boxHeight + 12.0
        }
        val last = tutorial.index == tutorial.steps.lastIndex
        if (!last) {
            TextButton(132.0, 34.0, tr("Anleitung beenden", "End tutorial"), 13.0) { askSkip() }.addTo(card).xy(18.0, y)
        }
        if (step.done == null) {
            val next = TextButton(110.0, 34.0, if (last) tr("Los geht's!", "Let's go!") else tr("Weiter", "Next"), 14.0) { tutorial.next() }
            next.selected = true
            next.addTo(card).xy(w - 18.0 - next.buttonWidth, y)
        } else {
            val waits = card.label(tr("wartet auf dich", "waiting for you"), 12.0, Theme.TEXT_DIM)
            waits.xy(w - 18.0 - waits.width, y + 9.0)
        }
        y += 34.0 + 16.0
        panelHeight = y
        bg.resize(w, y)
    }

    private fun askSkip() {
        game.confirm = Confirm(
            tr("Anleitung beenden?", "End the tutorial?"),
            tr("Bodo geht dann Kaffee trinken. Im Pausenmenü (Esc) kannst du die Anleitung jederzeit neu starten.",
                "Bodo will go and have a coffee. You can start the tutorial again any time from the pause menu (Esc)."),
            tr("Beenden", "End"),
        ) { game.tutorial?.skip() }
    }

    /** One pulsing frame and a bouncing arrow per place, drawn as plain rectangles so nothing is tessellated per frame. */
    private fun syncFrames(rects: List<Rectangle>) {
        while (frames.numChildren < rects.size) frames.addChild(Frame())
        val pulse = 0.55 + 0.45 * (0.5 + 0.5 * sin(time * 2 * PI / 1.1))
        val bounce = 5.0 * (0.5 + 0.5 * sin(time * 2 * PI / 0.8))
        frames.children.forEachIndexed { i, view ->
            val frame = view as Frame
            val rect = rects.getOrNull(i)
            frame.visible = rect != null
            if (rect != null) frame.place(rect, pulse, bounce)
        }
    }

    private class Frame : Container() {
        private val top = solidRect(1.0, 1.0, Theme.GOLD)
        private val bottom = solidRect(1.0, 1.0, Theme.GOLD)
        private val left = solidRect(1.0, 1.0, Theme.GOLD)
        private val right = solidRect(1.0, 1.0, Theme.GOLD)
        private val arrow = graphics {
            fill(Theme.GOLD) { moveTo(Point(-11.0, -16.0)); lineTo(Point(11.0, -16.0)); lineTo(Point(0.0, 0.0)); close() }
            fill(Theme.ON_SELECT) { moveTo(Point(-5.0, -14.0)); lineTo(Point(5.0, -14.0)); lineTo(Point(0.0, -6.0)); close() }
        }

        fun place(r: Rectangle, pulse: Double, bounce: Double) {
            val t = 3.0
            val x = r.x - 4
            val y = r.y - 4
            val w = r.width + 8
            val h = r.height + 8
            top.xy(x, y).size(w, t)
            bottom.xy(x, y + h - t).size(w, t)
            left.xy(x, y).size(t, h)
            right.xy(x + w - t, y).size(t, h)
            listOf(top, bottom, left, right).forEach { it.alpha = pulse }
            // above the place, pointing down; beside the build bar on the left, pointing left; under the top bar, pointing up
            if (r.x < 120.0 && r.width < 100.0 && r.y > 80.0) {
                arrow.rotation = korlibs.math.geom.Angle.fromDegrees(90.0)
                arrow.xy(x + w + 6 + bounce, y + h / 2)
            } else if (r.y < 40.0) {
                arrow.rotation = korlibs.math.geom.Angle.fromDegrees(180.0)
                arrow.xy(x + w / 2, y + h + 4 + bounce)
            } else {
                arrow.rotation = korlibs.math.geom.Angle.fromDegrees(0.0)
                arrow.xy(x + w / 2, (y - 4 - bounce).coerceAtLeast(18.0))
            }
        }
    }

    private companion object {
        const val CHEER_SECONDS = 2.5
    }
}
