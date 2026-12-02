package club.xiaojiawei.hsscript.platform

import club.xiaojiawei.hsscript.bean.HotKey
import club.xiaojiawei.hsscript.consts.GAME_PROGRAM_NAME
import club.xiaojiawei.hsscript.dll.CSystemDll
import club.xiaojiawei.hsscript.dll.MacCSystemDll
import club.xiaojiawei.hsscript.dll.MacNativeLib
import club.xiaojiawei.hsscript.dll.toHwnd
import club.xiaojiawei.hsscript.dll.windowId
import club.xiaojiawei.hsscript.enums.MouseControlModeEnum
import club.xiaojiawei.hsscript.utils.FileUtil
import club.xiaojiawei.hsscript.utils.GameUtil
import com.melloware.jintellitype.JIntellitypeConstants
import com.sun.jna.Memory
import com.sun.jna.platform.win32.WinDef
import org.junit.jupiter.api.Assumptions.assumeTrue
import java.io.File
import java.nio.file.Files
import java.util.concurrent.TimeUnit
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/**
 * 通过真实的 JNA 调用验证 Kotlin 与 libhs_macos.dylib 之间的绑定（仅在 macOS 上运行）。
 * 需要先构建 hs-script-macos：cargo build --release
 *
 * 运行：mvn -pl hs-script-app -am test -Dtest=MacPlatformTest -Dsurefire.failIfNoSpecifiedTests=false
 */
class MacPlatformTest {

    @BeforeTest
    fun onlyOnMac() = assumeTrue(OS.isMac, "macOS only")

    private val lib get() = MacNativeLib.INSTANCE

    @Test
    fun `loads the native library with the expected ABI`() {
        assertEquals(MacNativeLib.ABI_VERSION, lib.hs_abi_version())
        assertSame(MacCSystemDll, CSystemDll.INSTANCE)
    }

    @Test
    fun `booleans and errors cross the JNA boundary`() {
        // Raising a window that does not exist fails and leaves a reason on this thread.
        assertFalse(lib.hs_window_raise(0))
        assertTrue(MacNativeLib.lastError().contains("does not exist"), MacNativeLib.lastError())
        assertTrue(lib.hs_is_pid_alive(ProcessHandle.current().pid().toInt()))
        assertFalse(lib.hs_is_pid_alive(0))
    }

    @Test
    fun `finds processes through the CSystemDll facade`() {
        val me = ProcessHandle.current()
        val name = File(me.info().command().orElseThrow()).name // "java"
        assertTrue(CSystemDll.INSTANCE.isProcessRunning(name))
        assertTrue(CSystemDll.INSTANCE.findProcessId(name, false) > 0)
        // Windows-style names keep working: the ".exe" suffix is ignored.
        assertTrue(CSystemDll.INSTANCE.isProcessRunning("$name.exe"))
        assertFalse(CSystemDll.INSTANCE.isProcessRunning("no-such-process-hs-test"))
        assertFalse(CSystemDll.INSTANCE.isProcessElevated(me.pid()))
    }

    @Test
    fun `detects a log file held open by another process`() {
        val dir = Files.createTempDirectory("hs-log").toFile()
        val log = File(dir, "Power.log").apply { writeText("") }
        // While Hearthstone runs, FileUtil only counts files the game itself holds open.
        val gameRunning = CSystemDll.INSTANCE.isProcessRunning(GAME_PROGRAM_NAME)
        try {
            assertFalse(FileUtil.isFileLocked(log.absolutePath), "nobody holds it yet")
            // tail -f keeps the file open, like Hearthstone keeps its current log open.
            val tail = ProcessBuilder("/usr/bin/tail", "-f", log.absolutePath).start()
            try {
                val deadline = System.currentTimeMillis() + 5_000
                while (!lib.hs_is_file_open(log.absolutePath, tail.pid().toInt()) &&
                    System.currentTimeMillis() < deadline
                ) {
                    Thread.sleep(20)
                }
                assertTrue(lib.hs_is_file_open(log.absolutePath, tail.pid().toInt()))
                assertTrue(lib.hs_is_file_open(log.absolutePath, 0), "held by some other process")
                assertEquals(!gameRunning, FileUtil.isFileLocked(log.absolutePath))
            } finally {
                tail.destroy()
                tail.waitFor(5, TimeUnit.SECONDS)
            }
            assertFalse(FileUtil.isFileLocked(log.absolutePath))
        } finally {
            dir.deleteRecursively()
        }
    }

