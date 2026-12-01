package crazytower.game

import com.github.quillraven.fleks.Entity
import crazytower.core.BuildPlan
import crazytower.core.GROUND_FLOOR
import crazytower.core.Loc
import crazytower.core.Lot
import crazytower.core.PlaceCheck
import crazytower.core.Room
import crazytower.core.RoomRole
import crazytower.core.RoomType
import crazytower.core.Simulation
import crazytower.core.Gates
import crazytower.core.Tower
import crazytower.core.ecs.Person
import crazytower.core.ecs.Position
import crazytower.core.ecs.Riding
import crazytower.core.ecs.Route
import crazytower.core.nav.Leg
import crazytower.core.transport.Elevators
import crazytower.core.transport.Car
import crazytower.core.tr
import crazytower.core.whereOf
import crazytower.core.undoableBuild
import crazytower.core.undoableDemolish
import crazytower.game.ui.bakedLabel
import crazytower.game.ui.formatMoney
import crazytower.game.ui.label
import korlibs.event.Key
import korlibs.event.MouseButton
import korlibs.image.color.Colors
import korlibs.image.color.RGBA
import korlibs.korge.input.keys
import korlibs.korge.input.onDown
import korlibs.korge.input.onMove
import korlibs.korge.input.onScroll
import korlibs.korge.input.onUpAnywhere
import korlibs.korge.view.*
import korlibs.math.geom.Anchor
import korlibs.math.geom.Point
import korlibs.math.geom.Size
import korlibs.math.interpolation.toRatio
import kotlin.math.PI
import kotlin.math.abs
import kotlin.math.roundToInt
import kotlin.math.cos
import kotlin.math.floor
import kotlin.math.max
import kotlin.math.min
import kotlin.random.Random

/** Express shafts are tinted towards [EXPRESS_RED]. */
private val EXPRESS_TINT = RGBA(255, 150, 140)

/** Screen metrics of the tower at zoom 1: the native art is shown at twice its size. */
object Metrics {
    const val SEG = 48.0
    const val FLOOR = 96.0
    /** Height of the floor slab at the bottom of each floor; people stand on top of it. */
    const val FEET = 8.0
    /** Height of an adult from the feet to the top of the head, to scale with the doors in the room art. */
    const val PERSON = 54.0

    fun x(segments: Number) = segments.toDouble() * SEG
    fun floorTop(floor: Int) = -(floor + 1) * FLOOR
    fun floorBottom(floor: Int) = -floor * FLOOR
}

/** What a click in the tower would do at the current mouse position. */
data class Hover(val floor: Int, val segment: Float, val screen: Point)

/**
 * The tower world: backdrop, rooms and people, plus the camera (pan and zoom).
 * It mirrors the simulation every frame; it never changes the simulation itself
 * except through [GameController] commands.
 */
