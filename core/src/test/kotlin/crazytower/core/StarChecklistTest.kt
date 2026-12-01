package crazytower.core

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** The checklist for the next star lists exactly what [Rating] asks for, and ticks what is met. */
class StarChecklistTest {
    @Test
    fun everyStepListsAllItsConditions() {
        val none = Rating.Facts(0, 0f, hasFood = false)
        for (step in Rating.steps) {
            val kinds = Rating.checklist(step.stars - 1, none).map { it.kind }.toSet()
            assertTrue(Rating.Kind.PEOPLE in kinds)
            assertEquals(step.satisfaction > 0f, Rating.Kind.MOOD in kinds, "mood for star ${step.stars}")
            assertEquals(step.needsFood, Rating.Kind.FOOD in kinds, "food for star ${step.stars}")
            assertEquals(step.needsSecurity, Rating.Kind.SECURITY in kinds, "security for star ${step.stars}")
            assertEquals(step.needsVip, Rating.Kind.VIP in kinds, "VIP for star ${step.stars}")
        }
        assertTrue(Rating.checklist(5, none).isEmpty())
    }

    @Test
    fun allTickedMeansTheStarIsEarned() {
        val facts = Rating.Facts(1_200, 61f, hasFood = true)
        val list = Rating.checklist(2, facts)
        assertTrue(list.all { it.done })
        assertEquals(3, Rating.stars(facts))
        val short = Rating.checklist(2, facts.copy(population = 600, hasFood = false))
        assertFalse(short.first { it.kind == Rating.Kind.PEOPLE }.done)
        assertEquals(0.6, short.first { it.kind == Rating.Kind.PEOPLE }.progress, 1e-9)
        assertFalse(short.first { it.kind == Rating.Kind.FOOD }.done)
        assertTrue(short.first { it.kind == Rating.Kind.MOOD }.done)
    }

    @Test
    fun aSnackBarWithoutTenantSaysSo() {
        val facts = Rating.Facts(0, 0f, hasFood = false)
        val waiting = Rating.checklist(2, facts, foodBuilt = true).first { it.kind == Rating.Kind.FOOD }
        val missing = Rating.checklist(2, facts, foodBuilt = false).first { it.kind == Rating.Kind.FOOD }
        assertTrue(waiting.hint != missing.hint)
    }
}
