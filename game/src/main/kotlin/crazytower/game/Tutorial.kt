package crazytower.game

import crazytower.core.Catalog
import crazytower.core.Category
import crazytower.core.GROUND_FLOOR
import crazytower.core.RoomRole
import crazytower.core.RoomType
import crazytower.core.Simulation
import crazytower.core.tr

/** A place on the screen the tutorial points at; the HUD knows where each one is. */
sealed interface Highlight {
    /** A button of the build bar on the left. */
    data class CategoryButton(val category: Category) : Highlight

    /** An entry in the open build list. */
    data class BuildCard(val type: RoomType) : Highlight

    /** A box of the top bar, the ticker or the inspector. */
    data class Spot(val spot: HudSpot) : Highlight

    /** A floor of the tower: where the lobby or the first flat belongs. */
    data class Floor(val floor: Int) : Highlight

    /** The first room with this role, e.g. the first flat to click on. */
    data class RoomOf(val role: RoomRole) : Highlight
}

enum class HudSpot { MONEY, PEOPLE, STARS, SPEED, TICKER }

/**
 * One step of the tutorial. A step with [done] waits until the player has really done it (built
 * the lobby, opened the finances); a step without it is read and closed with "Weiter".
 * [action] is the one thing to do right now, shown in gold under the text, and [highlights]
 * where on the screen that is. Both change while the player works through a build step:
 * first the category button, then the entry in the list, then the place in the tower.
 */
class TutorialStep(
    val title: () -> String,
    val body: () -> String,
    val done: ((Simulation, GameController) -> Boolean)? = null,
    val action: (Simulation, GameController) -> String? = { _, _ -> null },
    val highlights: (Simulation, GameController) -> List<Highlight> = { _, _ -> emptyList() },
)

/**
 * The tutorial for a new tower: what the step is, moving on when it is done, skipping it.
 * It lives in the [GameController], so a new HUD (window resized, language changed) keeps the step.
 */
class Tutorial(private val sim: Simulation, private val game: GameController, start: Int = 0, private val pinned: Boolean = false) {
    var index: Int = start
        private set

    val steps: List<TutorialStep> get() = TutorialSteps.all

    val step: TutorialStep? get() = steps.getOrNull(index)

    val active: Boolean get() = step != null

    /** Seconds since the last step was done, for the little "Geschafft!" on the card. */
    var sinceDone: Double = 99.0
        private set

    /** Moves on past every step the player has already done; called every frame. */
    fun update(dtSeconds: Double) {
        sinceDone += dtSeconds
        if (pinned) return
        while (true) {
            val current = step ?: return
            val done = current.done ?: return
            if (!done(sim, game)) return
            advance(cheer = true)
        }
    }

    /** "Weiter" on a step that only explains something. */
    fun next() {
        if (step?.done == null) advance(cheer = false)
    }

    /** Ends the tutorial now; it can be started again from the pause menu. */
    fun skip() {
        index = steps.size
        finish()
    }

    private fun advance(cheer: Boolean) {
        index++
        if (cheer) {
            sinceDone = 0.0
            Sfx.play(Sfx.DING)
        }
        if (!active) finish()
    }

    private fun finish() {
        if (!Options.current.tutorialDone) Options.update { it.copy(tutorialDone = true) }
    }
}

/** The steps, from the empty lot to the first star, an office and a snack bar. */
object TutorialSteps {
    private fun Simulation.has(role: RoomRole): Boolean = tower.allRooms.any { it.type.role == role }

    private fun Simulation.has(type: RoomType): Boolean = tower.allRooms.any { it.type == type }

    private fun key(category: Category) = "${Category.entries.indexOf(category) + 1}"

    /**
     * What to do for building [type], one click at a time: open its category, pick it in the
     * list, then place it in the tower ([place] says how, [floor] is where).
     */
    private fun buildAction(type: RoomType, place: () -> String): (Simulation, GameController) -> String? = { _, game ->
        val tool = game.tool
        when {
            tool is Tool.Build && tool.type == type -> place()
            game.category == type.category && tool == null ->
                tr("Wähle „${type.name}“ in der Liste.", "Pick “${type.name}” in the list.")
            else -> tr("Öffne „${type.category.label}“ links (Taste ${key(type.category)}).", "Open “${type.category.label}” on the left (key ${key(type.category)}).")
        }
    }

