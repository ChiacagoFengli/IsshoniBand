package com.isshoniband.v2.ui

import androidx.compose.ui.unit.*
import org.junit.Assert.*
import org.junit.Test
import com.isshoniband.v2.sync.*

class VideoControls358Test {
    @Test fun equalLabelActionsFitOneRowWithoutMicrophone() {
        for (width in listOf(180f, 206f, 218f, 246f, 320f, 360f, 580f)) {
            val slot = (width - 6f) / 2
            for (scale in listOf(1f, 1.3f, 2f)) {
                val style = labelButtonStyle(slot, scale)
                val text = style.size * 5 + if (style.plus) 17f else 0f
                assertTrue(text + 4f <= slot)
                assertTrue(slot >= 48f)
                if (width >= 320f) assertTrue(style.plus)
            }
        }
    }

    @Test fun foldHasSlopAndOnlyChangesInTheRequestedDirection() {
        for (collapsed in listOf(true, false)) {
            assertTrue(foldAfterDrag(collapsed, -24f))
            assertFalse(foldAfterDrag(collapsed, 24f))
            for (small in listOf(-23f, 0f, 18f)) assertEquals(collapsed, foldAfterDrag(collapsed, small))
        }
    }

    @Test fun frozenLampShowsTheActualRoomBeatAcrossOneBarChangesEvenWhenPaused() {
        val changes = listOf(84, 86).map { SongBookmark("b$it", 0, bar = it, beat = 1, meterChange = 3, oneBar = true) }
        for (base in TempoSamples.four + Grid(172)) {
            val g = base.withArrangement(changes)
            val play = PlanMath.planPlay(0, g, 0, 1)
            for (bar in 83L..87L) {
                val size = if (bar == 84L || bar == 86L) 3 else 4
                for (i in 0 until size) {
                    val k = g.firstOf(bar) + i
                    val us = g.scoreTimeUs(k)
                    val on = readBeat(play, g.beatTimeUs(k), showPosition = true)
                    val off = readBeat(PlanMath.planSeek(play, us, 2), us.toDouble(), showPosition = true)
                    assertEquals("第 $bar 小节 · 第 ${i + 1} 拍", on.caption)
                    assertEquals(on.caption, off.caption)
                    assertEquals(size, on.count)
                    assertEquals(size, off.count)
                    assertEquals(i, on.active)
                    assertEquals(-1, off.active)
                }
            }
            val pre = PlanMath.planPlay(0, base.copy(countInBars = 1), 0, 1)
            assertEquals("预备 · 4 拍", readBeat(pre, -4 * base.beatUs, showPosition = true).caption)
            val one = PlanMath.planPlay(0, base.withBeats(1), 0, 2)
            assertEquals("第 4 拍", readBeat(one, base.beatUs * 3, showPosition = true).caption)
        }
    }

    @Test fun splitKeepsOneUnscrolledStepRowAndRightmostExpand() {
        for (font in listOf(.85f,1f,1.35f,2f)) {
            for ((w,h) in listOf(280f to 400f, 320f to 470f, 360f to 640f, 420f to 300f, 480f to 300f, 600f to 500f,
                660f to 310f, 780f to 358f, 812f to 380f, 840f to 384f, 720f to 1024f, 1280f to 800f)) {
                for (gesture in listOf(0f,24f)) for (seek in listOf(true,false)) for (single in listOf(false,true)) {
                    val menu = scoreLayout(w,h,font,safeEnd = gesture)
                    val width = (if (menu.side) w-menu.menu else w) - 16f - gesture
                    val height = (if (menu.side) h else h-menu.menu) - 8f - (if (menu.side) gesture else 0f)
                    val dock = videoDockLayout(width,height,seek,single)
                    val mode = if (dock.modeInHeader) 0 else if (dock.fullModes) 144 else 60
                    val total = mode + 48 + (if (single) 4 else 6) * dock.cell + (if (dock.playInHeader) 0f else dock.cell)
                    assertTrue("row $width / $total", total <= width)
                    assertTrue(dock.cell > 0f)
                    assertTrue("video $w × $h × $font remaining ${height - dock.height}", height - dock.height >= 70f)
                }
            }
        }
    }

    @Test fun phoneCutoutOnEitherSideLeavesSixTeamActionsAndAFullLocalRow() {
        // V2547A 的前摄 121 px，左侧返回手势 217 px，另一侧 96 px，密度为 4。
        for ((left,right) in listOf(54.25f to 24f, 24f to 54.25f)) {
            for (font in listOf(1f, 1.35f, 2f)) {
                val menu = scoreLayout(792f,360f,font,safeStart = left,safeEnd = right)
                assertTrue(menu.side)
                val panel = menu.menu - (left-24f) - 24
                assertTrue(panel >= 4*48)
                val width = 792f - menu.menu - 16 - right
                for (free in listOf(false, true)) {
                    val dock = videoDockLayout(width,334f,free)
                    assertEquals(48f,dock.cell,0f)
                    assertFalse(dock.playInHeader)
                    assertFalse(dock.modeInHeader)
                    assertTrue(334 - dock.height > 220)
                }
            }
        }
    }

