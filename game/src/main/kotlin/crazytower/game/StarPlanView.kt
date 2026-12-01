package crazytower.game

import crazytower.core.Edition
import crazytower.core.I18n
import crazytower.core.Rating
import crazytower.core.Simulation
import crazytower.core.Stages
import crazytower.core.tr
import crazytower.game.ui.Panel
import crazytower.game.ui.fitWidth
import crazytower.game.ui.label
import crazytower.game.ui.wrappedLabel
import korlibs.korge.input.onClick
import korlibs.korge.view.*
import korlibs.math.geom.Point

/**
 * The plan for the next star: every condition [Rating] asks for as a checklist, ticked off as
 * the tower gets there, with how far along it is and what to do about the open points. It hangs
 * under the stars box, so the tutorial card on the right and the build list on the left stay free.
 * P or a click on the stars box folds it away.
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
        visible = game.starPlanOpen && !hidden && sim.stars < Stages.last
        if (!visible) return
        val checks = sim.nextStarChecklist
        val capped = sim.stars >= Edition.maxStars
        val key = listOf(I18n.language, sim.stars, capped, checks.map { Triple(it.kind, it.done, it.hint) })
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
        Panel(w, 4.0, Theme.SELECT, 0.0).addTo(this)
        val next = Stages.info(sim.stars + 1)
        val done = checks.count { it.done }
        // the stage's name already stands in the stars box right above
        label(tr("PLAN FÜR STERN ${next.number}", "PLAN FOR STAR ${next.number}"), 12.0, Theme.SELECT, Theme.bodyBold)
            .fitWidth(w - 90.0).xy(PAD, 14.0)
        val count = label(tr("$done von ${checks.size} erledigt", "$done of ${checks.size} done"), 12.0, if (done == checks.size) Theme.GOOD else Theme.TEXT_DIM, Theme.bodyBold)
        count.xy(w - PAD - count.width, 14.0)
        var y = 40.0
        if (capped) {
            y += wrappedLabel(tr("Weitere Sterne gibt es in der Vollversion.", "More stars come with the full version."), w - 2 * PAD, 14.0, Theme.TEXT_DIM)
                .xy(PAD, y).height + 12.0
        } else {
            for (check in checks) {
                val row = Row(check).addTo(this).xy(PAD, y)
                rows += row
                y += row.rowHeight + 8.0
            }
            val footer = if (done == checks.size) tr("Alles erfüllt! Der Stern kommt zur nächsten vollen Stunde.", "All done! The star comes on the hour.")
            else tr("Danach darf der Turm bis zur ${next.maxFloor}. Etage wachsen.", "Then the tower may grow up to floor ${next.maxFloor}.") +
                // the first stage's news is the height itself
                (if (next.number > 1) " " + next.unlocks.toString() else "")
            y += 2.0
            y += wrappedLabel(footer, w - 2 * PAD, 13.0, if (done == checks.size) Theme.GOOD else Theme.TEXT_DIM).xy(PAD, y).height + 8.0
        }
        val fold = label(tr("P blendet aus", "P hides this"), 12.0, Theme.TEXT_LOCKED)
        fold.xy(w - PAD - fold.width, y)
        y += fold.height + 10.0
        panelHeight = y
        bg.resize(w, y)
        bg.onClick { game.starPlanOpen = false }
    }

    /** One condition: a box that is ticked once it is met, the number where it is counted, a bar and a hint while open. */
    private class Row(check: Rating.Check) : Container() {
        private val value: Text?
        private val bar: Graphics?
        private var drawn: Pair<String?, Double>? = null
        val rowHeight: Double

        init {
            val w = WIDTH - 2 * PAD
            tickBox(check.done).xy(0.0, 2.0)
            val name = label(check.label, 14.0, if (check.done) Theme.TEXT_DIM else Theme.TEXT, Theme.bodyBold).xy(TEXT_X, 0.0)
            value = check.value?.let { label(it, 13.0, if (check.done) Theme.GOOD else Theme.TEXT_DIM) }
            name.fitWidth(w - TEXT_X - (if (value != null) 96.0 else 0.0))
            var y = 20.0
            bar = if (check.value != null && !check.done) graphics { }.xy(TEXT_X, y + 2.0).also { y += 8.0 } else null
            if (!check.done && check.hint != null) {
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
                fill(Theme.INK) { rect(0.0, 0.0, w, 4.0) }
                fill(Theme.SELECT) { rect(0.0, 0.0, w * check.progress, 4.0) }
            }
        }

        private fun tickBox(done: Boolean): Graphics = graphics {
            if (done) {
                fill(Theme.GOOD) { rect(0.0, 0.0, 16.0, 16.0) }
                fill(Theme.ON_SELECT) {
                    moveTo(Point(3.0, 8.0)); lineTo(Point(6.5, 11.5)); lineTo(Point(13.0, 4.0))
                    lineTo(Point(14.5, 5.5)); lineTo(Point(6.5, 14.0)); lineTo(Point(1.5, 9.5)); close()
                }
            } else {
                fill(Theme.TEXT_DIM) { rect(0.0, 0.0, 16.0, 16.0) }
                fill(Theme.INK) { rect(2.0, 2.0, 12.0, 12.0) }
            }
        }
    }

    private companion object {
        const val WIDTH = 320.0
        const val PAD = 16.0
        const val TEXT_X = 26.0
    }
}
