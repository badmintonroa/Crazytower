package crazytower.game

import crazytower.core.Catalog
import crazytower.core.Category
import crazytower.core.GROUND_FLOOR
import crazytower.core.RoomRole
import crazytower.core.RoomType
import crazytower.core.Simulation
import korlibs.image.color.RGBA
import korlibs.korge.view.*
import korlibs.math.geom.Point
import kotlin.math.PI
import kotlin.math.cos

/**
 * Films the tutorial being played (CRAZYTOWER_FILM=<file.mp4> CRAZYTOWER_TUTORIAL_FILM=1): a new
 * tower on an empty lot, and a drawn mouse pointer that clicks through all steps the way a player
 * would: category, list entry, place in the tower, "Weiter". Every step moves on by itself because
 * the game state really changes; nothing here skips the tutorial's own checks.
 */
class TutorialFilm(
    private val sim: Simulation,
    private val game: GameController,
    private val tower: TowerView,
    private val firstHud: Hud,
) {
    /** The HUD on screen now: a resized window lays out a new one. */
    private val hud: Hud get() = tower.parent?.children?.filterIsInstance<Hud>()?.lastOrNull() ?: firstHud

    private val cursor = Cursor().also { tower.parent?.addChild(it) }
    private val steps = ArrayList<Step>()
    private var current = 0
    private var stepStart = -1.0

    /** A part of the script; [tick] returns true when it is finished. */
    private abstract class Step {
        abstract fun tick(t: Double, since: Double): Boolean
    }

    private val mid = sim.lotWidth / 2 - LOBBY / 2

    init {
        game.category = null
        game.tool = null
        game.startTutorial()
        camera()
        cursor.xy(700.0, 420.0)
        script()
    }

    // ---------------------------------------------------------------- script

    private fun script() {
        // 1 welcome
        wait(7.0)
        next()
        // 2 lobby: Wege, Lobby, drag along the ground floor
        wait(4.5)
        pick(Catalog.LOBBY)
        val lobbyFrom = mid
        move(1.0) { field(GROUND_FLOOR, lobbyFrom + 0.5) }
        drag(lobbyFrom, lobbyFrom + LOBBY - 1, 1.6)
        done()
        // 3 flat above the lobby
        wait(4.5)
        pick(Catalog.HOME)
        place(Catalog.HOME, 1, mid + 6)
        done()
        // 4 stairs below the flat
        wait(4.5)
        pick(Catalog.STAIRS)
        place(Catalog.STAIRS, GROUND_FLOOR, mid + 8)
        done()
        // 5 waiting: faster, until somebody moves in
        wait(4.0)
        clickSpeed(4)
        waitUntil(40.0) { sim.tower.allRooms.any { it.type.role == RoomRole.HOME && it.tenant != null } }
        // 6 click the flat
        clickSpeed(1)
        wait(3.5)
        move(0.9) { roomCentre(RoomRole.HOME) }
        click { game.selection = sim.tower.allRooms.firstOrNull { it.type.role == RoomRole.HOME }?.let { Selection.RoomSel(it.id) } }
        // 7 money
        wait(4.5)
        move(0.9) { hud.locate(Highlight.Spot(HudSpot.MONEY))?.let { Point(it.x + 70.0, it.y + 30.0) } }
        click { game.financeOpen = true }
        wait(3.0)
        act { game.financeOpen = false; game.selection = null }
        // 8 the first star: three more flats
        wait(5.5)
        pick(Catalog.HOME)
        place(Catalog.HOME, 1, mid)
        place(Catalog.HOME, 1, mid + 12)
        place(Catalog.HOME, 1, mid + 18)
        done()
        clickSpeed(4)
        waitUntil(60.0) { sim.stars >= 1 }
        clickSpeed(1)
        // the star celebration
        wait(7.5)
        // 9 stairs up to the second floor, then an office there
        wait(5.5)
        pick(Catalog.STAIRS)
        place(Catalog.STAIRS, 1, mid + 5)
        done()
        pick(Catalog.OFFICE)
        place(Catalog.OFFICE, 2, mid)
        done()
        // 10 a snack bar next to it
        wait(4.5)
        pick(Catalog.FOOD)
        place(Catalog.FOOD, 2, mid + 6)
        done()
        // 11 ticker
        wait(8.0)
        next()
        // 12 over to you
        wait(9.0)
        next()
        wait(3.0)
    }

    private fun clickSpeed(speed: Int) {
        val index = GameController.SPEEDS.indexOf(speed)
        move(0.8) { hud.locate(Highlight.Spot(HudSpot.SPEED))?.let { Point(it.x + 30.0 + index * 44.0, it.y + 30.0) } }
        click { game.speed = speed }
    }

    /** Opens the category of [type] and picks it in the list, like the tutorial says. */
    private fun pick(type: RoomType) {
        move(0.9) { hud.locate(Highlight.CategoryButton(type.category))?.centre() }
        click { game.openCategory(type.category) }
        wait(0.6)
        move(0.8) { hud.locate(Highlight.BuildCard(type))?.let { Point(it.x + 120.0, it.y + 30.0) } }
        click { game.tool = Tool.Build(type) }
        wait(0.5)
    }

    private fun place(type: RoomType, floor: Int, x: Int) {
        move(0.9) { field(floor, x + type.width / 2.0) }
        click { sim.build(type, floor, x) }
        wait(0.4)
    }

    /** Builds the lobby piece by piece while the pointer drags along the ground floor. */
    private fun drag(from: Int, to: Int, seconds: Double) {
        steps += object : Step() {
            var built = from - 1
            override fun tick(t: Double, since: Double): Boolean {
                val f = (since / seconds).coerceIn(0.0, 1.0)
                val reach = from + ((to - from) * f).toInt()
                cursor.xy(field(GROUND_FLOOR, reach + 0.5))
                if (since == 0.0) cursor.press()
                if (reach > built) {
                    sim.build(sim.planLobby(from, reach))
                    built = reach
                }
                return f >= 1.0
            }
        }
    }

    /** Stops building, like a right click: the tool and the list go away. */
    private fun done() = act { game.tool = null; game.category = null }

    /** The "Weiter" button of the tutorial card. */
    private fun next() {
        move(1.0) { hud.tutorialCard?.let { Point(it.right - 18.0 - 55.0, it.bottom - 16.0 - 18.0) } }
        click { game.tutorial?.next() }
    }

    private fun field(floor: Int, x: Double): Point {
        val r = tower.screenRect(floor, x, 0.0)
        return Point(r.x, r.y + r.height * 0.55)
    }

    private fun roomCentre(role: RoomRole): Point? = sim.tower.allRooms.firstOrNull { it.type.role == role }
        ?.let { tower.screenRect(it.floor, it.x.toDouble(), it.width.toDouble()).centre() }

    private fun korlibs.math.geom.Rectangle.centre() = Point(x + width / 2, y + height / 2)

    // ---------------------------------------------------------------- steps

    private fun wait(seconds: Double) {
        steps += object : Step() {
            override fun tick(t: Double, since: Double) = since >= seconds
        }
    }

    private fun waitUntil(max: Double, condition: () -> Boolean) {
        steps += object : Step() {
            override fun tick(t: Double, since: Double) = condition() || since >= max
        }
    }

    private fun act(block: () -> Unit) {
        steps += object : Step() {
            override fun tick(t: Double, since: Double): Boolean {
                block()
                return true
            }
        }
    }

    private fun click(block: () -> Unit) {
        act { cursor.press(); block() }
        wait(0.25)
    }

    /** Glides the pointer to where [target] is when the move starts (the HUD may have changed since the script was written). */
    private fun move(seconds: Double, target: () -> Point?) {
        steps += object : Step() {
            var from = Point(0.0, 0.0)
            var to: Point? = null
            override fun tick(t: Double, since: Double): Boolean {
                if (since == 0.0) {
                    from = Point(cursor.x, cursor.y)
                    to = target()
                }
                val end = to ?: return true
                val f = (since / seconds).coerceIn(0.0, 1.0)
                val e = (1 - cos(PI * f)) / 2
                cursor.xy(from.x + (end.x - from.x) * e, from.y + (end.y - from.y) * e)
                return f >= 1.0
            }
        }
    }

    private fun camera() = tower.filmCamera(mid + LOBBY / 2.0 + 2.35, 0.2, 0.85)

    /** Called every film frame with the clip time; returns true once the script is over. */
    fun tick(t: Double, dt: Double): Boolean {
        // the window may still be resized in the first moments, which lays out the screen again
        if (t < 3.0) camera()
        cursor.parent?.let { if (it.lastChild != cursor) it.addChild(cursor) }
        cursor.update(dt)
        while (current < steps.size) {
            if (stepStart < 0) stepStart = t
            if (!steps[current].tick(t, t - stepStart)) return false
            current++
            stepStart = -1.0
        }
        return true
    }

    /** A drawn mouse pointer with a ring on every click, in front of everything. */
    private class Cursor : Container() {
        private val ring = graphics {
            fill(RGBA(255, 201, 77, 255)) { circle(Point(0.0, 0.0), 18.0) }
        }.also { it.alpha = 0.0 }
        private var ringAge = 99.0

        init {
            graphics {
                fill(RGBA(15, 18, 32)) {
                    moveTo(Point(-2.0, -3.0)); lineTo(Point(-2.0, 25.0)); lineTo(Point(5.0, 19.0)); lineTo(Point(10.0, 30.0))
                    lineTo(Point(16.0, 27.0)); lineTo(Point(11.0, 17.0)); lineTo(Point(21.0, 16.0)); close()
                }
                fill(RGBA(255, 255, 255)) {
                    moveTo(Point(0.0, 0.0)); lineTo(Point(0.0, 20.0)); lineTo(Point(5.5, 15.0)); lineTo(Point(10.5, 26.0))
                    lineTo(Point(13.5, 24.5)); lineTo(Point(8.5, 14.0)); lineTo(Point(16.0, 13.5)); close()
                }
            }
        }

        fun press() {
            ringAge = 0.0
        }

        fun update(dt: Double) {
            ringAge += dt
            val f = (ringAge / 0.45).coerceIn(0.0, 1.0)
            ring.scale = 0.4 + f * 1.2
            ring.alpha = 0.7 * (1 - f)
        }
    }

    companion object {
        /** Width of the filmed lobby in fields: four flats fit on it. */
        const val LOBBY = 24
    }
}
