package crazytower.game

import crazytower.core.TestTower
import crazytower.core.tr
import crazytower.game.ui.Panel
import crazytower.game.ui.label
import korlibs.io.async.launchImmediately
import korlibs.korge.input.onClick
import korlibs.korge.scene.Scene
import korlibs.korge.view.*
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext

/**
 * The performance test from the options: a ready-made test tower. It is built behind a
 * loading screen, away from the frame loop, and starts paused, so the first seconds do not
 * stutter while the tower fills up; Space lets it run.
 */
object PerformanceTest {
    private var loading = false

    /** Builds the tower for [stage] and opens it; [beforeStart] runs first (the real game saves there). */
    fun start(scene: Scene, assets: Assets, stage: Int, beforeStart: () -> Unit = {}) {
        if (loading) return
        loading = true
        beforeStart()
        val overlay = loadingScreen(scene.sceneView, stage)
        scene.launchImmediately {
            try {
                val sim = withContext(Dispatchers.Default) { TestTower.create(stage, seed = System.currentTimeMillis()) }
                scene.sceneContainer.changeTo { GameScene(assets, sim, test = true, startPaused = true) }
            } finally {
                overlay.removeFromParent()
                loading = false
            }
        }
    }

    /** Darkens the screen, swallows clicks and says what is happening. */
    private fun loadingScreen(root: Container, stage: Int): Container {
        // in layout units like the rest of the interface, scaled to the window
        val window = root.stage?.views?.gameWindow
        val (lw, lh) = Options.current.virtualSize(window?.width?.coerceAtLeast(1) ?: 1280, window?.height?.coerceAtLeast(1) ?: 800)
        val w = lw.toDouble()
        val h = lh.toDouble()
        return root.container {
            scale = (window?.height?.coerceAtLeast(1) ?: lh).toDouble() / h
            solidRect(w, h, Theme.alpha(Theme.NIGHT, 0.85)).onClick { }
            val name = if (stage == TestTower.MAXIMUM) "Max" else "$stage"
            val panel = Panel(420.0, 110.0).addTo(this)
            panel.xy((w - 420.0) / 2, (h - 110.0) / 2)
            label(tr("Performance-Test $name wird geladen …", "Loading performance test $name …"), 18.0, Theme.TEXT, Theme.bodyBold)
                .xy(panel.x + 22.0, panel.y + 24.0)
            label(tr("Das Spiel startet pausiert · Leertaste lässt es laufen", "The game starts paused · Space lets it run"), 13.0, Theme.TEXT_DIM)
                .xy(panel.x + 22.0, panel.y + 66.0)
        }
    }
}