    private fun buildHighlights(type: RoomType, floor: Int?): (Simulation, GameController) -> List<Highlight> = { _, game ->
        val tool = game.tool
        when {
            tool is Tool.Build && tool.type == type -> listOfNotNull(floor?.let { Highlight.Floor(it) })
            game.category == type.category && tool == null -> listOf(Highlight.BuildCard(type))
            else -> listOf(Highlight.CategoryButton(type.category))
        }
    }

    val all: List<TutorialStep> = listOf(
        TutorialStep(
            title = { tr("Willkommen bei CrazyTower!", "Welcome to CrazyTower!") },
            body = {
                tr(
                    "Ich bin Bodo, dein Bauleiter. Du hast ein leeres Grundstück, ${crazytower.game.ui.formatMoney(Simulation.START_MONEY)} und keinerlei Erfahrung. Perfekt, so haben alle großen Türme angefangen.\n\nIch zeig dir die ersten Handgriffe. Was gerade zu tun ist, leuchtet gelb.",
                    "I'm Bodo, your site manager. You have an empty lot, ${crazytower.game.ui.formatMoney(Simulation.START_MONEY)} and no experience at all. Perfect, that's how every great tower started.\n\nI'll show you the first steps. Whatever needs doing right now glows yellow.",
                )
            },
        ),
        TutorialStep(
            title = { tr("Eine Lobby bauen", "Build a lobby") },
            body = {
                tr(
                    "Jeder Turm braucht einen Eingang, sonst klettern die Leute durchs Fenster. Die Lobby kommt ins Erdgeschoss und ist der Boden für alles darüber.",
                    "Every tower needs a way in, or people climb through the windows. The lobby goes on the ground floor and carries everything above it.",
                )
            },
            done = { sim, _ -> sim.has(RoomRole.LOBBY) },
            action = buildAction(Catalog.LOBBY) {
                tr("Zieh die Lobby im Erdgeschoss mit gedrückter Maustaste breit, etwa 12 Felder.", "Drag the lobby along the ground floor with the mouse held down, about 12 tiles.")
            },
            highlights = buildHighlights(Catalog.LOBBY, GROUND_FLOOR),
        ),
        TutorialStep(
            title = { tr("Die erste Wohnung", "The first flat") },
            body = {
                tr(
                    "Ein Turm ohne Bewohner ist nur ein sehr hohes Wartezimmer. Wohnungen gehören über die Lobby, denn alles braucht etwas, auf dem es steht. Schwebende Wohnungen gibt es erst nach der Mondmission. Vielleicht.",
                    "A tower without residents is just a very tall waiting room. Flats go above the lobby, because everything needs something to stand on. Floating flats only come after the moon mission. Maybe.",
                )
            },
            done = { sim, _ -> sim.has(Catalog.HOME) },
            action = buildAction(Catalog.HOME) {
                tr("Klick auf die 1. Etage direkt über der Lobby.", "Click on floor 1, right above the lobby.")
            },
            highlights = buildHighlights(Catalog.HOME, GROUND_FLOOR + 1),
        ),
        TutorialStep(
            title = { tr("Eine Treppe nach oben", "Stairs up") },
            body = {
                tr(
                    "Die Wohnung hängt jetzt in der Luft, zumindest für Leute ohne Leiter. Eine Treppe in der Lobby führt eine Etage nach oben. Für höhere Türme gibt es später Aufzüge, denn mehr als 5 Etagen läuft hier keiner.",
                    "The flat is hanging in the air now, at least for anyone without a ladder. Stairs in the lobby go up one floor. Taller towers get elevators later, because nobody here walks more than 5 floors.",
                )
            },
            done = { sim, _ -> sim.has(RoomRole.STAIRS) || sim.has(RoomRole.ELEVATOR) },
            action = buildAction(Catalog.STAIRS) {
                tr("Klick in die Lobby, am besten unter die Wohnung.", "Click into the lobby, ideally below the flat.")
            },
            highlights = buildHighlights(Catalog.STAIRS, GROUND_FLOOR),
        ),
        TutorialStep(
            title = { tr("Warten auf Mieter", "Waiting for tenants") },
            body = {
                tr(
                    "Jetzt kommen Leute, die eine Wohnung suchen. Das kann ein Weilchen dauern, Umzugskartons sind schwer. Mit den Tempo-Knöpfen oben läuft die Zeit schneller, die Leertaste hält sie an.\n\nZieht niemand ein? Klick auf die Wohnung, das Infofenster sagt, was fehlt.",
                    "Now people looking for a flat will come. That can take a while, moving boxes are heavy. The speed buttons at the top make time run faster, the space bar stops it.\n\nNobody moving in? Click the flat, the info window says what's missing.",
                )
            },
            done = { sim, _ -> sim.tower.allRooms.any { it.type.role == RoomRole.HOME && it.tenant != null } },
            action = { _, game ->
                if (game.speed <= 1) tr("Stell das Tempo auf 2× oder 4×.", "Set the speed to 2× or 4×.")
                else tr("Gleich zieht jemand ein …", "Somebody is about to move in …")
            },
            highlights = { _, _ -> listOf(Highlight.Spot(HudSpot.SPEED), Highlight.RoomOf(RoomRole.HOME)) },
        ),
        TutorialStep(
            title = { tr("Wer wohnt denn da?", "Who lives there?") },
            body = {
                tr(
                    "Jemand ist eingezogen! In CrazyTower weiß man nie, wer: Familien, Rentner, ein Gespenst mit Mietvertrag. Klick auf einen Raum, und das Infofenster rechts erzählt dir alles über ihn.",
                    "Somebody moved in! In CrazyTower you never know who: families, pensioners, a ghost with a lease. Click a room, and the info window on the right tells you all about it.",
                )
            },
            done = { _, game -> game.selection is Selection.RoomSel },
            action = { _, _ -> tr("Klick auf die Wohnung.", "Click the flat.") },
            highlights = { _, _ -> listOf(Highlight.RoomOf(RoomRole.HOME)) },
        ),
        TutorialStep(
            title = { tr("Geld, Geld, Geld", "Money, money, money") },
            body = {
                tr(
                    "Wohnungen werden einmal verkauft, danach zahlen die Bewohner jeden Tag Hausgeld. Büros und Imbisse zahlen Miete. Abgerechnet wird um Mitternacht. Unter dem Kontostand steht, wann das nächste Geld kommt.",
                    "Flats are sold once, after that the residents pay a service charge every day. Offices and snack bars pay rent. Everything is settled at midnight. Under the balance it says when the next money comes.",
                )
            },
            done = { _, game -> game.financeOpen },
            action = { _, _ -> tr("Klick auf dein Geld oben links (oder Taste F).", "Click your money at the top left (or key F).") },
            highlights = { _, _ -> listOf(Highlight.Spot(HudSpot.MONEY)) },
        ),
        TutorialStep(
            title = { tr("Der erste Stern", "The first star") },
            body = {
                tr(
                    "Sterne sind dein Fortschritt. Jeder Stern macht den Turm höher und schaltet neue Räume frei, mit noch verrückteren Mietern. Oben in der Mitte steht immer, was dem nächsten Stern noch fehlt.\n\nFür den ersten brauchst du 10 Bewohner. In eine Wohnung passen 3.",
                    "Stars are your progress. Every star lets the tower grow taller and unlocks new rooms, with even crazier tenants. The top middle always shows what the next star still needs.\n\nThe first one needs 10 residents. A flat holds 3.",
                )
            },
            done = { sim, _ -> sim.stars >= 1 },
            action = { sim, _ ->
                tr("Bau mehr Wohnungen. Bewohner: ${sim.population} von 10.", "Build more flats. Residents: ${sim.population} of 10.")
            },
            highlights = { _, _ -> listOf(Highlight.Spot(HudSpot.STARS), Highlight.CategoryButton(Category.HOMES)) },
        ),
        TutorialStep(
            title = { tr("Büros, und wer da so einzieht", "Offices, and who moves in") },
            body = {
                tr(
                    "Mit dem Stern gibt es Büros. Wer einzieht, entscheidet der Turm: vom Steuerbüro bis zur Vampir-Versicherung. Je mehr Sterne, desto mehr Möglichkeiten. Und wundere dich nicht, wenn aus einem Büro über Nacht eine Clownsagentur wird.\n\nDie Angestellten haben Schichten, auch spät und nachts. Hier ist rund um die Uhr was los.",
                    "The star brings offices. The tower decides who moves in: from the tax office to the vampire insurance. The more stars, the more options. And don't be surprised if an office turns into a clown agency overnight.\n\nThe staff work shifts, late and at night too. Something is going on around the clock here.",
                )
            },
            done = { sim, _ -> sim.has(Catalog.OFFICE) },
            action = buildAction(Catalog.OFFICE) {
                tr("Klick auf eine Etage über der Lobby. Die Leute müssen hinkommen: Treppe nicht vergessen!", "Click a floor above the lobby. People need to get there: don't forget the stairs!")
            },
            highlights = buildHighlights(Catalog.OFFICE, null),
        ),
        TutorialStep(
            title = { tr("Hunger!", "Hungry!") },
            body = {
                tr(
                    "Hungrige Leute sind grantige Leute. Wer im Imbiss gegessen hat, ist viel besser gelaunt, und ohne Imbiss gibt es keinen dritten Stern. Außerdem riecht es dann nicht mehr nach Kantine aus der Mikrowelle.",
                    "Hungry people are grumpy people. Whoever ate at a snack bar is in a much better mood, and without one there is no third star. Also, the tower stops smelling of microwaved canteen food.",
                )
            },
            done = { sim, _ -> sim.has(RoomRole.FOOD) },
            action = buildAction(Catalog.FOOD) {
                tr("Klick auf eine Etage über der Lobby, gut erreichbar.", "Click a floor above the lobby, easy to reach.")
            },
            highlights = buildHighlights(Catalog.FOOD, null),
        ),
        TutorialStep(
            title = { tr("Der Tower-Ticker", "The tower ticker") },
            body = {
                tr(
                    "Unten läuft der Ticker mit allem, was im Turm passiert. Und es passiert viel: Tauben besetzen das Dach, im Aufzug wird geheiratet, Clowns stürmen die Büros. Ein Klick auf die Laufschrift springt zum Ort des Geschehens.\n\nEin lila Blitz über einem Raum heißt: Da ist gerade was los. Klick drauf, oft gibt es eine Gegenmaßnahme.",
                    "At the bottom the ticker shows everything that happens in the tower. And a lot happens: pigeons occupy the roof, people get married in the elevator, clowns storm the offices. Clicking the scrolling text jumps to the scene.\n\nA purple lightning bolt above a room means something is going on there. Click it, there is often a countermeasure.",
                )
            },
            highlights = { _, _ -> listOf(Highlight.Spot(HudSpot.TICKER)) },
        ),
        TutorialStep(
            title = { tr("Jetzt bist du dran!", "Over to you!") },
            body = {
                tr(
                    "Das Wichtigste weißt du jetzt. Ziel: 5 Sterne und dann ab zum Mond. Ja, wirklich.\n\nBleibt die Maus auf einem Knopf, erklärt ein Hinweis, was er macht. F1 zeigt alle Tasten, Strg+Z nimmt den letzten Bau zurück. Diese Anleitung startest du jederzeit wieder im Pausenmenü (Esc).\n\nViel Spaß! Ich geh jetzt Kaffee holen.",
                    "Now you know the essentials. The goal: 5 stars and then off to the moon. Yes, really.\n\nRest the mouse on a button and a tip explains what it does. F1 shows all keys, Ctrl+Z takes back the last build. You can start this tutorial again any time from the pause menu (Esc).\n\nHave fun! I'm off to get coffee.",
                )
            },
        ),
    )
}