    @Test
    fun `starts a program in its own session`() {
        val pid = lib.hs_spawn_detached("/bin/sleep", arrayOf("30"), 1)
        assertTrue(pid > 0, MacNativeLib.lastError())
        try {
            val handle = ProcessHandle.of(pid.toLong()).orElseThrow()
            assertEquals("/bin/sleep", handle.info().command().orElse(null))
            assertEquals(listOf("30"), handle.info().arguments().orElseThrow().toList())
            // It leads its own process group (a new session always starts one), where an ordinary
            // child stays in this JVM's group and gets the terminal's Ctrl-C and hang-up signals.
            fun pgid(p: Long) = ProcessBuilder("/bin/ps", "-o", "pgid=", "-p", "$p")
                .start().inputStream.bufferedReader().readText().trim().toLong()
            assertEquals(pid.toLong(), pgid(pid.toLong()))
            val ordinary = ProcessBuilder("/bin/sleep", "30").start()
            try {
                assertEquals(pgid(ProcessHandle.current().pid()), pgid(ordinary.pid()))
            } finally {
                ordinary.destroyForcibly()
            }
        } finally {
            assertTrue(lib.hs_terminate_pid(pid, false, 3_000))
        }
        // Reaped by the native layer, not left behind as a zombie child of the JVM.
        assertFalse(ProcessHandle.of(pid.toLong()).map { it.isAlive }.orElse(false))
        assertEquals(0, lib.hs_spawn_detached("/no/such/program-hs-test", emptyArray(), 0))
        assertTrue(MacNativeLib.lastError().contains("cannot start"), MacNativeLib.lastError())
    }

    @Test
    fun `an application quits on request`() {
        // The smallest thing that behaves like an app: a bare application event loop (no window, no Dock icon).
        // It says "ready" once it has finished launching; before that it cannot be sent a request.
        val script = """
            ObjC.import('Cocoa');
            ObjC.registerSubclass({name: 'HsQuitTarget', methods: {'applicationDidFinishLaunching:': {
                types: ['void', ['id']], implementation: function (notification) { console.log('ready') }}}});
            var app = ${'$'}.NSApplication.sharedApplication;
            var target = ${'$'}.HsQuitTarget.alloc.init;
            app.setDelegate(target);
            app.run
        """.trimIndent()
        val app = ProcessBuilder("/usr/bin/osascript", "-l", "JavaScript", "-e", script).redirectErrorStream(true).start()
        try {
            val ready = app.inputStream.bufferedReader().readLine()
            assumeTrue(ready == "ready", "no window server to run an application in: $ready")
            val started = System.currentTimeMillis()
            assertTrue(MacBattleNet.quitProcesses(listOf(app.pid()), 10_000), "did not quit on request")
            assertTrue(System.currentTimeMillis() - started < 5_000)
            // It left by itself; a signal would show as 128 + its number.
            assertEquals(0, app.waitFor())
        } finally {
            app.destroyForcibly()
        }
    }

    @Test
    fun `a process that does not quit on request is ended after the timeout`() {
        // Ignores the polite signal too, like Battle.net stuck on its login page.
        val stubborn = ProcessBuilder("/bin/sh", "-c", "trap '' TERM; while :; do /bin/sleep 1; done").start()
        try {
            Thread.sleep(300)
            val started = System.currentTimeMillis()
            assertFalse(MacBattleNet.quitProcesses(listOf(stubborn.pid()), 1_000))
            val took = System.currentTimeMillis() - started
            assertTrue(took in 1_000..4_000, "took $took ms")
            assertFalse(stubborn.isAlive)
            // Nothing left to quit: no waiting.
            assertTrue(MacBattleNet.quitProcesses(listOf(stubborn.pid()), 10_000))
        } finally {
            stubborn.destroyForcibly()
        }
    }

