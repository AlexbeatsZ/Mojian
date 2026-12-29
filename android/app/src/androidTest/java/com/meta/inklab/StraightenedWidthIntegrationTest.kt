package com.meta.inklab

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Canvas
import android.graphics.Color
import android.os.SystemClock
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.util.concurrent.CountDownLatch
import java.util.concurrent.ExecutorService
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertEquals
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class StraightenedWidthIntegrationTest {
    @Test fun actualHoldTimerUsesShapeWidthAndKeepsSourceInkColorAndOpacity() {
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            verifyHold(ApplicationProvider.getApplicationContext())
        }
    }

    @Test fun penUpNeverWaitsForAnEarlierWrite() {
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            verifyBusyQueue(ApplicationProvider.getApplicationContext())
        }
    }

    companion object {
        private fun field(name: String) = MainActivity::class.java.getDeclaredField(name).apply { isAccessible = true }
        private fun method(name: String) = MainActivity::class.java.getDeclaredMethod(name, ShapeKind::class.java)
            .apply { isAccessible = true }

        // No onCreate or real workspace. These also run in an isolated device process.
        @JvmStatic fun verifyHold(context: Context) {
            val activity = MainActivity()
            val shelf = field("toolShelf").get(activity) as ToolShelf
            shelf.tools.first { it.id == "shape-default" }.apply { widthMm = 1.3f; straightenDelayMillis = 200L }
            val tick = field("straightenTick").get(activity) as Runnable
            val bitmap = Bitmap.createBitmap(200, 60, Bitmap.Config.ARGB_8888)
            for (kind in listOf(DrawingToolKind.PEN, DrawingToolKind.HIGHLIGHTER)) {
                val layer = DryInkView(context).apply {
                    layout(0, 0, bitmap.width, bitmap.height)
                    backgroundFormat = CanvasBackgroundFormat.BLANK
                }
                field("dryInkView").set(activity, layer)
                field("shapePreset").set(activity, ToolPreset("source", kind, color = InkPalette.BLUE, widthMm = .2f, opacityPercent = 32))
                field("shapeBrush").set(activity, null)
                field("shapeStart").set(activity, ShapePoint(10f, 30f))
                field("shapeEnd").set(activity, ShapePoint(150f, 30f))
                field("pressurePointerId").set(activity, 0)
                val hold = field("straighten").get(activity) as HoldToStraighten
                val now = SystemClock.uptimeMillis()
                hold.begin(ShapePoint(10f, 30f), now - 1000)
                hold.move(ShapePoint(150f, 30f), now - 900, 2.5f)
                tick.run()
                bitmap.eraseColor(Color.TRANSPARENT)
                layer.draw(Canvas(bitmap))
                val opacity = if (kind == DrawingToolKind.HIGHLIGHTER) 32 else 100
                assertEquals(0, layer.strokeCount())
                assertEquals(opacity * 255 / 100, Color.alpha(bitmap.getPixel(80, 36)))
                assertEquals(0, Color.alpha(bitmap.getPixel(80, 40)))
                check(Color.blue(bitmap.getPixel(80, 30)) > Color.red(bitmap.getPixel(80, 30)))
                field("shapeEnd").set(activity, ShapePoint(175f, 30f))
                method("commitShape").invoke(activity, ShapeKind.LINE)
                val stroke = layer.snapshotStrokes().single()
                assertEquals(175f, stroke.inputs.get(1).x, .001f)
                val json = ShapeStrokeCodec.encode(stroke)!!
                assertEquals(1.3, json.getDouble("widthMm"), .0001)
                assertEquals(InkPalette.BLUE.ordinal, json.getInt("color"))
                assertEquals(opacity, json.getInt("opacityPercent"))
                assertEquals("shape-v1", json.getString("brushProfile"))
                hold.cancel()
            }
        }

        @JvmStatic fun verifyBusyQueue(context: Context) {
            val activity = MainActivity()
            val layer = DryInkView(context)
            field("dryInkView").set(activity, layer)
            field("boundPageKey").set(activity, PageSessionKey("fixture"))
            field("shapePreset").set(activity, ToolPreset("shape", DrawingToolKind.SHAPE))
            field("shapeStart").set(activity, ShapePoint(10f, 30f))
            field("shapeEnd").set(activity, ShapePoint(150f, 30f))
            val queue = field("pageWrites").get(activity) as PageWriteQueue
            val executor = PageWriteQueue::class.java.getDeclaredField("executor")
                .apply { isAccessible = true }.get(queue) as ExecutorService
            val started = CountDownLatch(1)
            val release = CountDownLatch(1)
            val blocked = executor.submit<Boolean> {
                started.countDown()
                release.await(1500, TimeUnit.MILLISECONDS)
            }
            try {
                check(started.await(2, TimeUnit.SECONDS))
                val commit = method("commitShape")
                val start = SystemClock.elapsedRealtimeNanos()
                commit.invoke(activity, ShapeKind.LINE)
                val millis = (SystemClock.elapsedRealtimeNanos() - start) / 1_000_000.0
                println("Line commit with a blocked page writer took $millis ms")
                check(!blocked.isDone) { "Pen-up waited for the page writer" }
                assertEquals(1, layer.strokeCount())
                check(layer.undo() && layer.strokeCount() == 0)
                check(layer.redo() && layer.strokeCount() == 1)
            } finally {
                release.countDown()
                queue.close()
            }
        }
    }
}
