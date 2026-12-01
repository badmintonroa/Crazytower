package crazytower.game

import crazytower.core.Edition
import crazytower.core.I18n
import crazytower.core.Rating
import crazytower.core.Simulation
import crazytower.core.Stages
import crazytower.core.tr
import crazytower.game.ui.Panel
import crazytower.game.ui.Tip
import crazytower.game.ui.tip
import crazytower.game.ui.fitWidth
import crazytower.game.ui.label
import crazytower.game.ui.wrappedLabel
import korlibs.korge.input.onClick
import korlibs.korge.view.*
import korlibs.math.geom.Point

/**
 * The plan for the next star: every condition [Rating] asks for as a checklist, ticked off as
 * the tower gets there, with how far along it is and what to do next. It sits small in the
 * bottom right corner above the ticker; the tutorial card keeps above it (see Hud.placeTutorial).
 * Its tip says everything at length. P, a click on it or on the stars box folds it to its header line and back.
 */
class StarPlanView(private val sim: Simulation, private val game: GameController) : Container() {
    val panelWidth = WIDTH

    /** Where the plan is on screen while it shows, so the toast and other cards can keep clear of it. */
    val rect: korlibs.math.geom.Rectangle? get() = if (visible) korlibs.math.geom.Rectangle(x, y, panelWidth, panelHeight) else null
    var panelHeight = 0.0
        private set

    /** What decides the layout; the numbers in it change often and are only set again, see [Row]. */
    private var layoutKey: List<Any?>? = null
    private val rows = ArrayList<Row>()

    fun sync(hidden: Boolean) {
        visible = !hidden && sim.stars < Stages.last
        if (!visible) return
        val checks = sim.nextStarChecklist
        val capped = sim.stars >= Edition.maxStars
        val key = listOf(I18n.language, sim.stars, capped, game.starPlanOpen, checks.map { Triple(it.kind, it.done, it.hint) })
        if (key != layoutKey) {
            layoutKey = key
            rebuild(checks, capped)
        }
        rows.forEachIndexed { i, row -> checks.getOrNull(i)?.let { row.update(it) } }
    }

    private fun rebuild(checks: List<Rating.Check>, capped: Boolean) {
        removeChildren()
        rows.clear()
        val w = WIDTH
        val bg = Panel(w, 100.0).addTo(this)
        Panel(w, 3.0, Theme.SELECT, 0.0).addTo(this)
        val next = Stages.info(sim.stars + 1)
        val done = checks.count { it.done }
        val open = game.starPlanOpen
        label(tr("PLAN FÜR STERN ${next.number}", "PLAN FOR STAR ${next.number}"), 12.0, Theme.SELECT, Theme.bodyBold)
            .fitWidth(w - 80.0).xy(PAD, 10.0)
        val count = label("$done / ${checks.size}", 12.0, if (done == checks.size) Theme.GOOD else Theme.TEXT_DIM, Theme.bodyBold)
        count.xy(w - PAD - ARROW - 8.0 - count.width, 10.0)
        // a small triangle: down while the list shows, left while it is folded
        graphics {
            fill(Theme.TEXT_DIM) {
                if (open) { moveTo(Point(0.0, 3.0)); lineTo(Point(ARROW, 3.0)); lineTo(Point(ARROW / 2, ARROW - 1.0)) }
                else { moveTo(Point(ARROW - 3.0, 0.0)); lineTo(Point(ARROW - 3.0, ARROW)); lineTo(Point(1.0, ARROW / 2)) }
                close()
            }
        }.xy(w - PAD - ARROW, 11.0)
        if (!open) {
            // folded: only the header line, a click opens it again
            panelHeight = 34.0
            bg.resize(w, panelHeight)
            bg.onClick { game.starPlanOpen = true }
            bg.tip { fullTip(checks, next, folded = true) }
            return
        }
        var y = 32.0
        if (capped) {
            y += wrappedLabel(tr("Weitere Sterne gibt es in der Vollversion.", "More stars come with the full version."), w - 2 * PAD, 13.0, Theme.TEXT_DIM)
                .xy(PAD, y).height + 10.0
        } else {
            // small: only the first open point says what to do, the tip has all of them
            val first = checks.indexOfFirst { !it.done }
            checks.forEachIndexed { i, check ->
                val row = Row(check, showHint = i == first).addTo(this).xy(PAD, y)
                rows += row
                y += row.rowHeight + 6.0
            }
            if (done == checks.size) {
                y += wrappedLabel(tr("Alles erfüllt! Der Stern kommt zur vollen Stunde.", "All done! The star comes on the hour."), w - 2 * PAD, 13.0, Theme.GOOD)
                    .xy(PAD, y).height + 6.0
            }
            y += 4.0
        }
        panelHeight = y
        bg.resize(w, y)
        bg.onClick { game.starPlanOpen = false }
        bg.tip { fullTip(checks, next, folded = false) }
    }

