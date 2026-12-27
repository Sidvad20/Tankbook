package com.tankbook.car

import android.view.View
import android.view.ViewGroup
import android.webkit.WebView
import androidx.test.core.app.ActivityScenario
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.rule.GrantPermissionRule
import com.tankbook.car.obd.Trip
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AppTest {
    @get:Rule val permissions: GrantPermissionRule = GrantPermissionRule.grant(*ObdService.permissions, "android.permission.POST_NOTIFICATIONS")

    private fun find(v: View): WebView? = when (v) {
        is WebView -> v
        is ViewGroup -> (0 until v.childCount).firstNotNullOfOrNull { find(v.getChildAt(it)) }
        else -> null
    }

    private fun js(s: ActivityScenario<MainActivity>, code: String): String {
        val done = CountDownLatch(1)
        var out = ""
        s.onActivity { a -> find(a.window.decorView)!!.evaluateJavascript(code) { out = it; done.countDown() } }
        done.await(10, TimeUnit.SECONDS)
        return out
    }

    private fun until(what: String, seconds: Int = 40, ok: () -> Boolean) {
        repeat(seconds * 2) { if (ok()) return; Thread.sleep(500) }
        throw AssertionError("$what\n${Live.dump()}")
    }

    @Test fun logsInTheBackgroundAndHandsDrivesOver() {
        val c = InstrumentationRegistry.getInstrumentation().targetContext
        val store = Store(c)
        store.mac = "00:11:22:33:44:55"; store.name = "Test adapter"; store.vehicle = "seltos"; store.on = true
        store.finish(Trip().apply { start = System.currentTimeMillis() - 3_600_000; lastRun = start + 1_800_000; km = 21.34; top = 82.0 })
        // A drive that was cut off by a restart long ago: the logger must close it by itself.
        store.current = Trip().apply { start = System.currentTimeMillis() - 90_000_000; lastRun = start + 600_000; km = 7.5; top = 60.0 }
        ActivityScenario.launch(MainActivity::class.java).use { s ->
            until("The logger didn't start") { Live.phase == "waiting" }
            until("Drives didn't reach Tankbook") {
                js(s, "(JSON.parse(localStorage.getItem('tankbook.v1')||'{}').trips||[]).filter(t=>t.src==='obd').map(t=>t.km).sort().join()") == "\"21.3,7.5\""
            }
            until("Drives weren't let go") { store.finished().length() == 0 }
            js(s, "document.querySelector('[data-tab=trips]').click()")
            Thread.sleep(2500)
            assertTrue(js(s, "document.querySelector('#carlive').innerText").contains("Test adapter"))
            assertEquals("true", js(s, "document.body.innerText.includes('21.3 km')"))
            Thread.sleep(20_000)
            assertEquals("waiting", Live.phase)
            assertEquals(null, store.current)
        }
        ObdService.stop(c)
        until("The logger didn't stop") { Live.phase == "off" }
    }
}