class TowerView(
    private val sim: Simulation,
    private val game: GameController,
    private val assets: Assets,
    private var screenWidth: Double,
    private var screenHeight: Double,
    /** False on the title screen: the tower is only shown, mouse and keys do nothing. */
    interactive: Boolean = true,
) : Container() {
    /** Everything that moves with the camera. */
    val world = container()
    private val sky = world.solidRect(1.0, 1.0, Theme.SKY)
    /** Stars and the Earth while the tower is on the moon. */
    private val moonSky = world.container { visible = false }
    /** The city skyline, hidden on the moon. */
    private val skyline = ArrayList<View>()
    private val backdrop = world.container()
    private val lotMarks = backdrop.container()
    private var drawnLot = -1
    private val dusk = world.solidRect(1.0, 1.0, RGBA(0, 0, 0, 0))
    private val roomsLayer = world.container()
    /** People busy inside rooms: behind stairs and elevator shafts that run through the room. */
    private val insideLayer = world.container()
    private val waysLayer = world.container()
    private val carsLayer = world.container()
    private val peopleLayer = world.container()
    private val overlay = world.container()

    init {
        // clicks are worked out from the camera (see [updateHover]), so KorGE need not test
        // thousands of rooms and people under the mouse every frame
        for (layer in listOf(roomsLayer, insideLayer, waysLayer, carsLayer, peopleLayer)) layer.mouseChildren = false
    }
    /** Exclamation marks and angry faces over rooms nobody moves into. */
    private val problemLayer = world.container()
    private val problemViews = HashMap<Int, View>()
    private var problemTime = 0.0
    /** Badges over running events, and the giant cat on the roof. */
    private val eventLayer = world.container()
    private val eventViews = HashMap<String, View>()

    private val roomViews = HashMap<Int, View>()
    private val roomArt = HashMap<Int, String>()
    private val carViews = HashMap<Int, Container>()
    private val carLabels = HashMap<Int, Text>()
    private val personViews = HashMap<Int, Image>()

    /** Entity ids met in this frame's [syncPeople], reused every frame. */
    private val seenPeople = java.util.BitSet()
    private var drawnVersion = -1
    private var drawnLooks = -1
    private var drawnDark = false
    private var artCheck = 0

    private val ghost = overlay.container { visible = false }
    private val shaftHandles = overlay.container()
    private var drawnHandles: Any? = null
    private var handles: List<Handle> = emptyList()

    /** The end module of a selected shaft whose arrow the player is dragging. */
    private var arrowDrag: Room? = null

    /** The press hit a shaft handle, so letting go must not select anything. */
    private var handlePressed = false
    private val selectionFrame = overlay.container { visible = false }
    private val personMarker = overlay.graphics {
        fill(Theme.SELECT) {
            moveTo(Point(-6.0, -10.0)); lineTo(Point(6.0, -10.0)); lineTo(Point(0.0, 0.0)); close()
        }
    }.also { it.visible = false }

    var hover: Hover? = null
        private set

    /** Set by the HUD: true when the mouse is over an interface element. */
    var isOverUi: (Point) -> Boolean = { false }

    /** Placement feedback for the HUD tooltip: text and whether the spot is valid. */
    var ghostInfo: Pair<String, Boolean>? = null
        private set

    private var zoom = 1.0

    /** Where the left button went down with a build tool: the anchor of a lobby or shaft drag. */
    private var pressHover: Hover? = null

    /** The end module of a shaft or staircase the player grabbed to shorten it. */
    private var grabbedEnd: Room? = null
    private var dragStart: Point? = null
    private var dragOrigin = Point(0.0, 0.0)
    private var dragging = false

    /** An invisible full-screen hit area so clicks in empty sky still reach us. */
    private val hit = SolidRect(screenWidth, screenHeight, RGBA(0, 0, 0, 0)).also { addChildAt(it, 0) }

    init {
        drawBackdrop()
        world.x = screenWidth / 2 - Metrics.x(sim.lotWidth / 2)
        world.y = screenHeight - 170.0
        if (interactive) setupInput()
    }

    // ---------------------------------------------------------------- backdrop

    private fun syncSky() {
        val light = DayLight.light(sim.clock.minuteOfDay)
        sky.color = DayLight.skyColor(light)
        dusk.color = RGBA(10, 12, 30, ((1 - light) * 110).toInt())
        val onMoon = sim.activeEvents.any { it.id == "moon" }
        if (onMoon) {
            if (moonSky.numChildren == 0) EventArt.moonSky(moonSky, Metrics.x(sim.lotWidth))
            sky.color = RGBA(6, 6, 18)
            dusk.color = RGBA(0, 0, 0, 0)
        }
        moonSky.visible = onMoon
        skyline.forEach { it.visible = !onMoon }
    }

    private fun drawBackdrop() {
        val lotWidth = Metrics.x(sim.tower.width)
        sky.size(lotWidth + 20000, 20000.0).xy(-10000.0, -18000.0)
        dusk.size(lotWidth + 20000, 18000.0).xy(-10000.0, -18000.0 + 0.0)
        val random = Random(42)
        // low-poly skyline in two layers
        for ((color, maxHeight) in listOf(Theme.SKY_FAR to 900.0, Theme.SKY_NEAR to 520.0)) {
            // drawn once at its own size: scaled to window pixels the skyline would be a texture wider than the GPU allows
            backdrop.graphics {
                fill(color) {
                    moveTo(Point(-4000.0, 0.0))
                    var x = -4000.0
                    while (x < lotWidth + 4000) {
                        val h = 120 + random.nextDouble() * maxHeight
                        val w = 140 + random.nextDouble() * 260
                        lineTo(Point(x, -h))
                        lineTo(Point(x + w * 0.5, -h - random.nextDouble() * 80))
                        lineTo(Point(x + w, -h * (0.7 + random.nextDouble() * 0.3)))
                        x += w
                    }
                    lineTo(Point(x, 0.0))
                    close()
                }
            }.also { it.autoScaling = false; skyline += it }
        }
        backdrop.solidRect(lotWidth + 8000, 3000.0, Theme.GROUND).xy(-4000.0, 0.0)
        backdrop.solidRect(lotWidth + 8000, 20.0, Theme.GROUND_DARK).xy(-4000.0, 6.0)
        backdrop.solidRect(lotWidth + 8000, Metrics.FEET, Theme.STREET).xy(-4000.0, -Metrics.FEET)
        drawLot()
    }

    /** Writes the signs in the tower again, after the language changed. */
    fun relabel() = drawLot()

    /** The decorations on the roof and Granny Hildegard's side entrances; redrawn when they change. */
    private val extrasLayer = world.container()
    private var drawnExtras: Any? = null

    private fun syncExtras() {
        val e = sim.endgame
        val roof = sim.tower.allRooms.maxOfOrNull { it.floor } ?: return
        val left = sim.tower.allRooms.filter { it.floor == roof }.minOf { it.x }
        val right = sim.tower.allRooms.filter { it.floor == roof }.maxOf { it.x + it.width }
        val key = listOf(e.decor.toList(), e.gates, roof, left, right)
        if (key == drawnExtras) return
        drawnExtras = key
        extrasLayer.removeChildren()
        val top = Metrics.floorTop(roof)
        val mid = Metrics.x(left) + (Metrics.x(right) - Metrics.x(left)) / 2
        if ("laser" in e.decor) {
            // beams fanning out into the night sky
            for (i in -3..3) {
                extrasLayer.solidRect(6.0, 900.0, Theme.alpha(if (i % 2 == 0) Theme.SELECT else Theme.ALARM, 0.35)).also {
                    it.xy(mid + i * 24.0, top - 4.0)
                    it.anchor(0.5, 1.0)
                    it.rotation = korlibs.math.geom.Angle.fromDegrees(i * 9.0)
                }
            }
        }
        if ("gold" in e.decor) {
            // a gold spire and gold edges along the roof
            extrasLayer.solidRect(Metrics.x(right) - Metrics.x(left), 6.0, Theme.GOLD).xy(Metrics.x(left), top - 6.0)
            extrasLayer.solidRect(10.0, 140.0, Theme.GOLD).xy(mid - 5.0, top - 146.0)
            extrasLayer.solidRect(26.0, 10.0, Theme.GOLD).xy(mid - 13.0, top - 40.0)
        }
        if ("neon" in e.decor) {
            val sign = extrasLayer.bakedLabel("CRAZYTOWER", 54.0, Theme.ALARM, Theme.bodyBold)
            sign.xy(mid - sign.width / 2, top - 76.0)
        }
        if ("disco" in e.decor) {
            val x = Metrics.x(right) - 70.0
            extrasLayer.solidRect(2.0, 40.0, Theme.TEXT).xy(x + 19.0, top - 40.0)
            extrasLayer.solidRect(40.0, 40.0, Theme.TEXT_DIM).xy(x, top - 80.0)
            for (i in 0 until 4) for (j in 0 until 4) if ((i + j) % 2 == 0) extrasLayer.solidRect(10.0, 10.0, Theme.TEXT).xy(x + i * 10.0, top - 80.0 + j * 10.0)
        }
        if ("duck" in e.decor) {
            // a giant rubber duck at the left end of the roof
            val x = Metrics.x(left) + 20.0
            extrasLayer.solidRect(110.0, 50.0, Theme.GOLD).xy(x, top - 50.0)
            extrasLayer.solidRect(54.0, 46.0, Theme.GOLD).xy(x + 64.0, top - 92.0)
            extrasLayer.solidRect(26.0, 12.0, Theme.ALARM).xy(x + 116.0, top - 72.0)
            extrasLayer.solidRect(8.0, 8.0, Theme.INK).xy(x + 96.0, top - 82.0)
        }
        for (gate in Gates.all.take(e.gates)) {
            // a side door in the ground floor, with Granny Hildegard's flower box
            val x = Metrics.x(gate.x)
            extrasLayer.solidRect(52.0, 74.0, Theme.INK).xy(x - 26.0, Metrics.floorBottom(0) - 74.0)
            extrasLayer.solidRect(44.0, 66.0, Theme.GOLD.withAd(0.75)).xy(x - 22.0, Metrics.floorBottom(0) - 70.0)
            extrasLayer.solidRect(60.0, 8.0, Theme.GOOD).xy(x - 30.0, Metrics.floorBottom(0) - 82.0)
        }
    }

    /** Lot markers, the plot that is for sale next and the locked basement. Redrawn when the lot changes. */
    private fun drawLot() {
        drawnLot = sim.lotWidth
        backdrop.addChild(lotMarks) // on top of the ground and skyline
        lotMarks.removeChildren()
        val right = Metrics.x(sim.lotWidth)
        for (x in listOf(0.0, right)) lotMarks.solidRect(4.0, 24.0, Theme.GOLD).xy(x - 2, -24.0)
        val next = Lot.next(sim.bestStars)
        if (next != null) {
            val end = Metrics.x(next.width)
            lotMarks.solidRect(end - right, 6.0, Theme.GOLD.withAd(0.35)).xy(right, -6.0)
            lotMarks.solidRect(4.0, 16.0, Theme.GOLD.withAd(0.5)).xy(end - 2, -16.0)
            val sign = lotMarks.bakedLabel(tr("ZU VERKAUFEN · ab ${next.stars} Sternen", "FOR SALE · from ${next.stars} stars"), 22.0, Theme.GOLD, Theme.bodyBold)
            sign.xy(right + (end - right - sign.width) / 2, -Metrics.FEET - 36.0)
        }
        if (!sim.basementOpen) {
            val sign = lotMarks.bakedLabel(tr("Keller ab ${Lot.BASEMENT_STARS} Sternen", "Basement from ${Lot.BASEMENT_STARS} stars"), 22.0, Theme.TEXT_DIM, Theme.bodyBold)
            sign.xy((right - sign.width) / 2, 40.0)
        }
    }

    // ---------------------------------------------------------------- sync

    /** Mirrors the simulation into views. Called once per frame with the real seconds since the last one. */
    fun sync(dtSeconds: Double = 0.0) {
        val dark = DayLight.isDark(sim.clock.minuteOfDay)
        var t = System.nanoTime()
        fun lap(part: Int) {
            val now = System.nanoTime()
            partNanos[part] = now - t
            t = now
        }
        if (drawnVersion != sim.tower.version || drawnLooks != sim.looksVersion || drawnDark != dark || ++artCheck % 60 == 0) {
            drawnDark = dark
            rebuildRooms()
        }
        if (drawnLot != sim.lotWidth) drawLot()
        syncExtras()
        syncSky()
        cull()
        lap(0)
        syncCars()
        lap(1)
        syncPeople()
        lap(2)
        syncOverlay()
        syncProblems(dtSeconds)
        syncEvents()
        syncMoney(dtSeconds)
        lap(3)
    }

    /** Floors on screen, with one floor to spare above and below. */
    private var shownFloors = IntRange.EMPTY
    private var culledVersion = -1

    /**
     * Texts in the tower are [crazytower.game.ui.BakedText]: a vector-font text would be drawn anew
     * on the processor in every frame the camera moves.
     *
     * KorGE draws every visible view, on screen or not. A full tower has thousands of rooms and
     * people, so everything outside the floors on screen is switched off.
     */
    private fun cull() {
        val top = -world.y / zoom
        val bottom = (screenHeight - world.y) / zoom
        val floors = (floor(-bottom / Metrics.FLOOR).toInt() - 1)..(floor(-top / Metrics.FLOOR).toInt() + 1)
        if (floors == shownFloors && culledVersion == drawnRoomsVersion) return
        shownFloors = floors
        culledVersion = drawnRoomsVersion
        for ((id, view) in roomViews) {
            val layer = roomLayers[id] ?: continue
            val shown = (roomFloors[id] ?: 0) in floors
            if (shown && view.parent == null) view.addTo(layer)
            if (!shown && view.parent != null) view.removeFromParent()
        }
    }

    /** Nanoseconds of the last [sync], per part in [PARTS], for the debug overlay. */
    val partNanos = LongArray(PARTS.size)

    /** People drawn in the last frame. */
    var peopleShown = 0
        private set

    val roomCount: Int get() = roomViews.size

    companion object {
        val PARTS = listOf("Räume", "Aufzüge", "Leute", "Rest")

        /** "3 Etagen" or "3 floors". */
        fun floors(n: Int): String = if (n == 1) tr("1 Etage", "1 floor") else tr("$n Etagen", "$n floors")

        fun removeText(floorCount: Int, refund: Long): String =
            tr("${floors(floorCount)} abbauen · ${formatMoney(refund)} zurück", "Remove ${floors(floorCount)} · ${formatMoney(refund)} back")

        fun shortenedText(name: String, floorCount: Int, refund: Long): String =
            tr("$name um ${floors(floorCount)} gekürzt, ${formatMoney(refund)} zurück", "$name shortened by ${floors(floorCount)}, ${formatMoney(refund)} back")
    }

    private class Floater(val view: Text, var age: Double)

    private val floaters = ArrayList<Floater>()

    /** Payments rise as "+1.800 $" from the room that paid, and fade away. */
    private fun syncMoney(dt: Double) {
        val fresh = sim.finance.fresh
        while (fresh.isNotEmpty()) {
            val payment = fresh.removeFirst()
            val where = payment.where ?: continue
            if (payment.amount > 0) Sfx.play(Sfx.CASH, gapMillis = 400)
            if (!Options.current.moneyPopups) continue
            val text = (if (payment.amount > 0) "+" else "") + formatMoney(payment.amount)
            // the bitmap font shares one texture; a vector font gives every popup a texture of its own
            val view = overlay.text(text, textSize = 22.0, color = if (payment.amount > 0) Theme.GOOD else Theme.ALARM, font = Theme.numbers)
            view.xy(Metrics.x(where.x) - view.width / 2, Metrics.floorTop(where.floor) + 18.0)
            floaters += Floater(view, 0.0)
        }
        val it = floaters.iterator()
        while (it.hasNext()) {
            val f = it.next()
            f.age += dt
            f.view.y -= dt * 30
            f.view.alpha = (1.0 - (f.age - 1.2) / 0.8).coerceIn(0.0, 1.0)
            if (f.age > 2.0) {
                f.view.removeFromParent()
                it.remove()
            }
        }
    }

    /** Floor and layer of every room view, for [cull]. */
    private val roomFloors = HashMap<Int, Int>()
    private val roomLayers = HashMap<Int, Container>()

    /** Counts up whenever room views were made or thrown away. */
    private var drawnRoomsVersion = 0

    private fun rebuildRooms() {
        drawnRoomsVersion++
        drawnVersion = sim.tower.version
        drawnLooks = sim.looksVersion
        val alive = sim.tower.allRooms.associateBy { it.id }
        roomViews.keys.filter { it !in alive }.forEach { roomViews.remove(it)?.removeFromParent() }
        for (room in alive.values) {
            // the key includes position and width: a lobby that grew by merging keeps its id and art
            val art = "${artFor(room)}@${room.x}+${room.width}*${room.upgrade}"
            if (room.id !in roomViews || roomArt[room.id] != art) {
                roomViews.remove(room.id)?.removeFromParent()
                roomViews[room.id] = createRoomView(room)
                roomArt[room.id] = art
                roomFloors[room.id] = room.floor
                roomLayers[room.id] = if (room.type.role.isWay) waysLayer else roomsLayer
            }
        }
    }

    /**
     * Day art, the run-down version when its people are unhappy, or the night version
     * when it's dark, whenever the atlases have one.
     */
    private fun artFor(room: Room): String {
        val key = RoomLooks.art(sim, room)
        val mood = sim.moodOf(room)
        return when {
            mood != null && mood < Simulation.UNHAPPY && !Film.tidy && assets.hasRoom(key + "_rundown") -> key + "_rundown"
            DayLight.isDark(sim.clock.minuteOfDay) && assets.hasRoom(key + "_night") -> key + "_night"
            else -> key
        }
    }

    /** Elevator cabins glide over their shafts; the number shows how many people ride along. */
    private fun syncCars() {
        val alive = HashSet<Int>()
        for (car in sim.elevators.cars.values) {
            car.cabins.forEachIndexed { i, cabin ->
                val key = car.id * 16 + i
                alive += key
                val view = carViews.getOrPut(key) {
                    carsLayer.container {
                        assets.sprite(this, if (car.express) WorldSprites.CABIN_EXPRESS else WorldSprites.CABIN)
                    }.also { carLabels[key] = it.label("", 14.0, Theme.GOLD, Theme.numbers).xy(20.0, 30.0) }
                }
                view.visible = cabin.position.roundToInt() in shownFloors
                if (!view.visible) return@forEachIndexed
                view.xy(Metrics.x(car.x) + 16.0, Metrics.floorTop(0) - cabin.position * Metrics.FLOOR + 6.0)
                carLabels.getValue(key).text = if (cabin.riders.isEmpty()) "" else cabin.riders.size.toString()
            }
        }
        carViews.keys.filter { it !in alive }.forEach {
            carViews.remove(it)?.removeFromParent()
            carLabels.remove(it)
        }
    }

    private fun createRoomView(room: Room): View {
        val layer = if (room.type.role.isWay) waysLayer else roomsLayer
        val view = layer.container { xy(Metrics.x(room.x), Metrics.floorTop(room.floor)) }
        val key = artFor(room)
        val art = assets.room(key)
        // most art covers 6 segments, the luxury offices have pictures 12 segments wide
        val tileSegments = (art.width / Assets.ROOM_ART_SEGMENT).coerceAtLeast(1)
        val tiles = (room.width + tileSegments - 1) / tileSegments
        // rooms without night art are dimmed so they don't glow in the dark
        val dimmed = DayLight.isDark(sim.clock.minuteOfDay) && !key.endsWith("_night")
        // a long lobby gets a door at each end; the right one is the left one mirrored
        val entrance = if (room.type.role == RoomRole.LOBBY && room.floor == GROUND_FLOOR && tiles >= 2) entranceArt(key) else null
        // No clip container: clipping ends KorGE's draw call, twice per room. The tile that would
        // stick out of the room shows only the part of its picture that fits instead.
        val artScale = 2.0 / Assets.ROOM_ART_SCALE
        val roomPixels = (Metrics.x(room.width) / artScale).roundToInt()
        val floorPixels = (Metrics.FLOOR / artScale).roundToInt()
        for (i in 0 until tiles) {
            val last = i == tiles - 1
            val mirrored = entrance != null && last
            val tile = when {
                entrance != null && (i == 0 || last) -> entrance
                else -> art
            }
            // the mirrored entrance starts at the right end of the lobby and runs leftwards, at most the whole room
            val start = if (mirrored) 0 else (Metrics.x(i * tileSegments) / artScale).roundToInt()
            val w = minOf(tile.width, roomPixels - start)
            val h = minOf(tile.height, floorPixels)
            if (w <= 0) continue
            view.image(if (w < tile.width || h < tile.height) tile.sliceWithSize(0, 0, w, h) else tile) {
                scale = artScale
                x = Metrics.x(i * tileSegments)
                if (mirrored) {
                    // mirrored and pushed against the right end of the lobby
                    scaleX = -scaleX
                    x = Metrics.x(room.width)
                }
                if (room.type.express) colorMul = EXPRESS_TINT
                if (dimmed) colorMul = RGBA(120, 124, 165)
            }
        }
        // done-up rooms wear their level as little stars in the corner
        for (i in 0 until room.upgrade) {
            assets.sprite(view, WorldSprites.STAR).xy(Metrics.x(room.width) - 18.0 - i * 16.0, 4.0)
        }
        return view
    }

    /** The entrance art matching a lobby art key (day, night or run-down), if the atlas has it. */
    private fun entranceArt(lobbyKey: String) =
        listOf("_night", "_rundown").firstOrNull { lobbyKey.endsWith(it) }.orEmpty()
            .let { suffix -> "lobby_entrance$suffix" }
            .takeIf { assets.hasRoom(it) }
            ?.let { assets.room(it) }

    /**
     * Where the people waiting for an elevator stand: in a line in front of the doors, the
     * first one closest, like in SimTower. Long lines continue on the other side of the shaft.
     * Maps entity id to x in segments, whether they face left and how many minutes they have waited.
     */
    private fun elevatorQueues(): Map<Int, QueueSpot> {
        val spots = HashMap<Int, QueueSpot>()
        val now = sim.clock.totalMinutes
        for (car in sim.elevators.cars.values) {
            for (line in car.waiting.values) {
                line.sortedBy { car.waitingSince[it] ?: 0.0 }.forEachIndexed { i, entity ->
                    val waited = now - (car.waitingSince[entity] ?: now)
                    spots[entity.id] = if (i < QUEUE_SIDE) {
                        QueueSpot(car.x - QUEUE_GAP * (i + 0.6f), false, waited)
                    } else {
                        QueueSpot(car.x + 2 + QUEUE_GAP * (i - QUEUE_SIDE + 0.6f), true, waited)
                    }
                }
            }
        }
        return spots
    }

    private fun syncPeople() {
        peopleShown = 0
        val seen = seenPeople.apply { clear() }
        val queues = elevatorQueues()
        val family = sim.world.family { all(Person, Position) }
        family.forEach { entity ->
            val pos = entity[Position]
            seen.set(entity.id)
            // off screen: not drawn, and not worth placing either. Taken out of the tree, so KorGE
            // doesn't walk over thousands of hidden views every frame
            if (pos.floor !in shownFloors) {
                personViews[entity.id]?.let { view ->
                    view.visible = false
                    if (view.parent != null) view.removeFromParent()
                }
                return@forEach
            }
            val person = entity[Person]
            val view = personViews.getOrPut(entity.id) {
                // every sheet has the 4x size ([Assets]), so all people are smoothed alike and share a draw call
                peopleLayer.image(assets.person(person.look, 0), Anchor.BOTTOM_CENTER) { smoothing = true }
            }
            val moving = entity has Route
            val frame = if (moving) 1 + (floor(pos.x * 3).toInt() and 1) else 0
            view.bitmap = assets.person(person.look, frame)
            val queued = queues[entity.id]
            // standing still in a room puts them behind a shaft; walking and queueing stays in front
            val layer = if (!moving && queued == null && entity hasNo Riding) insideLayer else peopleLayer
            if (view.parent !== layer) view.addTo(layer)
            val facingLeft = queued?.facingLeft ?: pos.facingLeft
            // the longer they wait for the elevator, the redder they get
            view.colorMul = queued?.let { waitTint(it.waited) } ?: Colors.WHITE
            if (queued != null) {
                view.bitmap = assets.person(person.look, 0)
                view.x = Metrics.x(queued.x)
            } else {
                // people standing at the same spot stand a little apart
                val queueing = !moving || (entity[Route].legs.firstOrNull() is Leg.Ride)
                view.x = Metrics.x(pos.x) + if (queueing) ((entity.id % 7) - 3) * 5.0 else 0.0
            }
            view.y = Metrics.floorBottom(pos.floor) - Metrics.FEET
            val scale = assets.towerScale(person.look)
            view.scaleX = if (facingLeft) -scale else scale
            view.scaleY = scale
            // with a thinner crowd only every second or fourth person is drawn, but never the selected one
            val shown = (entity.id % 4) < Options.current.crowd * 4 || (game.selection as? Selection.PersonSel)?.entity == entity
            view.visible = shown && PeopleVisibility.isVisible(sim, entity)
            if (view.visible) peopleShown++
        }
        val gone = personViews.keys.filter { !seen.get(it) }
        for (id in gone) personViews.remove(id)?.removeFromParent()
    }

    private fun syncOverlay() {
        val sel = game.selection
        selectionFrame.visible = false
        personMarker.visible = false
        when (sel) {
            is Selection.RoomSel -> sim.tower.room(sel.roomId)?.let { room ->
                frame(selectionFrame, Metrics.x(room.width), Metrics.FLOOR, Theme.SELECT)
                selectionFrame.xy(Metrics.x(room.x), Metrics.floorTop(room.floor))
                selectionFrame.visible = true
            } ?: run { game.selection = null }
            is Selection.PersonSel -> {
                val view = personViews[sel.entity.id]
                if (view == null || !sim.world.contains(sel.entity)) {
                    game.selection = null
                } else {
                    personMarker.xy(view.x, view.y - Metrics.PERSON - 6.0)
                    personMarker.visible = view.visible
                }
            }
            null -> {}
        }
        syncHandles()
        updateGhost()
    }

    /**
     * A badge bobs over every room the simulation knows nobody will move into. Clicking the
     * room shows the reason in the inspector.
     */
    private fun syncProblems(dt: Double) {
        problemTime += dt
        val problems = sim.roomProblems
        problemViews.keys.filter { it !in problems }.forEach { problemViews.remove(it)?.removeFromParent() }
        for ((id, problem) in problems) {
            val room = sim.tower.room(id) ?: continue
            val key = if (problem.far) 1 else 0
            var view = problemViews[id]
            if (view == null || view.name != "$key") {
                view?.removeFromParent()
                view = assets.sprite(problemLayer, if (problem.far) WorldSprites.PROBLEM_ANGRY else WorldSprites.PROBLEM).also { it.name = "$key" }
                problemViews[id] = view
            }
            view.visible = room.floor in shownFloors
            view.x = Metrics.x(room.centerX)
            view.y = Metrics.floorTop(room.floor) + 26.0 + kotlin.math.sin(problemTime * 3 + id) * 3
        }
    }

    /**
     * A bobbing badge over every running event that has a place in the tower; clicking the room
     * under it shows the event and its remedy in the inspector. The giant cat sits on the roof.
     */
    private fun syncEvents() {
        val running = sim.activeEvents.associateBy { "${it.id}@${it.started}" }
        eventViews.keys.filter { it !in running }.forEach { eventViews.remove(it)?.removeFromParent() }
        for ((key, event) in running) {
            val where = sim.whereOf(event) ?: continue
            if (event.id == "giantcat") {
                val cat = eventViews.getOrPut(key) { EventArt.giantCat(eventLayer) }
                cat.x = Metrics.x(where.x)
                cat.y = Metrics.floorTop(where.floor) + kotlin.math.sin(problemTime * 1.5) * 1.5
                continue
            }
            val view = eventViews.getOrPut(key) { assets.sprite(eventLayer, WorldSprites.BADGE) }
            view.visible = where.floor in shownFloors
            view.x = Metrics.x(where.x)
            view.y = Metrics.floorTop(where.floor) + 26.0 + kotlin.math.sin(problemTime * 4 + event.started) * 3
        }
    }

    // ---------------------------------------------------------------- shaft handles

    private enum class HandleKind { UP, DOWN, ADD_CABIN, REMOVE_CABIN }

    /** A clickable spot next to the selected shaft, in world coordinates. */
    private data class Handle(val kind: HandleKind, val x: Double, val y: Double, val w: Double, val h: Double) {
        fun contains(p: Point) = p.x in x..x + w && p.y in y..y + h
    }

    /** The shaft of the selected elevator module, if one is selected. */
    private fun selectedShaft(): Pair<Room, Car>? {
        val room = (game.selection as? Selection.RoomSel)?.let { sim.tower.room(it.roomId) } ?: return null
        if (room.type.role != RoomRole.ELEVATOR) return null
        val car = sim.elevators.cars.values.firstOrNull { it.x == room.x && it.express == room.type.express && room.floor in it.floors } ?: return null
        return room to car
    }

    /**
     * A selected shaft shows arrows above and below to drag it longer or shorter, and
     * plus and minus buttons for cabins next to the selected floor.
     */
    private fun syncHandles() {
        val shaft = selectedShaft()
        val key = shaft?.let { (room, car) -> listOf(car.id, car.bottom, car.top, room.floor, car.cabins.size, sim.checkCabin(car).ok) }
        if (key == drawnHandles) return
        drawnHandles = key
        shaftHandles.removeChildren()
        handles = emptyList()
        val (room, car) = shaft ?: return
        val left = Metrics.x(car.x)
        val width = Metrics.x(2)
        val size = 34.0
        val side = left + width + 6
        val mid = Metrics.floorTop(room.floor) + Metrics.FLOOR / 2
        handles = listOf(
            Handle(HandleKind.UP, left + (width - size) / 2, Metrics.floorTop(car.top) - size - 4, size, size),
            Handle(HandleKind.DOWN, left + (width - size) / 2, Metrics.floorBottom(car.bottom) + 4, size, size),
            Handle(HandleKind.ADD_CABIN, side, mid - size - 2, size, size),
            Handle(HandleKind.REMOVE_CABIN, side, mid + 2, size, size),
        )
        for (handle in handles) {
            val enabled = when (handle.kind) {
                HandleKind.ADD_CABIN -> sim.checkCabin(car).ok
                HandleKind.REMOVE_CABIN -> car.cabins.size > 1
                else -> true
            }
            val color = if (enabled) Theme.SELECT else Theme.TEXT_LOCKED
            shaftHandles.container {
                xy(handle.x, handle.y)
                graphics {
                    fill(Theme.INK) { roundRect(0.0, 0.0, handle.w, handle.h, 6.0, 6.0) }
                    val c = handle.w / 2
                    fill(color) {
                        when (handle.kind) {
                            HandleKind.UP -> { moveTo(Point(c, 7.0)); lineTo(Point(handle.w - 7, handle.h - 9)); lineTo(Point(7.0, handle.h - 9)); close() }
                            HandleKind.DOWN -> { moveTo(Point(c, handle.h - 7)); lineTo(Point(handle.w - 7, 9.0)); lineTo(Point(7.0, 9.0)); close() }
                            HandleKind.ADD_CABIN -> { rect(8.0, c - 2.5, handle.w - 16, 5.0); rect(c - 2.5, 8.0, 5.0, handle.h - 16) }
                            HandleKind.REMOVE_CABIN -> rect(8.0, c - 2.5, handle.w - 16, 5.0)
                        }
                    }
                }
            }
        }
        shaftHandles.bakedLabel("${car.cabins.size}", 14.0, Theme.GOLD, Theme.bodyBold).xy(side + size + 6, mid - 9)
    }

    /** The left button went down: a press on a shaft handle acts on the shaft instead of the tower. */
    private fun pressHandle(global: Point): Boolean {
        if (game.tool != null) return false
        val local = world.globalToLocal(global)
        val handle = handles.firstOrNull { it.contains(local) } ?: return false
        val (_, car) = selectedShaft() ?: return false
        handlePressed = true
        when (handle.kind) {
            HandleKind.UP, HandleKind.DOWN -> {
                arrowDrag = sim.tower.wayAt(if (handle.kind == HandleKind.UP) car.top else car.bottom, car.x)
            }
            HandleKind.ADD_CABIN -> {
                val result = sim.addCabin(car)
                game.say(if (result.ok) tr("Neue Kabine, ", "New cabin, ") + formatMoney(Elevators.CABIN_COST) else result.reason)
                Sfx.play(if (result.ok) Sfx.BUILD else Sfx.ERROR)
            }
            HandleKind.REMOVE_CABIN -> if (sim.removeCabin(car)) Sfx.play(Sfx.DEMOLISH)
        }
        return true
    }

    /** What letting go of a dragged shaft arrow at [h] would do: modules to remove, or a plan to build. */
    private fun arrowPlan(end: Room, h: Hover): Pair<List<Room>, BuildPlan?> {
        val removed = sim.planRetract(end, h.floor)
        if (removed.isNotEmpty()) return removed to null
        if (h.floor == end.floor) return emptyList<Room>() to null
        return emptyList<Room>() to sim.planColumn(end.type, end.x, end.floor, h.floor)
    }

    private fun updateGhost() {
        val h = hover
        val tool = game.tool
        ghostInfo = null
        ghost.visible = false
        val end = arrowDrag
        if (h != null && end != null) {
            val (removed, plan) = arrowPlan(end, h)
            when {
                removed.isNotEmpty() -> {
                    showGhost(removed.map { Ghost(it.floor, it.x, it.width) }, Theme.ALARM, 0.25)
                    ghostInfo = removeText(removed.size, removed.sumOf { sim.refundFor(it) }) to true
                }
                plan != null -> {
                    showPlanGhost(plan, plan.pieces)
                    ghostInfo = if (plan.check.ok) "${plan.type.name} · +${floors(plan.pieces.size)} · ${formatMoney(plan.cost)} · " + tr("Loslassen zum Bauen", "Release to build") + blockedText(plan) to true else plan.check.reason to false
                }
                else -> ghostInfo = tr("Nach oben oder unten ziehen zum Verlängern oder Kürzen", "Drag up or down to extend or shorten") to true
            }
            return
        }
        if (h == null || tool == null) return
        when (tool) {
            is Tool.Build -> when {
                grabbedEnd != null -> {
                    val modules = sim.planRetract(grabbedEnd!!, h.floor)
                    val end = grabbedEnd!!
                    if (modules.isEmpty()) {
                        showGhost(listOf(Ghost(end.floor, end.x, end.width)), Theme.SELECT, 0.1)
                        ghostInfo = tr("Ende gegriffen · ziehen zum Verlängern oder Kürzen", "End grabbed · drag to extend or shorten") to true
                    } else {
                        showGhost(modules.map { Ghost(it.floor, it.x, it.width) }, Theme.ALARM, 0.25)
                        val refund = modules.sumOf { sim.refundFor(it) }
                        ghostInfo = removeText(modules.size, refund) to true
                    }
                }
                tool.type.stretchable || tool.type.fillsGap || tool.type.dragRow || tool.type.role.isWay -> {
                    val plan = planFor(tool.type, h)
                    val pieces = plan.pieces.ifEmpty { listOf(BuildPlan.Piece(h.floor, BuildRules.snapX(h.segment, tool.type.width, sim.lotWidth), tool.type.width)) }
                    showPlanGhost(plan, pieces)
                    ghostInfo = if (plan.check.ok) planText(plan) + blockedText(plan) to true else plan.check.reason to false
                }
                else -> {
                    val x = BuildRules.snapX(h.segment, tool.type.width, sim.lotWidth)
                    val check = sim.checkPlace(tool.type, h.floor, x)
                    showGhost(listOf(Ghost(h.floor, x, tool.type.width)), if (check.ok) Theme.SELECT else Theme.ALARM, 0.2)
                    ghostInfo = if (check.ok) {
                        "${tool.type.name} · ${formatMoney(sim.priceAt(tool.type, h.floor, x))} · " + tr("Klicken zum Bauen", "Click to build") to true
                    } else {
                        check.reason to false
                    }
                }
            }
            Tool.Demolish -> {
                val room = sim.tower.topAt(h.floor, floor(h.segment).toInt()) ?: return
                val blocked = sim.checkDemolish(room)
                if (!blocked.ok) {
                    showGhost(listOf(Ghost(room.floor, room.x, room.width)), Theme.ALARM, 0.1)
                    ghostInfo = blocked.reason to false
                } else {
                    showGhost(listOf(Ghost(room.floor, room.x, room.width)), Theme.ALARM, 0.25)
                    ghostInfo = tr("${room.type.name} abreißen · ${formatMoney(sim.refundFor(room))} zurück", "Tear down ${room.type.name} · ${formatMoney(sim.refundFor(room))} back") to true
                }
            }
        }
    }

    /** One box of the build preview; [color] overrides the preview's colour, e.g. for the floors left out. */
    private data class Ghost(val floor: Int, val x: Int, val width: Int, val color: RGBA? = null)

    private var drawnGhost: Pair<List<Ghost>, RGBA>? = null

    private fun showGhost(parts: List<Ghost>, color: RGBA, fill: Double) {
        ghost.visible = true
        if (drawnGhost == parts to color) return
        drawnGhost = parts to color
        ghost.removeChildren()
        for (part in parts) {
            val c = part.color ?: color
            val box = ghost.container { xy(Metrics.x(part.x), Metrics.floorTop(part.floor)) }
            box.solidRect(Metrics.x(part.width), Metrics.FLOOR, Theme.alpha(c, fill))
            frame(box.container(), Metrics.x(part.width), Metrics.FLOOR, c)
        }
    }

    /** The pieces of [plan] that would be built, and in red the ones money or the rules leave out. */
    private fun showPlanGhost(plan: BuildPlan, pieces: List<BuildPlan.Piece>) {
        val parts = pieces.map { Ghost(it.floor, it.x, it.width) } + plan.blocked.map { Ghost(it.floor, it.x, it.width, Theme.ALARM) }
        showGhost(parts, if (plan.check.ok) Theme.SELECT else Theme.ALARM, 0.2)
    }

    /** Why the red part of the preview stays unbuilt, or nothing when all of it gets built. */
    private fun blockedText(plan: BuildPlan): String =
        if (plan.blocked.isEmpty()) "" else " · " + tr("${plan.blocked.size} nicht: ${plan.blockedReason}", "${plan.blocked.size} left out: ${plan.blockedReason}")

    /**
     * What the build tool would place for the current mouse position. Lobbies stretch along
     * the ground floor and stairs and elevators along a column, from where the button went down.
     */
    private fun planFor(type: RoomType, h: Hover): BuildPlan {
        if (type.fillsGap) return sim.planGap(h.floor, floor(h.segment).toInt())
        val anchor = pressHover ?: h
        if (type.dragRow) {
            val from = floor(anchor.segment).toInt()
            val to = floor(h.segment).toInt()
            if (pressHover != null && from != to) return sim.planRow(type, anchor.floor, from, to)
            val x = BuildRules.snapX(h.segment, type.width, sim.lotWidth)
            return sim.planRow(type, anchor.floor, x, x + type.width - 1)
        }
        return if (type.stretchable) {
            if (!Tower.isLobbyFloor(anchor.floor)) {
                return BuildPlan(type, emptyList(), 0, PlaceCheck.no(tr("Lobby nur im Erdgeschoss und alle ${Tower.SKY_LOBBY_EVERY} Etagen", "Lobbies only on the ground floor and every ${Tower.SKY_LOBBY_EVERY} floors")))
            }
            val from = floor(anchor.segment).toInt()
            val to = floor(h.segment).toInt()
            if (pressHover == null || from == to) {
                val x = BuildRules.snapX(h.segment, type.width, sim.lotWidth)
                sim.planLobby(x, x + type.width - 1, anchor.floor)
            } else {
                sim.planLobby(from, to, anchor.floor)
            }
        } else {
            val x = BuildRules.snapX(anchor.segment, type.width, sim.lotWidth)
            sim.planColumn(type, x, anchor.floor, h.floor)
        }
    }

    private fun planText(plan: BuildPlan): String {
        val size = if (plan.type.perSegment) {
            tr("${plan.pieces.sumOf { it.width }} Felder", "${plan.pieces.sumOf { it.width }} tiles")
        } else if (plan.type.dragRow) {
            "${plan.pieces.size}×"
        } else {
            floors(plan.pieces.size)
        }
        val hint = when {
            plan.type.fillsGap -> tr("Klicken zum Füllen", "Click to fill")
            pressHover == null -> tr("Ziehen zum Bauen", "Drag to build")
            else -> tr("Loslassen zum Bauen", "Release to build")
        }
        return "${plan.type.name} · $size · ${formatMoney(plan.cost)} · $hint"
    }

    private fun frame(target: Container, w: Double, h: Double, color: RGBA, t: Double = 2.0) {
        target.removeChildren()
        target.solidRect(w, t, color)
        target.solidRect(w, t, color).y = h - t
        target.solidRect(t, h, color)
        target.solidRect(t, h, color).x = w - t
    }

    // ---------------------------------------------------------------- camera and input

    private fun setupInput() {
        hit.onMove { updateHover() }
        world.onMove { updateHover() }
        // on the whole view, not only the empty sky: the rooms are in front of the hit area
        onScroll { e ->
            val at = screen(e.currentPosGlobal)
            if (!isOverUi(at)) zoomAt(at, if (e.scrollDeltaYPixels > 0) 1 / 1.12 else 1.12)
        }
        for (target in listOf<View>(hit, world)) {
            target.onDown { e ->
                if (isOverUi(screen(e.currentPosGlobal))) return@onDown
                dragStart = screen(e.currentPosGlobal)
                dragOrigin = Point(world.x, world.y)
                dragging = false
                dragButton = e.button
                handlePressed = false
                if (e.button == MouseButton.LEFT && !pressHandle(e.currentPosGlobal)) pressBuildTool()
            }
        }
        onMove { e ->
            val start = dragStart ?: return@onMove
            val delta = screen(e.currentPosGlobal) - start
            val panButton = dragButton != MouseButton.LEFT || (game.tool == null && !handlePressed)
            if (!dragging && panButton && (abs(delta.x) > 4 || abs(delta.y) > 4)) dragging = true
            if (dragging) {
                world.x = dragOrigin.x + delta.x
                world.y = dragOrigin.y + delta.y
                clampCamera()
            }
            updateHover()
        }
        onUpAnywhere { e ->
            if (dragStart == null) return@onUpAnywhere
            val wasDrag = dragging
            dragStart = null
            dragging = false
            val end = arrowDrag
            if (end != null) {
                updateHover()
                hover?.let { h -> releaseArrow(end, h) }
            } else if (!wasDrag && !handlePressed && e.button == MouseButton.LEFT) {
                clicked()
            }
            arrowDrag = null
            handlePressed = false
            if (!wasDrag && e.button == MouseButton.RIGHT) game.cancel()
            pressHover = null
            grabbedEnd = null
        }
        keys {
            downFrame(Key.LEFT) { pan(14.0, 0.0) }
            downFrame(Key.A) { pan(14.0, 0.0) }
            downFrame(Key.RIGHT) { pan(-14.0, 0.0) }
            downFrame(Key.D) { pan(-14.0, 0.0) }
            downFrame(Key.UP) { pan(0.0, 14.0) }
            downFrame(Key.W) { pan(0.0, 14.0) }
            downFrame(Key.DOWN) { pan(0.0, -14.0) }
            downFrame(Key.S) { pan(0.0, -14.0) }
            down(Key.PLUS) { zoomAt(Point(screenWidth / 2, screenHeight / 2), 1.12) }
            down(Key.KP_ADD) { zoomAt(Point(screenWidth / 2, screenHeight / 2), 1.12) }
            down(Key.MINUS) { zoomAt(Point(screenWidth / 2, screenHeight / 2), 1 / 1.12) }
            down(Key.KP_SUBTRACT) { zoomAt(Point(screenWidth / 2, screenHeight / 2), 1 / 1.12) }
        }
    }

    private var dragButton: MouseButton? = null

    private fun pan(dx: Double, dy: Double) {
        world.x += dx
        world.y += dy
        clampCamera()
    }

    /** A window point in screen layout units (what [world]'s position and the HUD use). */
    private fun screen(global: Point): Point = globalToLocal(global)

    /** Zooms around [screenPoint] (screen layout units), keeping the spot under it in place. */
    private fun zoomAt(screenPoint: Point, factor: Double) {
        val newZoom = (zoom * factor).coerceIn(0.35, 2.0)
        val localX = (screenPoint.x - world.x) / zoom
        val localY = (screenPoint.y - world.y) / zoom
        zoom = newZoom
        world.scale = zoom
        world.x = screenPoint.x - localX * zoom
        world.y = screenPoint.y - localY * zoom
        clampCamera()
    }

    private fun clampCamera() {
        val lot = Metrics.x(sim.tower.width) * zoom
        world.x = world.x.coerceIn(-lot + 200, screenWidth - 200)
        world.y = world.y.coerceIn(screenHeight * 0.4, 110 * Metrics.FLOOR * zoom)
    }

    /** The window changed size: keep the middle of the view in the middle and the ground at the same distance from the bottom. */
    fun resize(width: Double, height: Double) {
        world.x += (width - screenWidth) / 2
        world.y += height - screenHeight
        screenWidth = width
        screenHeight = height
        hit.size(width, height)
        clampCamera()
    }

    /**
     * The title screen camera: the built part of the tower fills [width] around [centerX]
     * and the view drifts from the lobby up to the roof and back down every [period] seconds.
     */
    fun showcase(seconds: Double, centerX: Double, width: Double, period: Double) {
        val rooms = sim.tower.allRooms
        if (rooms.isEmpty()) return
        val left = rooms.minOf { it.x }
        val right = rooms.maxOf { it.right }
        val top = rooms.maxOf { it.floor }
        zoom = (width / Metrics.x(right - left)).coerceIn(0.6, 1.1)
        world.scale = zoom
        world.x = centerX - Metrics.x((left + right) / 2.0) * zoom
        // the ground a little above the bottom edge, or the top floor a little below the top edge
        val atGround = screenHeight - 110.0
        val atRoof = 90.0 - Metrics.floorTop(top) * zoom
        val phase = (1 - cos(2 * PI * seconds / period)) / 2
        world.y = if (atRoof <= atGround) atGround else atGround + (atRoof - atGround) * phase
    }

    /** The trailer camera ([Film]): field [x] and [floor] in the middle of the screen at [zoomLevel], without the usual limits. */
    fun filmCamera(x: Double, floor: Double, zoomLevel: Double) {
        zoom = zoomLevel
        world.scale = zoom
        world.x = screenWidth / 2 - Metrics.x(x) * zoom
        world.y = screenHeight / 2 + (floor + 0.5) * Metrics.FLOOR * zoom
    }

    /** The field and floor in the middle of the screen. */
    fun filmCenter(): Pair<Double, Double> =
        (screenWidth / 2 - world.x) / zoom / Metrics.SEG to ((world.y - screenHeight / 2) / zoom / Metrics.FLOOR - 0.5)

    /** Where [width] fields from field [x] on [floor] are on the screen right now (layout units), for the tutorial's highlights. */
    fun screenRect(floor: Int, x: Double, width: Double, floors: Int = 1): korlibs.math.geom.Rectangle =
        korlibs.math.geom.Rectangle(
            world.x + Metrics.x(x) * zoom,
            world.y + Metrics.floorTop(floor + floors - 1) * zoom,
            Metrics.x(width) * zoom,
            Metrics.FLOOR * floors * zoom,
        )

    /** Moves the camera so that [loc] is in the middle of the screen. */
    fun lookAt(loc: Loc) {
        world.x = screenWidth / 2 - Metrics.x(loc.x) * zoom
        world.y = screenHeight / 2 - (Metrics.floorBottom(loc.floor) - Metrics.FLOOR / 2) * zoom
        clampCamera()
    }

    private fun updateHover() {
        val stage = stage ?: return
        val global = stage.views.globalMousePos
        val local = world.globalToLocal(global)
        val floorIndex = floor(-local.y / Metrics.FLOOR).toInt()
        hover = Hover(floorIndex, (local.x / Metrics.SEG).toFloat(), screen(global))
    }

    /**
     * The left button went down with a build tool: remember the anchor of the drag, and
     * whether the player grabbed the end of a shaft or staircase (to shorten it).
     */
    private fun pressBuildTool() {
        updateHover()
        val tool = game.tool as? Tool.Build ?: return
        val h = hover ?: return
        pressHover = h
        if (tool.type.role.isWay) {
            val module = sim.tower.wayAt(h.floor, floor(h.segment).toInt())?.takeIf { it.type == tool.type }
            val isEnd = module != null && listOf(module.floor + 1, module.floor - 1).any { f ->
                sim.tower.wayAt(f, module.x)?.let { it.type == module.type && it.x == module.x } != true
            }
            grabbedEnd = if (isEnd) module else null
        }
    }

    private fun clicked() {
        updateHover()
        val h = hover ?: return
        when (val tool = game.tool) {
            is Tool.Build -> when {
                grabbedEnd != null -> {
                    val modules = sim.planRetract(grabbedEnd!!, h.floor)
                    if (modules.isNotEmpty()) {
                        val refund = sim.undoableDemolish(modules)
                        Sfx.play(Sfx.DEMOLISH)
                        game.say(shortenedText(tool.type.name.toString(), modules.size, refund) + undoHint())
                    } else {
                        val plan = planFor(tool.type, h)
                        if (plan.pieces.isNotEmpty()) build(plan)
                    }
                }
                tool.type.stretchable || tool.type.fillsGap || tool.type.dragRow || tool.type.role.isWay -> build(planFor(tool.type, h))
                else -> {
                    val x = BuildRules.snapX(h.segment, tool.type.width, sim.lotWidth)
                    val result = sim.undoableBuild { sim.build(tool.type, h.floor, x) }
                    feedback(result.ok, result.reason)
                }
            }
            Tool.Demolish -> {
                val room = sim.tower.topAt(h.floor, floor(h.segment).toInt())
                val blocked = room?.let { sim.checkDemolish(it) }
                if (room != null && blocked != null && !blocked.ok) {
                    game.say(blocked.reason)
                    Sfx.play(Sfx.ERROR)
                } else if (room != null && room.tenant != null && Options.current.confirmDemolish) {
                    // tenants can't be put back, so ask first
                    game.confirm = demolishQuestion(room)
                } else if (room != null) {
                    tearDown(room)
                }
            }
            null -> select(h)
        }
    }

    private fun releaseArrow(end: Room, h: Hover) {
        val (removed, plan) = arrowPlan(end, h)
        when {
            removed.isNotEmpty() -> {
                val refund = sim.undoableDemolish(removed)
                Sfx.play(Sfx.DEMOLISH)
                game.say(shortenedText(end.type.name.toString(), removed.size, refund) + undoHint())
            }
            plan != null -> build(plan)
        }
        // keep the shaft selected: pick a module that still stands
        if (sim.tower.room(end.id) == null) {
            val car = sim.elevators.cars.values.firstOrNull { it.x == end.x && it.express == end.type.express }
            game.selection = car?.let { sim.tower.wayAt(it.top, it.x) }?.let { Selection.RoomSel(it.id) }
        }
    }

    private fun build(plan: BuildPlan) {
        val result = sim.undoableBuild { sim.build(plan) }
        feedback(result.ok, result.reason)
    }

    private fun tearDown(room: Room) {
        if (sim.tower.room(room.id) == null) return
        val refund = sim.undoableDemolish(listOf(room))
        Sfx.play(Sfx.DEMOLISH)
        game.say(tr("${room.type.name} abgerissen, ${formatMoney(refund)} zurück", "${room.type.name} torn down, ${formatMoney(refund)} back") + undoHint())
    }

    /** " · Strg+Z holt es zurück" when the step just done can be taken back. */
    private fun undoHint(): String = if (sim.undoStep != null) tr(" · Strg+Z holt es zurück", " · Ctrl+Z brings it back") else ""

    /** What tearing down a rented [room] means, before the player says yes. */
    fun demolishQuestion(room: Room): Confirm {
        val tenant = room.tenant!!
        val owners = if (room.salePaid > 0) tr(" Den Besitzern zahlst du ihren Kaufpreis von ${formatMoney(room.salePaid)} zurück.", " You pay the owners back their price of ${formatMoney(room.salePaid)}.") else ""
        return Confirm(
            tr("${tenant.name} abreißen?", "Tear down ${tenant.name}?"),
            "${room.type.name} · ${floorName(room.floor)}. " +
                tr("Die Mieter ziehen aus, und das lässt sich nicht rückgängig machen.", "The tenants move out, and that can't be undone.") + " " +
                (if (sim.refundFor(room) > 0) tr("Du bekommst ${formatMoney(sim.refundFor(room))} zurück.", "You get ${formatMoney(sim.refundFor(room))} back.")
                else tr("Du bekommst nichts zurück, die Wohnung ist verkauft.", "You get nothing back, the flat is sold.")) + owners,
            tr("Abreißen", "Tear down"),
        ) { tearDown(room) }
    }

    private fun feedback(ok: Boolean, reason: String) {
        if (ok) {
            Sfx.play(Sfx.BUILD)
        } else {
            game.say(reason)
            Sfx.play(Sfx.ERROR)
        }
    }

    /** Every tenant sounds different when clicked; ways ding, empty rooms sound hollow. */
    private fun roomSound(room: Room): String {
        val tenant = room.tenant?.id
        return when {
            tenant != null && Sfx.has(tenant) -> tenant
            room.type.role.isWay || room.type.role == RoomRole.LOBBY -> Sfx.DING
            else -> Sfx.EMPTY
        }
    }

    private fun select(h: Hover) {
        val local = world.globalToLocal(localToGlobal(h.screen))
        // people first: they stand in front of the rooms
        var best: Entity? = null
        var bestDistance = Double.MAX_VALUE
        sim.world.family { all(Person, Position) }.forEach { entity ->
            val view = personViews[entity.id] ?: return@forEach
            if (!view.visible) return@forEach
            val dx = abs(local.x - view.x)
            val dy = view.y - local.y
            if (dx < 16 && dy in 0.0..Metrics.PERSON && dx < bestDistance) {
                best = entity
                bestDistance = dx
            }
        }
        val room = sim.tower.topAt(h.floor, floor(h.segment).toInt())
        game.selection = when {
            best != null -> Selection.PersonSel(best!!)
            room != null -> Selection.RoomSel(room.id)
            else -> null
        }
        when {
            best != null -> Sfx.play(Sfx.CLICK)
            room != null -> Sfx.play(roomSound(room))
        }
    }
}