    /** Everything at length: the tips for all open points and what the star brings. */
    private fun fullTip(checks: List<Rating.Check>, next: crazytower.core.StageInfo, folded: Boolean): Tip {
        val open = checks.filter { !it.done && it.hint != null }.joinToString("\n") { "· ${it.label}: ${it.hint}" }
        val reward = tr("Danach darf der Turm bis zur ${next.maxFloor}. Etage wachsen.", "Then the tower may grow up to floor ${next.maxFloor}.") +
            // the first stage's news is the height itself
            (if (next.number > 1) " " + next.unlocks.toString() else "")
        return Tip(
            tr("Plan für Stern ${next.number} · ${next.name}", "Plan for star ${next.number} · ${next.name}"),
            (if (open.isEmpty()) "" else open + "\n\n") + reward + if (folded) tr("\n\nKlick klappt den Plan auf.", "\n\nClick unfolds the plan.") else tr("\n\nKlick klappt den Plan ein.", "\n\nClick folds the plan."),
            "P",
        )
    }

    /** One condition: a box that is ticked once it is met, the number where it is counted, a bar and a hint while open. */
    private class Row(check: Rating.Check, showHint: Boolean) : Container() {
        private val value: Text?
        private val bar: Graphics?
        private var drawn: Pair<String?, Double>? = null
        val rowHeight: Double

        init {
            val w = WIDTH - 2 * PAD
            tickBox(check.done).xy(0.0, 2.0)
            val name = label(check.label, 13.0, if (check.done) Theme.TEXT_DIM else Theme.TEXT, Theme.bodyBold).xy(TEXT_X, 0.0)
            value = check.value?.let { label(it, 13.0, if (check.done) Theme.GOOD else Theme.TEXT_DIM) }
            name.fitWidth(w - TEXT_X - (if (value != null) 86.0 else 0.0))
            var y = 18.0
            bar = if (check.value != null && !check.done) graphics { }.xy(TEXT_X, y + 1.0).also { y += 6.0 } else null
            if (showHint && check.hint != null) {
                y += 2.0
                y += wrappedLabel(check.hint!!, w - TEXT_X, 13.0, Theme.TEXT_DIM).xy(TEXT_X, y).height
            }
            rowHeight = y
            update(check)
        }

        fun update(check: Rating.Check) {
            val state = check.value to check.progress
            if (state == drawn) return
            drawn = state
            value?.let {
                it.text = check.value ?: ""
                it.x = WIDTH - 2 * PAD - it.width
            }
            bar?.updateShape {
                val w = WIDTH - 2 * PAD - TEXT_X
                fill(Theme.INK) { rect(0.0, 0.0, w, 3.0) }
                fill(Theme.SELECT) { rect(0.0, 0.0, w * check.progress, 3.0) }
            }
        }

        private fun tickBox(done: Boolean): Graphics = graphics {
            if (done) {
                fill(Theme.GOOD) { rect(0.0, 0.0, 14.0, 14.0) }
                fill(Theme.ON_SELECT) {
                    moveTo(Point(2.5, 7.0)); lineTo(Point(5.5, 10.0)); lineTo(Point(11.5, 3.5))
                    lineTo(Point(12.8, 4.8)); lineTo(Point(5.5, 12.4)); lineTo(Point(1.2, 8.3)); close()
                }
            } else {
                fill(Theme.TEXT_DIM) { rect(0.0, 0.0, 14.0, 14.0) }
                fill(Theme.INK) { rect(2.0, 2.0, 10.0, 10.0) }
            }
        }
    }

    private companion object {
        const val WIDTH = 270.0
        const val PAD = 12.0
        const val TEXT_X = 22.0
        const val ARROW = 10.0
    }
}