    @Test
    fun `closes the older of two launcher instances together with its helpers only`() {
        val dir = Files.createTempDirectory("hs-bnet").toFile()
        val all = mutableListOf<ProcessHandle>()
        try {
            // Stand-ins for Battle.net and its Helper. Copies of system binaries are killed on launch
            // (launch constraints); symlinks run, and the process reports the link as its command.
            val macOS = File(dir, "Battle.net.app/Contents/MacOS").apply { mkdirs() }
            val main = Files.createSymbolicLink(File(macOS, "Battle.net").toPath(), File("/bin/dash").toPath())
            val helper = Files.createSymbolicLink(File(macOS, "Battle.net Helper").toPath(), File("/bin/sleep").toPath())

            /** Runs one Helper and one other child (think: the game it launched), like a full instance. */
            fun start(): Process = ProcessBuilder(
                main.toString(), "-c", "\"$1\" 60 & /bin/sleep 60 & wait", "fake", helper.toString(),
                GameUtil.PLATFORM_LAUNCH_GAME_ARG,
            ).start().also { p ->
                all += p.toHandle()
                val deadline = System.currentTimeMillis() + 5_000
                while (p.toHandle().children().count() < 2 && System.currentTimeMillis() < deadline) Thread.sleep(20)
                all += p.toHandle().children().toList()
            }

            val older = start()
            Thread.sleep(200)
            val newer = start()
            fun children(p: Process, helpers: Boolean) = all.filter {
                it.parent().map { parent -> parent.pid() == p.pid() }.orElse(false) &&
                        it.info().command().orElse("").endsWith("Helper") == helpers
            }
            val (olderHelper, olderGame) = children(older, true) to children(older, false)
            val newerChildren = children(newer, true) + children(newer, false)
            assertEquals(listOf(1, 1, 2), listOf(olderHelper.size, olderGame.size, newerChildren.size))

            // Other Battle.net processes on this machine (a real one may be running) are not ours to judge.
            val mine = MacBattleNet.instances().filter { it.pid == older.pid() || it.pid == newer.pid() }
            assertEquals(listOf(older.pid(), newer.pid()), mine.map { it.pid })
            assertTrue(mine.all { it.full && it.launchedByScript }, "$mine")
            val redundant = MacBattleNet.redundantInstances(mine, System.currentTimeMillis(), settleMs = 0)
            assertEquals(listOf(older.pid()), redundant.map { it.pid })

            val started = System.currentTimeMillis()
            assertEquals(1, MacBattleNet.terminate(redundant))
            val took = System.currentTimeMillis() - started
            // No polite quit first (Battle.net does not act on it), so this never holds the caller up for long.
            // The 3 s are the wait for the stand-in Helper, which unlike the real one outlives its parent.
            assertTrue(took < 5_000, "took $took ms")
            assertFalse(older.isAlive)
            // Killed a moment ago; give the system that moment to take it off the process list.
            val helperGone = System.currentTimeMillis() + 2_000
            while (olderHelper.single().isAlive && System.currentTimeMillis() < helperGone) Thread.sleep(20)
            assertFalse(olderHelper.single().isAlive, "its Helper goes with it")
            assertTrue(olderGame.single().isAlive, "anything else it started is left running")
            assertTrue(newer.isAlive)
            assertTrue(newerChildren.all { it.isAlive })
            // Nothing left to do, and a pid that no longer names that instance is skipped.
            assertEquals(0, MacBattleNet.terminate(redundant))
        } finally {
            all.forEach { it.destroyForcibly() }
            dir.deleteRecursively()
        }
    }

