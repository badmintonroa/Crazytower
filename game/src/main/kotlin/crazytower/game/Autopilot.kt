package crazytower.game

import crazytower.core.Catalog
import crazytower.core.ActiveEvent
import crazytower.core.Events
import crazytower.core.Lasting
import crazytower.core.startEvent
import crazytower.core.eventsAt
import crazytower.core.whereOf
import crazytower.core.Category
import crazytower.core.GROUND_FLOOR
import crazytower.core.Loc
import crazytower.core.MoneyKind
import crazytower.core.RoomRole
import crazytower.core.Simulation
import crazytower.core.buyDecor
import crazytower.core.buyGate
import crazytower.core.toggleInsurance
import crazytower.core.upgradeRoom
import korlibs.image.format.PNG
import korlibs.image.format.writeTo
import korlibs.io.file.std.localVfs
import korlibs.korge.view.*
import kotlinx.coroutines.launch
import kotlin.system.exitProcess

/**
 * Development helper: with CRAZYTOWER_SCREENSHOT=<file.png> the game builds a demo tower,
 * lets it run for a while, saves a screenshot and quits (CRAZYTOWER_FINANCE=1 opens the finance window, CRAZYTOWER_OPTIONS=1 the options, CRAZYTOWER_CELEBRATE=star or stage the celebration, CRAZYTOWER_EVENT=<id> starts an event, CRAZYTOWER_SPEND=1 buys extras, CRAZYTOWER_EXTRAS=1 and CRAZYTOWER_MISSION=1 open those windows, CRAZYTOWER_HOVER=x,y shows the tip there). Used to check the rendering
 * on machines without a screen.
 */
object Autopilot {
    /** True when the game runs for a screenshot or a trailer clip; then it must not touch the player's files. */
    val active: Boolean get() = System.getenv("CRAZYTOWER_SCREENSHOT") != null || Film.active

    fun attachIfRequested(root: SContainer, sim: Simulation, game: GameController, tower: TowerView, hud: Hud) {
        val target = System.getenv("CRAZYTOWER_SCREENSHOT") ?: return
        val minutes = System.getenv("CRAZYTOWER_MINUTES")?.toDoubleOrNull() ?: 90.0
        // CRAZYTOWER_TUTORIAL=<step> shows that tutorial step; the early steps get the tower a player would have by then
        val tutorialStep = System.getenv("CRAZYTOWER_TUTORIAL")?.toIntOrNull()
        if (sim.tower.allRooms.isEmpty()) {
            if (tutorialStep != null && tutorialStep < 8) tutorialTower(sim, tutorialStep) else DemoTower.build(sim)
        }
        sim.step(minutes)
        // CRAZYTOWER_SELECT=<role> selects a room of that role instead, e.g. ELEVATOR for the shaft handles
        val role = System.getenv("CRAZYTOWER_SELECT")?.let { name -> RoomRole.entries.firstOrNull { it.name == name } }
        game.selection = sim.tower.allRooms.firstOrNull { role == null || it.type.role == role }?.let { Selection.RoomSel(it.id) }
        tower.lookAt(Loc(2, sim.lotWidth / 2f))
        if (tutorialStep != null) {
            if (tutorialStep != 7) game.selection = null
            tower.lookAt(Loc(2, 27f))
        }
        // CRAZYTOWER_EVENT=<id> starts that event (if it fits the tower) and selects where it happens
        System.getenv("CRAZYTOWER_EVENT")?.let { id ->
            val started = Events.all.firstOrNull { it.id == id }?.apply?.invoke(sim) == true
            // events that need no place in the tower start anyway, e.g. the moon without a UFO pad
            if (!started && Lasting.exists(id)) {
                val now = sim.clock.totalMinutes
                sim.startEvent(ActiveEvent(id, now, now + 120), Lasting.kind(id).title.toString())
            }
            sim.activeEvents.firstOrNull()?.let { event ->
                sim.tower.allRooms.firstOrNull { sim.eventsAt(it).isNotEmpty() }?.let { game.selection = Selection.RoomSel(it.id) }
                sim.whereOf(event)?.let { tower.lookAt(Loc(maxOf(2, it.floor - 1), it.x)) }
            }
        }
        // CRAZYTOWER_SPEND=1 buys a few extras for a rich tower (with CRAZYTOWER_TEST=4 or 5)
        if (System.getenv("CRAZYTOWER_SPEND") != null && sim.stage >= crazytower.core.SINK_STAGE) {
            sim.book(100_000_000, MoneyKind.LUCK, crazytower.core.tr("Demo-Zuschuss", "Demo grant"))
            sim.tower.allRooms.filter { it.type.role == RoomRole.OFFICE && it.floor <= 3 }.take(4).forEach { repeat(2) { _ -> sim.upgradeRoom(it) } }
            crazytower.core.Decor.all.forEach { sim.buyDecor(it) }
            sim.buyGate()
            sim.toggleInsurance("pigeons")
        }
        if (System.getenv("CRAZYTOWER_EXTRAS") != null) game.extrasOpen = true
        if (System.getenv("CRAZYTOWER_MISSION") != null) game.missionOpen = true
        if (System.getenv("CRAZYTOWER_FINANCE") != null) game.financeOpen = true
        if (System.getenv("CRAZYTOWER_OPTIONS") != null) game.optionsOpen = true
        System.getenv("CRAZYTOWER_CATEGORY")?.let { name -> Category.entries.firstOrNull { it.name == name }?.let { game.openCategory(it) } }
        // CRAZYTOWER_BUILD=<room id> chooses that room as if clicked in the open list (folded build menu)
        System.getenv("CRAZYTOWER_BUILD")?.let { id -> crazytower.core.Catalog.roomTypes.firstOrNull { it.id == id }?.let { game.tool = Tool.Build(it) } }
        System.getenv("CRAZYTOWER_CELEBRATE")?.let { hud.celebrate(stage = it == "stage") }
        // CRAZYTOWER_HOVER=x,y pretends the mouse rests there (window pixels), to show a tip; CRAZYTOWER_HELP=1 opens the key overview
        System.getenv("CRAZYTOWER_HOVER")?.split(",")?.mapNotNull { it.trim().toDoubleOrNull() }?.takeIf { it.size == 2 }?.let {
            crazytower.game.ui.Tips.fakeMouse = korlibs.math.geom.Point(it[0], it[1])
        }
        if (System.getenv("CRAZYTOWER_HELP") != null) game.helpOpen = true
        // CRAZYTOWER_PAUSE=1 opens the pause menu, CRAZYTOWER_CONFIRM=1 asks about tearing down the first rented room
        if (System.getenv("CRAZYTOWER_PAUSE") != null) game.pauseMenuOpen = true
        if (System.getenv("CRAZYTOWER_CONFIRM") != null) {
            sim.tower.allRooms.firstOrNull { it.tenant != null && it.salePaid > 0 }?.let { game.confirm = tower.demolishQuestion(it) }
        }
        screenshotAfter(root, target, 20)
    }

