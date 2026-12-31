package com.isshoniband.v2.ui

import androidx.compose.runtime.mutableDoubleStateOf
import com.isshoniband.v2.sync.*
import org.junit.Assert.*
import org.junit.Test

class ControlLayoutTest {
    @Test fun gpKeepsItsOriginalControlsAndVideoSeparatesRoomActions() {
        val pos = mutableDoubleStateOf(1_500_000.0)
        for (host in listOf(true, false)) for (status in PlanState.entries) {
            val plan = RoomPlan(state = status)
            val room = ScoreRoom(plan, pos, pos, host, false, true)
            for (mode in VideoMode.entries) for (diff in listOf(null, 0L, 1L, -1L)) {
                if (mode != VideoMode.BEAT && diff != null) continue
                fun actions(kind: ScoreKind) = ScorePlayback(host || mode != VideoMode.SYNC, pos, 90_000_000,
                    RoomBookmarks(), null, RoomScrub({ false }, {}), {}, { _, _ -> }, {}, room,
                    mode, diff = diff, kind = kind).let {
                    listOf(it.canSeek(plan.isPlaying), it.canToggle, it.canStep, it.following, it.rescue, it.independent)
                }
                if (mode != VideoMode.SYNC) {
                    assertEquals("$host $status $mode $diff", actions(ScoreKind.VIDEO), actions(ScoreKind.GP))
                } else {
                    assertEquals(listOf(false, false, true, false, true, false), actions(ScoreKind.VIDEO))
                    assertEquals(listOf(host && !plan.isPlaying, host, host || plan.isPlaying, false,
                        plan.isPlaying, false), actions(ScoreKind.GP))
                }
            }
        }
    }

    @Test fun staffFitsBetweenPermanentControlsAndDoesNotJumpWhenTimedControlsHide() {
        for ((w, h) in listOf(360f to 700f, 640f to 320f, 760f to 340f, 880f to 400f)) {
            val layout = safeControls(w, h, ControlLayout())
            val page = layout.pageInsets(permanent = true, preview = false)
            assertTrue("$w $h", h - page.top - page.bottom >= 105f)
            assertTrue("$w $h $page", layout.boxes.values.all {
                it.bottom <= page.top + .01f || it.y >= h - page.bottom - .01f
            })
            val timed = layout.pageInsets(permanent = false, preview = false)
            assertEquals(layout.boxes.getValue(ControlGroup.PULSE).bottom, timed.top, .01f)
            assertEquals(0f, timed.bottom)
            assertEquals(PageInsets(), layout.pageInsets(permanent = false, preview = true))
            assertEquals(PageInsets(), safeControls(w, h, ControlLayout(showPulse = false)).pageInsets(false, false))
        }
        assertEquals(PageInsets(), safeControls(160f, 100f, ControlLayout()).pageInsets(true, false))
    }

    @Test fun defaultLayoutsLeaveRoomForTheNoticeAndAllTouchTargets() {
        for (width in listOf(264, 300, 320, 343, 344, 360, 400, 480, 600, 620, 720, 840, 1280)) {
            for (height in listOf(320, 360, 560, 800, 1080)) {
                val geo = arrangeControls(width.toFloat(), height.toFloat(), ControlLayout())
                assertTrue("$width × $height", geo.valid)
                assertEquals(width < 344, geo.split)
                val keys = geo.boxes.getValue(ControlGroup.KEYS)
                assertTrue(keys.w >= 48 * (if (geo.split) 4 else 7))
                assertTrue(keys.h >= 48 * (if (geo.split) 2 else 1))
                val notice = geo.notice(geo.boxes.keys)
                assertNotNull("$width × $height", notice)
                assertTrue(geo.boxes.values.none(notice!!::overlaps))
                assertTrue(arrangeControls(geo.width, geo.height, geo.freeze()).valid)
            }
        }
    }

    @Test fun badPreferencesAreIgnoredAndSmallWindowsDoNotOverwriteTheLayout() {
        val keys = ControlGroup.KEYS
        val default = ControlLayout()
        val wide = default.change(keys, Placement(.5f, .45f, 140, 35)).copy(showPulse = false)
        val saved = wide.encode()
        assertEquals(wide, ControlLayout.read(saved))
        assertEquals(default, ControlLayout.read(null))
        assertEquals(default, ControlLayout.read("{"))
        assertEquals(default, ControlLayout.read(default.change(keys, Placement(.2f, 1.1f)).encode()))
        assertEquals(default, ControlLayout.read(default.change(keys, Placement(size = 141)).encode()))
        assertEquals(default, ControlLayout.read(default.change(keys, Placement(opacity = 30)).encode()))
        assertEquals(wide, safeControls(920f, 480f, wide).layout)
        val small = safeControls(320f, 320f, wide)
        assertTrue(small.valid)
        assertFalse(small.layout.showPulse)
        assertEquals(100, small.layout[keys].size)
        assertEquals(saved, wide.encode())
        assertFalse(safeControls(180f, 160f, default).valid)
    }