    @Test fun topAndBottomBeatAndBarCentersMatchAndPulseSitsDirectlyBelow() {
        for (w in listOf(240f,264f, 320f, 360f, 420f, 480f, 560f, 612f, 640f, 697.75f, 760f, 960f, 1280f)) {
            for (h in listOf(320f,420f,640f,1080f)) {
                val geo = safeControls(w,h-RoomStripSpace,ControlLayout(),video=true)
                assertTrue("$w $h $geo",geo.valid)
                assertFalse(geo.split)
                val actions = geo.boxes.getValue(ControlGroup.ACTIONS)
                assertEquals(w,actions.right,.01f)
                assertEquals(h,actions.bottom + RoomStripSpace,.01f)
                val top = geo.roomStrip()
                val bottom = geo.boxes.getValue(ControlGroup.KEYS)
                val pulse = geo.boxes.getValue(ControlGroup.PULSE)
                assertEquals(0f,top.box.y,.01f)
                assertEquals(4f,RoomStripSpace + pulse.y - top.box.bottom,.01f)
                assertEquals(w/2,pulse.x + pulse.w/2,.01f)
                assertTrue(top.box.w >= top.cell * 7)
                for (step in -2..2) {
                    val x = top.box.x + top.box.w / 2f + step * top.cell
                    val localX = bottom.x + bottom.w / 2f + step * videoKeyWidth(bottom.w)
                    assertEquals(x,localX,.01f)
                    assertEquals(w/2 + step * top.cell,x,.01f)
                }
            }
        }
    }

    @Test fun movedAndScaledUserKeysRemainAlignedWithoutOverwritingCustomLampPositions() {
        val key = ControlGroup.KEYS
        val light = ControlGroup.PULSE
        val setup = ControlLayout().change(key,Placement(.58f,.62f,125,70))
        val geo = safeControls(1140f,610f,setup,video=true)
        assertEquals(setup,geo.layout)
        val strip = geo.roomStrip()
        assertEquals(60f,strip.cell,.01f)
        val center = strip.box.x + strip.box.w/2f
        assertEquals(center,geo.boxes.getValue(light).run { x+w/2 },.01f)
        val custom = setup.change(light,Placement(0f,.15f,90,80))
        val changed = safeControls(1140f,610f,custom,video=true)
        assertEquals(custom,changed.layout)
        assertEquals(0f,changed.boxes.getValue(light).x,.01f)
        assertEquals(strip,changed.roomStrip())
        assertTrue(safeControls(300f,390f,custom,video=true).valid)
    }

    @Test fun fullscreenMirrorsBothKeyAndPanelMarginsIncludingCutoutTablets() {
        for ((w,h) in listOf(697.75f to 360f, 680f to 382f, 924f to 720f, 1216f to 800f)) {
            for ((top,bottom) in listOf(0f to 0f, 34f to 0f, 0f to 24f, 21f to 30f)) {
                val innerHeight = h - top - bottom - 8f
                val grid = safeControls(w,innerHeight-RoomStripSpace,ControlLayout(),video=true)
                assertTrue(grid.valid)
                val room = grid.roomStrip().box
                val local = grid.boxes.getValue(ControlGroup.KEYS)
                val roomGap = 4f + room.y
                val localGap = h - bottom - (top + 4f + RoomStripSpace + local.bottom)
                assertEquals(4f,roomGap,.001f)
                assertEquals(roomGap,localGap,.001f)
                assertEquals(48f,room.h,.001f)
                assertEquals(room.h,local.h,.001f)
                assertEquals(room.x,local.x,.001f)
                assertEquals(room.w,local.w,.001f)
                assertEquals(local.bottom,grid.boxes.getValue(ControlGroup.ACTIONS).bottom,.001f)
            }
        }
    }

    @Test fun semiTransparentWarningFitsNearTheRealModeControlAtAnyEdge() {
        for (w in listOf(210,310,520,900)) for (h in listOf(200,310,700)) {
            val stage = IntRect(300,25,300+w,25+h)
            val size = IntSize(200,36)
            for (x in listOf(0,w/2-75,w-150)) for (y in listOf(0,h/2-24,h-48)) {
                val anchor = IntRect(300+x,25+y,450+x,73+y)
                val offset = warningPosition(stage,anchor,size,6)
                assertTrue(offset.x in 0..w-size.width)
                assertTrue(offset.y in 0..h-size.height)
                assertTrue(offset.y + size.height <= y || offset.y >= y+48)
            }
        }
    }

    @Test fun warningMovesAroundCustomTimeReadoutCaptionsAndTeam() {
        val stage = IntRect(62, 30, 522, 350)
        val team = IntRect(100, 30, 440, 78)
        val caption = IntRect(70, 88, 510, 148)
        val mode = IntRect(72, 295, 222, 343)
        val time = IntRect(98, 230, 406, 284)
        val avoid = listOf(team, caption, time)
        val size = IntSize(220,34)
        val pos = warningPosition(stage,mode,size,6,avoid)
        val box = IntRect(stage.left + pos.x,stage.top + pos.y,stage.left + pos.x + size.width,stage.top + pos.y + size.height)
        assertTrue(box.top >= caption.bottom && box.bottom <= time.top)
        assertFalse(avoid.any { it.overlaps(box) })
    }

    @Test fun timelineZoomRetainsTheSameBarAndFraction() {
        for (w in listOf(100,144,188,232,420)) for (next in listOf(100,232,394)) {
            for (x in listOf(0,1,w/2,w-1)) {
                val offset = zoomedOffset(x,w,next)
                assertTrue(offset in 0 until next)
                assertEquals(x.toDouble()/w,offset.toDouble()/next,1.0/next)
            }
        }
    }
}