/** Where somebody stands in an elevator line, and since how many game minutes. */
private class QueueSpot(val x: Float, val facingLeft: Boolean, val waited: Double)

/** No tint while they are patient, then redder and redder until [FULL_RED_MINUTES]. */
private fun waitTint(minutes: Double): RGBA {
    val t = ((minutes - Simulation.PATIENCE_MINUTES) / (FULL_RED_MINUTES - Simulation.PATIENCE_MINUTES)).coerceIn(0.0, 1.0)
    val other = (255 - t * 185).toInt()
    return RGBA(255, other, other)
}

private const val FULL_RED_MINUTES = 15.0

/** People in an elevator line stand this many segments apart; this many on the near side, the rest on the far side. */
private const val QUEUE_GAP = 0.65f
private const val QUEUE_SIDE = 8

/** Daylight over the day: 1 at noon, 0 at night, with dawn and dusk in between. */
object DayLight {
    fun light(minuteOfDay: Int): Double {
        if (!Options.current.dayNight) return 1.0
        val h = minuteOfDay / 60.0
        return when {
            h < 5 || h >= 21.5 -> 0.0
            h < 7 -> (h - 5) / 2
            h < 19 -> 1.0
            else -> 1 - (h - 19) / 2.5
        }
    }

    fun isDark(minuteOfDay: Int): Boolean = light(minuteOfDay) < 0.35

    private val day = RGBA(70, 104, 160)
    private val dusk = RGBA(150, 92, 130)
    private val night = RGBA(16, 20, 44)

    fun skyColor(light: Double): RGBA = when {
        light >= 1 -> day
        light >= 0.5 -> RGBA.interpolate(dusk, day, ((light - 0.5) * 2).toRatio())
        else -> RGBA.interpolate(night, dusk, (light * 2).toRatio())
    }
}

/** Snapping of the build ghost: the room is centred on the mouse and kept on the lot. */
object BuildRules {
    fun snapX(segment: Float, width: Int, lotWidth: Int): Int =
        floor(segment - width / 2f + 0.5f).toInt().coerceIn(0, max(0, lotWidth - width)).let { min(it, lotWidth - width) }
}