    /** What a new player has built before tutorial step [step]: a lobby from step 3, a flat from 4, stairs from 5. */
    private fun tutorialTower(sim: Simulation, step: Int) {
        if (step >= 3) sim.build(sim.planLobby(20, 33))
        if (step >= 4) sim.build(crazytower.core.Catalog.HOME, 1, 22)
        if (step >= 5) sim.build(crazytower.core.Catalog.STAIRS, 0, 24)
        if (step >= 8) sim.build(crazytower.core.Catalog.HOME, 1, 28)
    }

    /** Saves a screenshot of [root]'s stage to [target] after [frames] frames and quits. */
    fun screenshotAfter(root: SContainer, target: String, frames: Int) {
        var count = 0
        root.addUpdater {
            count++
            if (count == frames) {
                root.launchScreenshot(target)
            }
        }
    }

    private fun SContainer.launchScreenshot(target: String) {
        val stage = stage ?: return
        kotlinx.coroutines.CoroutineScope(stage.views.coroutineContext).launch {
            val bmp = stage.renderToBitmap(stage.views, includeBackground = true)
            bmp.writeTo(localVfs(target), PNG)
            exitProcess(0)
        }
    }
}

/** A small prebuilt tower for demos and screenshots: a long lobby, a few floors, stairs and an elevator through the rooms. */
object DemoTower {
    fun build(sim: Simulation) {
        sim.book(1_000_000, MoneyKind.LUCK, crazytower.core.tr("Demo-Zuschuss", "Demo grant"))
        // offices and the snack bar come with the first star
        sim.bestStars = maxOf(sim.bestStars, 1)
        val mid = sim.lotWidth / 2 - 12
        sim.build(sim.planLobby(mid, mid + 23))
        val plan = listOf(
            listOf(Catalog.OFFICE, Catalog.OFFICE, Catalog.FOOD),
            listOf(Catalog.OFFICE, Catalog.HOME, Catalog.OFFICE),
            listOf(Catalog.HOME, Catalog.HOME, Catalog.CORRIDOR),
        )
        for ((i, row) in plan.withIndex()) {
            val floor = i + 1
            row.forEachIndexed { j, type -> sim.build(type, floor, mid + j * 6) }
            sim.build(Catalog.CORRIDOR, floor, mid + 18)
        }
        sim.build(sim.planColumn(Catalog.ELEVATOR, mid + 10, GROUND_FLOOR, plan.size))
        // a second cabin, as if the tower had two stars already
        val stars = sim.stars
        sim.stars = 2
        sim.elevators.cars.values.firstOrNull()?.let { sim.addCabin(it) }
        sim.stars = stars
        sim.build(sim.planColumn(Catalog.STAIRS, mid + 20, GROUND_FLOOR, plan.size))
    }
}
