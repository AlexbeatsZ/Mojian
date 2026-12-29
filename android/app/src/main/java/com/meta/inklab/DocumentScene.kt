package com.meta.inklab

import androidx.ink.strokes.Stroke
import org.json.JSONObject

/** Prepare once per page/scene on the owning view thread. Ink is supplied per tile or export. */
internal fun PageInsertDocument.sceneLayers(textLayer: CanvasTextInputLayer): SharedSceneComposer.TileLayers<Any> {
    fun metadata(key: String) = SharedWorkspaceCodec.items(sharedSource.optJSONArray(key)).associateBy { it.optString("id") }
    val objectMetadata = metadata("objects")
    val textMetadata = metadata("textItems")
    return SharedSceneComposer.TileLayers<Any>(
        objects.map { item ->
            val source = objectMetadata[item.id] ?: JSONObject().put("isPageBackground", item is InsertObject.Image && item.pageBackground)
            SharedSceneComposer.Item(item, source)
        },
        textLayer.sceneEditors().map { (id, editor) ->
            SharedSceneComposer.Item(editor, textMetadata[id] ?: JSONObject())
        },
    )
}

internal fun sceneStroke(stroke: Stroke): SharedSceneComposer.Item<Any> =
    SharedSceneComposer.Item(stroke, SharedStrokeCodec.metadata(stroke) ?: JSONObject(), SharedStrokeCodec.visible(stroke))