    @Test fun draggingRespectsEdgesAndCannotHideAnotherGroup() {
        val geo = arrangeControls(780f, 360f, ControlLayout())
        val pulse = ControlGroup.PULSE
        val box = geo.boxes.getValue(pulse)
        val moved = box.at(5000f, -123f, geo.width, geo.height)
        assertEquals(geo.width, moved.right, .001f)
        assertEquals(0f, moved.y, .001f)
        assertFalse(geo.conflict(pulse, moved))
        val p = moved.place(Placement(), geo.width, geo.height)
        val changed = geo.layout.change(pulse, p)
        assertEquals(moved, safeControls(780f, 360f, changed).boxes[pulse])
        val rotated = safeControls(380f, 720f, changed)
        assertEquals(380f, rotated.boxes.getValue(pulse).right, .001f)
        val keys = geo.boxes.getValue(ControlGroup.KEYS)
        assertTrue(geo.conflict(pulse, box.copy(x = keys.x, y = keys.y)))
    }

    @Test fun eitherRoleCanMoveLocalVideoEvenWhenPausedButCannotPauseAJoinedTrack() {
        val pos = mutableDoubleStateOf(500_000.0)
        val time = mutableDoubleStateOf(0.0)
        fun controls(state: PlanState, mode: VideoMode, diff: Long? = null, host: Boolean = false): ScorePlayback {
            val room = ScoreRoom(RoomPlan(state = state), pos, pos, host, false, true)
            return ScorePlayback(host || mode != VideoMode.SYNC, if (mode == VideoMode.SYNC) pos else time,
                60_000_000, RoomBookmarks(), null, RoomScrub({ false }, {}), {}, { _, _ -> }, {}, room,
                mode, trackStartUs = 24_000_000.0, diff = diff)
        }
        val member = controls(PlanState.PLAYING, VideoMode.SYNC)
        assertTrue(member.canStep)
        assertFalse(member.canToggle)
        assertFalse(member.canSeek(true))
        assertTrue(controls(PlanState.PAUSED, VideoMode.SYNC).canStep)
        val host = controls(PlanState.PAUSED, VideoMode.SYNC, host = true)
        assertTrue(!host.canSeek(false) && host.canStep && !host.canToggle)
        val waiting = controls(PlanState.PLAYING, VideoMode.BEAT)
        assertTrue(waiting.canToggle)
        assertNull(waiting.entryLabel())
        assertFalse(controls(PlanState.PAUSED, VideoMode.BEAT).canToggle)
        assertNull(controls(PlanState.PLAYING, VideoMode.FREE).entryLabel())
        for (diff in listOf(-1L, 0L, 1L)) {
            val p = controls(PlanState.PAUSED, VideoMode.BEAT, diff)
            assertFalse(p.canToggle)
            assertTrue(p.following && p.canStep)
            assertEquals("视频将在 0:24 后进入", p.entryLabel())
            assertEquals(member.entryLabel(), p.entryLabel())
            pos.doubleValue = 24_000_000.0
            assertNull(p.entryLabel())
            pos.doubleValue = 500_000.0
        }
    }

    @Test fun pulseReadsRoomBeatsAndRespectsCountInAndGlobalMute() {
        val grid = Grid(120, 4, countInBars = 1)
        val plan = PlanMath.planPlay(0, grid, 0, 1)
        for (beat in 0..3) {
            val now = (beat - 4) * grid.beatUs
            assertEquals(beat, readBeat(plan, now).active)
            assertEquals("预备 · ${4 - beat} 拍", readBeat(plan, now).caption)
        }
        assertEquals(0, readBeat(plan, 0.0).active)
        assertEquals(-1, readBeat(plan.copy(grid = grid.copy(countOnly = true)), 0.0).active)
        assertEquals(-1, readBeat(plan.copy(grid = grid.copy(active = false)), -1_000_000.0).active)
        assertEquals(-1, readBeat(plan.copy(state = PlanState.PAUSED), 50_000.0).active)
        val single = plan.copy(grid = grid.withBeats(1))
        assertEquals(0, readBeat(single, 50_000.0).active)
        assertEquals(-1, readBeat(single, 200_000.0).active)
    }
}