    @Test
    fun `window geometry through WindowApi`() {
        val pid = lib.hs_frontmost_pid()
        val window = lib.hs_find_main_window(pid).toHwnd()
        assumeTrue(window != null, "no on-screen window (headless session)")
        assertEquals(pid, lib.hs_window_pid(window.windowId()))

        val api = WindowApi.INSTANCE
        assertTrue(api.isWindow(window))
        val client = WinDef.RECT()
        val frame = WinDef.RECT()
        assertTrue(api.getClientRect(window, client))
        assertTrue(api.getWindowRect(window, frame))
        assertEquals(0, client.left)
        assertEquals(0, client.top)
        // Client area = frame minus the title bar: same width, no taller.
        assertEquals(frame.right - frame.left, client.right)
        assertTrue(client.bottom in 1..(frame.bottom - frame.top))

        assertFalse(api.isWindow(null))
        assertFalse(api.isWindow(Long.MAX_VALUE.toHwnd()))
    }

    @Test
    fun `system proxy is written in the Windows format`() {
        val buf = Memory(256).apply { clear() }
        CSystemDll.INSTANCE.getWindowsProxy(buf, buf.size().toInt())
        val proxy = buf.getString(0)
        if (proxy.isNotEmpty()) {
            val (host, port) = proxy.split(":")
            assertTrue(host.isNotBlank())
            assertNotNull(port.toIntOrNull())
        }
    }

    @Test
    fun `registers global hot keys on the main thread`() {
        val callback = object : MacNativeLib.HotkeyCallback {
            override fun invoke(id: Int) = Unit
        }
        lib.hs_hotkey_set_callback(callback)
        // An unlikely combination (⌃⌥⇧⌘ + F12) so the test never steals a real shortcut.
        val mods = JIntellitypeConstants.MOD_CONTROL or JIntellitypeConstants.MOD_ALT or
                JIntellitypeConstants.MOD_SHIFT or JIntellitypeConstants.MOD_WIN
        try {
            assertTrue(lib.hs_hotkey_register(9001, 0x7B, mods), MacNativeLib.lastError())
            assertTrue(lib.hs_hotkey_unregister(9001))
            assertFalse(lib.hs_hotkey_unregister(9001))
            assertFalse(lib.hs_hotkey_register(9002, 0, 0), "unmappable key must be rejected")
        } finally {
            lib.hs_hotkey_unregister_all()
            lib.hs_hotkey_set_callback(null)
        }
    }

    @Test
    fun `locates app bundles and their executables`() {
        val calculator = MacAppLocator.normalizePlatformApp("/System/Applications/Calculator.app/Contents/MacOS")
        assertEquals(File("/System/Applications/Calculator.app"), calculator)
        assertEquals(
            File("/System/Applications/Calculator.app/Contents/MacOS/Calculator"),
            MacAppLocator.bundleExecutable(calculator!!),
        )
        assertNull(MacAppLocator.normalizePlatformApp("/definitely/not/a/bundle"))
    }

    @Test
    fun `launch agent plist is valid and safely quoted`() {
        val plist = MacLaunchAgent.buildPlist(
            programPath = "/Users/a b/it's <here>/hs-script.command",
            delaySec = 10,
            arguments = "--pause=false",
            workingDirectory = "/Users/a b/it's <here>",
        )
        val file = File.createTempFile("hs-agent", ".plist")
        try {
            file.writeText(plist)
            val lint = ProcessBuilder("/usr/bin/plutil", "-lint", file.absolutePath).redirectErrorStream(true).start()
            assertEquals(0, lint.waitFor(), lint.inputStream.bufferedReader().readText())
            val command = ProcessBuilder(
                "/usr/bin/plutil", "-extract", "ProgramArguments.2", "raw", "-o", "-", file.absolutePath,
            ).start().inputStream.bufferedReader().readText().trim()
            assertEquals("""sleep 10; exec '/Users/a b/it'\''s <here>/hs-script.command' '--pause=false'""", command)
        } finally {
            file.delete()
        }
    }

    @Test
    fun `macOS defaults`() {
        assertEquals(MouseControlModeEnum.EVENT, MouseControlModeEnum.fromString(null))
        assertEquals(MouseControlModeEnum.EVENT, MouseControlModeEnum.fromString("bogus"))
        assertEquals(MouseControlModeEnum.MESSAGE, MouseControlModeEnum.fromString("message"))
        assertEquals("⌃⌥P", HotKey(JIntellitypeConstants.MOD_ALT or JIntellitypeConstants.MOD_CONTROL, 'P'.code).toString())
    }
}
