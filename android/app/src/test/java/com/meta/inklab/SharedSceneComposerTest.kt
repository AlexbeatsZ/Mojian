package com.meta.inklab

import org.json.JSONArray
import org.json.JSONObject
import org.junit.Assert.assertEquals
import org.junit.Test

class SharedSceneComposerTest {
    @Test
    fun mixedScenePreservesBackgroundLayerZOrderStableTiesAndVisibility() {
        val source = JSONObject().put("layers", JSONArray()
            .put(JSONObject().put("id", "upper").put("order", 2))
            .put(JSONObject().put("id", "lower").put("order", 1))
            .put(JSONObject().put("id", "hidden").put("visible", false)))
        fun item(value: String, layer: String, order: Long = 0) = SharedSceneComposer.Item(value,
            JSONObject().put("layerId", layer).put("zOrder", order))
        val entries = listOf(item("text", "upper"), item("image", "lower", 4), item("ink", "lower", 2),
            item("tie", "lower", 2), item("hidden", "hidden"),
            SharedSceneComposer.Item("background", JSONObject().put("isPageBackground", true)),
            SharedSceneComposer.Item("invisible stroke", JSONObject(), false), item("unknown", "unknown"))
        assertEquals(listOf("background", "ink", "tie", "image", "text", "unknown"), SharedSceneComposer.ordered(source, entries))
    }

    @Test fun tileFiltersInkBeforeSortingAndPreservesTiesAcrossObjectsInkAndText() {
        val source = JSONObject().put("layers", JSONArray()
            .put(JSONObject().put("id", "front").put("order", 2))
            .put(JSONObject().put("id", "back").put("order", 1))
            .put(JSONObject().put("id", "hidden").put("visible", false)))
        fun entry(value: String, layer: String = "front", z: Long = 0) = SharedSceneComposer.Item(
            value, JSONObject().put("layerId", layer).put("zOrder", z))
        val objects = listOf(entry("image"), entry("below", "back"))
        val text = listOf(entry("text"), entry("title", "back", -1))
        val ink = listOf(entry("a"), entry("offscreen"), entry("b"), entry("hidden", "hidden"), entry("early", "back", -2))
        val layers = SharedSceneComposer.TileLayers(objects, text)
        val full = SharedSceneComposer.ordered(source, objects + ink + text)
        for (visible in listOf(ink, ink.filterNot { it.value == "offscreen" }, ink.takeLast(1), emptyList())) {
            val omitted = (ink - visible.toSet()).map { it.value }
            val visited = mutableListOf<String>()
            val tile = layers.orderedTile(source, visible) { visited += it.value; it }
            assertEquals(visible.map { it.value }, visited)
            assertEquals(full.filterNot { it in omitted }, tile)
        }
    }
}
