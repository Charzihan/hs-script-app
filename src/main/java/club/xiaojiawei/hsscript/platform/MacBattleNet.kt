package club.xiaojiawei.hsscript.platform

import club.xiaojiawei.hsscript.consts.PLATFORM_CN_NAME
import club.xiaojiawei.hsscript.dll.MacNativeLib
import club.xiaojiawei.hsscript.dll.windowId
import club.xiaojiawei.hsscript.enums.ConfigEnum
import club.xiaojiawei.hsscript.enums.MouseControlModeEnum
import club.xiaojiawei.hsscript.utils.ConfigUtil
import club.xiaojiawei.hsscript.utils.GameUtil
import club.xiaojiawei.hsscriptbase.config.log
import com.sun.jna.platform.win32.WinDef.HWND
import java.io.RandomAccessFile
import java.nio.file.Files
import java.nio.file.Path
import java.time.Instant
import java.util.concurrent.atomic.AtomicBoolean
import kotlin.io.path.getLastModifiedTime
import kotlin.io.path.name

/**
 * macOS 上的战网：登录状态、退出、崩溃报告窗口和自动登录。
 *
 * 未登录时战网只显示一个固定大小的小登录窗口（约 362×713），其中是 account.battle.net 的网页（CEF）。
 * 网页内容不对辅助功能开放，所以按固定位置点击输入框；页面进展从战网自己的日志读取：
 * ```
 * UAuth: setting url: https://account.battle.net/login/en/login.app?app=app reason: reset   邮箱页
 * UAuth: browser state changed: LoginCredential                                             需要登录
 * UAuth: begin loading: https://account.battle.net/login/en/password?app=app                进入密码页
 * UAuth: finished loading. statusCode=200 state=LoginCredential                             页面加载完成
 * ```
 * 只有日志确认密码页已加载时才输入密码，因此密码不会被输入到邮箱框或其他程序里。
 *
 * 登录令牌失效时战网可能不显示登录页，而是直接要求安全验证（邮件/安全令验证码），只能由用户完成：
 * ```
 * External Challenge URL: https://us.account.battle.net/login/challenge/<id>?challengeType=token-security-checkpoint
 * UAuth: setting url: https://us.account.battle.net/login/challenge/<id>?... reason: external challenge
 * UAuth: browser state changed: Challenge
 * ```
 *
 * 启动炉石只能靠再运行一次战网程序（`Battle.net --exec="launch WTCG"`），由它把命令转交给已运行的战网后退出。
 * 这个转发进程偶尔找不到正在运行的战网，于是自己变成第二个战网，见“单实例”一节。
 */
object MacBattleNet {

    private const val PROCESS_NAME = "Battle.net"

    /** 战网/炉石崩溃后弹出的错误报告窗口，不关闭会一直挡在游戏和登录窗口前面 */
    private const val CRASH_REPORTER_NAME = "Blizzard Error"

    private val LOG_DIR: Path =
        Path.of(System.getProperty("user.home"), "Library", "Application Support", "Battle.net", "Logs")

    /** 登录状态值：显示账号/密码页 */
    const val STATE_LOGIN_CREDENTIAL = "LoginCredential"

    /** 登录状态值：显示安全验证页，只能由用户手动完成 */
    const val STATE_CHALLENGE = "Challenge"

    private const val CHALLENGE_PATH = "/login/challenge/"

    /*
     * 输入框在网页中的位置（CSS 像素 = 点），在登录窗口网页区域的大小（348×645）下测得：
     * 邮箱页 #accountName (17,145 314×40)，密码页 #password (17,189 314×40)，密码页会自动聚焦密码框。
     */
    private const val EMAIL_FIELD_Y = 165.0
    private const val PASSWORD_FIELD_Y = 209.0

    /** 取不到网页区域时：网页区域相对窗口内容区（标题栏以下）的位置和宽度 */
    private const val FALLBACK_WEB_X = 6.0
    private const val FALLBACK_WEB_Y = 30.0
    private const val FALLBACK_WEB_WIDTH = 348.0

    /** 登录窗口固定为窄高的小窗口；登录后的主窗口要宽得多 */
    private const val LOGIN_WINDOW_MAX_WIDTH = 480.0
    private const val LOGIN_WINDOW_MIN_HEIGHT = 500.0

    /** 同一组账号密码连续失败这么多次后不再自动登录（避免账号被锁或触发验证码），修改密码后重新尝试 */
    private const val MAX_FAILED_ATTEMPTS = 2

    private const val RETRY_INTERVAL_MS = 90_000L
    private const val WARN_INTERVAL_MS = 5 * 60_000L

    /**
     * 安全验证页出现这么久还在才提示用户。带着已保存的登录状态冷启动时，战网会先经过同一个验证页再自动通过
     * （实测 1.3 秒），这时不该让用户去手动验证。
     */
    const val CHALLENGE_GRACE_MS = 10_000L

    private const val KEY_A = 0x00
    private const val KEY_RETURN = 0x24
    private const val FLAG_COMMAND = 0x00100000L

    private val lib: MacNativeLib get() = MacNativeLib.INSTANCE

    enum class LoginPage { EMAIL, PASSWORD, OTHER }

    /**
     * 从战网日志读出的登录页状态。
     * @param state 最近一次 `browser state changed` / `finished loading ... state=` 的值
     * @param url 最近一次加载的登录网页地址
     * @param loaded [url] 是否已加载完成（其后出现了 `finished loading`）
     * @param events 登录相关日志的条数，用来判断操作之后是否有新进展
     */
    data class LoginState(val state: String?, val url: String?, val loaded: Boolean, val events: Int) {

        val needsLogin: Boolean get() = state == STATE_LOGIN_CREDENTIAL

        /** 战网停在安全验证页（状态还没写入日志时按网页地址判断），重启战网解决不了，只能等用户完成 */
        val needsChallenge: Boolean
            get() = state == STATE_CHALLENGE || state == null && url?.contains(CHALLENGE_PATH) == true

        val page: LoginPage
            get() {
                val path = url?.substringBefore('?')?.lowercase() ?: return LoginPage.OTHER
                return when {
                    path.endsWith("/password") -> LoginPage.PASSWORD
                    path.endsWith("/login.app") || path.matches(Regex(".*/login/[a-z-]+/?")) -> LoginPage.EMAIL
                    else -> LoginPage.OTHER
                }
            }
    }

    private val STATE_CHANGED = Regex("""UAuth: browser state changed: (\w+)""")
    private val FINISHED = Regex("""UAuth: finished loading\. statusCode=\d+ state=(\w+)""")
    private val URL_SET = Regex("""UAuth: (?:begin loading|setting url): (https?://\S+)""")

    /** 解析战网日志中的登录相关行（按时间顺序） */
    fun parseLoginState(lines: Sequence<String>): LoginState? {
        var state: String? = null
        var url: String? = null
        var loaded = false
        var events = 0
        for (line in lines) {
            if (!line.contains("UAuth:")) continue
            STATE_CHANGED.find(line)?.let {
                state = it.groupValues[1]; events++
            } ?: FINISHED.find(line)?.let {
                state = it.groupValues[1]; loaded = true; events++
            } ?: URL_SET.find(line)?.let {
                url = it.groupValues[1]; loaded = false; events++
            }
        }
        return if (events == 0) null else LoginState(state, url, loaded, events)
    }

    // ===================================状态===================================

    /** 战网主进程（拥有窗口的那个；`--exec` 启动的转发进程没有窗口） */
    private fun mainWindow(): HWND? = GameUtil.findPlatformHWND()

    private fun frame(window: HWND?, content: Boolean = false): MacNativeLib.HsRect? {
        val rect = MacNativeLib.HsRect()
        val ok = if (content) lib.hs_window_content_frame(window.windowId(), rect)
        else lib.hs_window_frame(window.windowId(), rect)
        return rect.takeIf { ok }
    }

    /** 当前显示的登录窗口（窄高的小窗口），已登录时为 null */
    fun loginWindow(): HWND? = mainWindow()?.takeIf { w ->
        frame(w)?.let { it.width in 200.0..LOGIN_WINDOW_MAX_WIDTH && it.height >= LOGIN_WINDOW_MIN_HEIGHT } == true
    }

    /**
     * 正在运行的战网的登录状态；战网未运行或日志中还没有登录信息时为 null。
     * 只读取本次启动后写入的日志，避免把上一次运行的状态当成当前状态。
     */
    fun loginState(): LoginState? {
        val pid = mainWindow()?.let { lib.hs_window_pid(it.windowId()) }?.takeIf { it > 0 } ?: return null
        val started = ProcessHandle.of(pid.toLong()).flatMap { it.info().startInstant() }.orElse(Instant.EPOCH)
        val file = currentLogFile(started) ?: return null
        return runCatching { parseLoginState(readTail(file).lineSequence()) }.getOrNull()
    }

    /**
     * 本次运行写入的日志。每次运行战网程序都会新建一个以启动时间命名的日志（battle.net-20261129T034910.762344.log），
     * 其中 `--exec` 转发进程的日志只有几行，所以取主进程启动之后创建的最大的那个。
     */
    private fun currentLogFile(started: Instant): Path? {
        if (!Files.isDirectory(LOG_DIR)) return null
        val since = started.minusSeconds(5)
        return Files.list(LOG_DIR).use { files ->
            files.filter { it.name.startsWith("battle.net-") && it.name.endsWith(".log") }
                .filter { (logStartTime(it.name) ?: runCatching { it.getLastModifiedTime().toInstant() }.getOrNull())?.let { t -> t >= since } == true }
                .toList()
                .maxByOrNull { runCatching { Files.size(it) }.getOrDefault(0L) }
        }
    }

    private val LOG_NAME_TIME = Regex("""battle\.net-(\d{8}T\d{6})""")

    /** 日志文件名中的启动时间（本地时间） */
    fun logStartTime(fileName: String): Instant? = LOG_NAME_TIME.find(fileName)?.let {
        runCatching {
            java.time.LocalDateTime.parse(it.groupValues[1], java.time.format.DateTimeFormatter.ofPattern("yyyyMMdd'T'HHmmss"))
                .atZone(java.time.ZoneId.systemDefault()).toInstant()
        }.getOrNull()
    }

    private fun readTail(file: Path, maxBytes: Long = 8L * 1024 * 1024): String =
        RandomAccessFile(file.toFile(), "r").use { raf ->
            val length = raf.length()
            val start = (length - maxBytes).coerceAtLeast(0)
            raf.seek(start)
            val bytes = ByteArray((length - start).toInt())
            raf.readFully(bytes)
            String(bytes, Charsets.UTF_8)
        }

    // ===================================进程===================================

    /** 关闭战网/炉石崩溃后留下的错误报告窗口 */
    fun closeCrashDialogs(): Int {
        val n = lib.hs_kill_process_by_name(CRASH_REPORTER_NAME, true)
        if (n > 0) log.info { "已关闭${n}个${PLATFORM_CN_NAME}崩溃报告窗口（$CRASH_REPORTER_NAME）" }
        return n
    }

    /** 请求退出后等待这么久，仍在运行就强制结束 */
    const val QUIT_TIMEOUT_MS = 10_000L

    /**
     * 退出战网并等待其真正退出（超时后强制结束）。
     * 不等待就重新启动会把命令发给正在退出的战网，这是战网反复崩溃的原因之一。
     *
     * 用系统的退出请求（见 [quitProcesses]）而不是 SIGTERM：停在登录页/安全验证页的战网收到 SIGTERM
     * 后 4 次都没有退出，每次都是白等 25 秒再被强制结束。
     */
    fun quit(timeoutMs: Long = QUIT_TIMEOUT_MS): Boolean {
        closeCrashDialogs()
        if (!lib.hs_is_process_running(PROCESS_NAME)) {
            log.info { "${PLATFORM_CN_NAME}不在运行" }
            return true
        }
        val started = System.currentTimeMillis()
        val pids = instances().map { it.pid }
        val exited = if (pids.isEmpty()) {
            // 进程列表里认不出来（读不到程序路径）：按名字发 SIGTERM
            lib.hs_kill_process_by_name(PROCESS_NAME, false)
            waitUntil(timeoutMs, 100) { !lib.hs_is_process_running(PROCESS_NAME) }
        } else {
            quitProcesses(pids, timeoutMs)
        }
        if (exited && !lib.hs_is_process_running(PROCESS_NAME)) {
            log.info { "${PLATFORM_CN_NAME}已关闭（用时${System.currentTimeMillis() - started}毫秒）" }
        } else {
            log.warn { "${PLATFORM_CN_NAME}在${timeoutMs / 1000}秒内未退出，强制结束" }
            lib.hs_kill_process_by_name(PROCESS_NAME, true)
            waitUntil(5_000, 100) { !lib.hs_is_process_running(PROCESS_NAME) }
        }
        closeCrashDialogs()
        return !lib.hs_is_process_running(PROCESS_NAME)
    }

    /**
     * 请求这些应用退出并等待，超时后强制结束还在运行的；返回是否都在 [timeoutMs] 内自行退出。
     *
     * 退出请求与在程序坞中选“退出”、注销时系统发给每个应用的相同（`quit` Apple Event），应用可以保存状态后
     * 正常退出，发送它不需要任何权限。发不出去时（原生库较旧）退回 SIGTERM。
     */
    internal fun quitProcesses(pids: List<Long>, timeoutMs: Long): Boolean {
        val processes = pids.mapNotNull { ProcessHandle.of(it).orElse(null) }
        for (process in processes) {
            if (!requestQuit(process.pid())) lib.hs_terminate_pid(process.pid().toInt(), false, 0)
        }
        if (waitUntil(timeoutMs, 100) { processes.none { it.isAlive } }) return true
        processes.filter { it.isAlive }.forEach { lib.hs_terminate_pid(it.pid().toInt(), true, 0) }
        waitUntil(5_000, 100) { processes.none { it.isAlive } }
        return false
    }

    private fun requestQuit(pid: Long): Boolean = try {
        lib.hs_request_quit(pid.toInt())
    } catch (e: UnsatisfiedLinkError) {
        false
    }

    // ===================================单实例===================================

    /**
     * 一个正在运行的战网程序（`Battle.net.app/Contents/MacOS/Battle.net`，不含它的 Helper 子进程）。
     * 转发进程用的是同一个程序，区别是它一两秒就退出，也不会启动 Helper。
     *
     * @param startedAt 启动时间（毫秒）
     * @param full 已经启动了子进程，是一个完整的战网而不是转发进程
     * @param launchedByScript 命令行带有脚本的启动参数（[GameUtil.PLATFORM_LAUNCH_GAME_ARG]），不是用户自己打开的
     */
    data class Instance(val pid: Long, val startedAt: Long, val full: Boolean, val launchedByScript: Boolean)

    /** 转发进程正常情况下一两秒内退出；过了这么久还在运行并且带着子进程，就是它自己变成了战网 */
    const val HAND_OFF_SETTLE_MS = 10_000L

    /** 战网启动后的这段时间内不向它转交启动命令，见 [handOffWaitMs] */
    const val STARTUP_GRACE_MS = 30_000L

    private const val HELPER_NAME = "$PROCESS_NAME Helper"

    /** 最近一次通过系统（`open`）启动战网的时间：进程要过一会儿才出现在进程列表里 */
    @Volatile
    private var launchRequestedAt = 0L

    private val closingRedundant = AtomicBoolean(false)

    internal fun isMainExecutable(command: String): Boolean = command.endsWith("/Contents/MacOS/$PROCESS_NAME")

    private fun instanceOf(process: ProcessHandle): Instance? {
        val info = process.info()
        if (info.command().map(::isMainExecutable).orElse(false) != true) return null
        val startedAt = info.startInstant().map { it.toEpochMilli() }.orElse(null) ?: return null
        return Instance(
            pid = process.pid(),
            startedAt = startedAt,
            full = process.children().findAny().isPresent,
            launchedByScript = info.arguments()
                .map { args -> args.any { it == GameUtil.PLATFORM_LAUNCH_GAME_ARG } }.orElse(false),
        )
    }

    /** 正在运行的战网程序（包括还没退出的转发进程），按启动时间排序 */
    fun instances(): List<Instance> = runCatching {
        ProcessHandle.allProcesses().toList().mapNotNull(::instanceOf).sortedBy { it.startedAt }
    }.getOrElse {
        log.warn(it) { "读取进程列表失败" }
        emptyList()
    }

    /**
     * 多个战网同时运行时应该结束的那些。
     *
     * 战网用 `/tmp/boost_interprocess` 下的共享文件实现单实例：新进程找到正在运行的战网（文件中的 `server_pid`）
     * 就把命令转交给它然后退出；找不到就删除并重建这些文件，自己成为战网。这个判断偶尔出错（见过一次：
     * 战网冷启动 15 秒时转交启动命令），结果是两个战网同时运行：旧的那个再也收不到转交的命令，
     * 账号被新的顶下线（`ERROR_SESSION_DUPLICATE`），窗口还可能挡住游戏。单实例通道在最新启动的那个手里，
     * 所以保留它，结束其余的。
     *
     * 只看已经运行了 [settleMs] 的完整战网（转发进程很快就退出）；最新的那个不是脚本启动的
     * （例如用户开启了战网的“允许多个实例”并自己开了第二个）时不处理。
     */
    fun redundantInstances(
        instances: List<Instance>,
        now: Long,
        settleMs: Long = HAND_OFF_SETTLE_MS,
    ): List<Instance> {
        val settled = instances.filter { it.full && now - it.startedAt >= settleMs }
        if (settled.size < 2) return emptyList()
        val newest = settled.maxWith(compareBy({ it.startedAt }, { it.pid }))
        if (!newest.launchedByScript) return emptyList()
        return settled.filter { it.pid != newest.pid }
    }

    /**
     * 结束多余的战网（见 [redundantInstances]）并等待其退出，返回结束了几个。
     * 没有多余的战网时只读取一次进程列表；有的话通常不到 1 秒，最长约 6 秒。已有线程在处理时直接返回 0。
     */
    fun closeRedundantInstances(): Int {
        if (!closingRedundant.compareAndSet(false, true)) return 0
        try {
            return terminate(redundantInstances(instances(), System.currentTimeMillis()))
        } catch (e: InterruptedException) {
            // 脚本被暂停：留给下一次处理
            Thread.currentThread().interrupt()
            return 0
        } catch (e: Exception) {
            log.warn(e) { "结束多余的${PLATFORM_CN_NAME}异常" }
            return 0
        } finally {
            closingRedundant.set(false)
        }
    }

    /**
     * 强制结束这些战网（连同各自的 Helper）并等待其退出，返回结束了几个。
     *
     * 不像 [quit] 那样先请求正常退出：多余的那个已经被顶下线，没有需要保存的状态（实测它收到 SIGTERM 后
     * 15 秒都没有退出），也不该让它在正常退出时清理与保留的那个战网共用的单实例文件。
     */
    internal fun terminate(redundant: List<Instance>): Int {
        var closed = 0
        for (instance in redundant) {
            val process = ProcessHandle.of(instance.pid).orElse(null) ?: continue
            // 这个 pid 可能已经换成了别的进程
            if (instanceOf(process)?.startedAt != instance.startedAt) continue
            // 只处理战网自己的 Helper：游戏即使是这个战网启动的也不能动
            val helpers = process.descendants().toList()
                .filter { it.info().command().orElse("").contains(HELPER_NAME) }
            log.warn {
                "有多个${PLATFORM_CN_NAME}同时运行，结束较早启动的那个（pid=${instance.pid}，" +
                        "已运行${(System.currentTimeMillis() - instance.startedAt) / 1000}秒），保留最新启动的"
            }
            val pid = instance.pid.toInt()
            lib.hs_terminate_pid(pid, true, 0)
            if (!waitUntil(3_000, 50) { !process.isAlive }) {
                log.warn { "未能结束${PLATFORM_CN_NAME}（pid=$pid）" }
                continue
            }
            // Helper 通常随主进程退出
            waitUntil(3_000, 50) { helpers.none { it.isAlive } }
            helpers.filter { it.isAlive }.forEach { it.destroyForcibly() }
            closed++
        }
        if (closed > 0) closeCrashDialogs()
        return closed
    }

    /** 记录刚刚通过系统启动了战网（此时还没有可以转交命令的战网） */
    fun noteLaunchRequested() {
        launchRequestedAt = System.currentTimeMillis()
    }

    /**
     * 还要等多久（毫秒）才适合向战网转交启动命令，0 表示现在就可以（没有战网在运行时也是 0：此时会直接启动战网）。
     *
     * 战网启动后的前十几秒不处理转交来的启动命令（实测：启动 5 秒时、登录完成 4 秒时收到的命令都被忽略，
     * 启动 15 秒后、登录完成 19 秒后收到的才生效），而唯一一次出现第二个战网，也是在这段时间里转交命令造成的。
     * 所以等最新启动的战网运行满 [graceMs] 再转交，之前的转交既没用又有风险。
     */
    fun handOffWaitMs(
        instances: List<Instance>,
        launchRequestedAt: Long,
        now: Long,
        graceMs: Long = STARTUP_GRACE_MS,
    ): Long {
        val newestStart = maxOf(instances.maxOfOrNull { it.startedAt } ?: 0L, launchRequestedAt)
        return (graceMs - (now - newestStart)).coerceIn(0, graceMs)
    }

    fun handOffWaitMs(): Long = handOffWaitMs(instances(), launchRequestedAt, System.currentTimeMillis())

    /** 炉石消失这么久之后，战网才肯定已经发现它退出了，见 [gameExitWaitMs] */
    const val GAME_EXIT_SETTLE_MS = 6_000L

    /**
     * 炉石刚退出时，还要等多久（毫秒）才适合让战网再次启动它，0 表示现在就可以。
     *
     * 战网每 3 秒查询一次游戏进程（实测两次：让炉石退出后 4.4 秒、5.5 秒，日志里才出现
     * `Game is no longer running`），在那之前它认为炉石还在运行，转交来的启动命令会被忽略（日志里只有
     * `Selecting game family`，没有 `LaunchBinary`），脚本只能 15 秒后重试。脚本关掉炉石后约 2 秒就转交命令，
     * 所以过去约一半的炉石重启都多等了这 15 秒，还多运行了一次转发进程。转交的命令另需约 2 秒才送达，
     * 等满 [GAME_EXIT_SETTLE_MS] 后实际是炉石退出约 8 秒时送达。
     *
     * @param gameLastAliveAt 最近一次看到炉石进程的时间，见 [GameUtil.gameLastAliveAt]
     */
    fun gameExitWaitMs(gameLastAliveAt: Long, now: Long, settleMs: Long = GAME_EXIT_SETTLE_MS): Long =
        (settleMs - (now - gameLastAliveAt)).coerceIn(0, settleMs)

    /**
     * 运行战网程序，由它把 [args] 转交给已运行的战网（与 Windows 上再次运行 Battle.net.exe 相同）。
     *
     * 放在独立的会话里启动：没有战网应答时这个进程自己会成为战网，不能因为脚本所在的终端被关闭
     * 或按下 Ctrl-C 而跟着退出。
     */
    fun handOff(executable: String, vararg args: String) {
        // 原生库比程序旧时没有这个函数（UnsatisfiedLinkError）
        val reason = try {
            if (lib.hs_spawn_detached(executable, arrayOf(*args), args.size) > 0) return
            MacNativeLib.lastError()
        } catch (e: Throwable) {
            e.toString()
        }
        log.warn { "无法在独立会话中运行${PLATFORM_CN_NAME}（$reason），改为直接运行" }
        ProcessBuilder(executable, *args)
            .redirectOutput(ProcessBuilder.Redirect.DISCARD)
            .redirectError(ProcessBuilder.Redirect.DISCARD)
            .start()
    }

    // ===================================自动登录===================================

    enum class LoginResult { DONE, NOT_NEEDED, NO_ACCOUNT, NOT_ACCEPTED, NEEDS_USER, FAILED }

    private val loggingIn = AtomicBoolean(false)

    @Volatile
    private var lastAttemptAt = 0L

    @Volatile
    private var lastWarnAt = 0L

    /** 第一次看到安全验证页的时间，不在验证页时为 0 */
    private var challengeSince = 0L

    @Volatile
    private var failedAttempts = 0

    @Volatile
    private var failedCredentials = 0

    @Volatile
    private var cachedAt = 0L

    @Volatile
    private var cachedWaiting = false

    private fun credentialsKey(account: String, password: String) = (account + '\u0000' + password).hashCode()

    /**
     * 战网是否停在登录页或安全验证页。登录页会在后台尝试自动登录（需配置了密码，邮箱页还需要账号），
     * 否则定期提示用户手动登录；安全验证页只能等用户手动完成。供启动器轮询，结果缓存几秒。
     */
    fun waitingForLogin(): Boolean {
        val now = System.currentTimeMillis()
        if (now - cachedAt < 3_000) return cachedWaiting
        cachedAt = now
        // 验证页的窗口大小未必和登录窗口一样，所以只看日志
        val state = loginState()
        val atChallenge = state?.needsChallenge == true
        val atLogin = !atChallenge && state?.needsLogin == true && loginWindow() != null
        cachedWaiting = loggingIn.get() || atLogin || atChallenge
        if (atChallenge) {
            if (challengeSince == 0L) challengeSince = now
            if (challengeNeedsUser(challengeSince, now)) onChallengeScreen(state!!, now)
        } else {
            challengeSince = 0L
            if (atLogin && !loggingIn.get()) onLoginScreen(state!!, now)
        }
        return cachedWaiting
    }

    /** 验证页从 [since] 起一直在，到 [now] 是否已经久到需要用户处理（而不是自动通过途中的那一瞬间） */
    internal fun challengeNeedsUser(since: Long, now: Long, graceMs: Long = CHALLENGE_GRACE_MS): Boolean =
        since > 0 && (now - since >= graceMs || now < since)

    private fun onChallengeScreen(state: LoginState, now: Long) {
        if (now - lastWarnAt < WARN_INTERVAL_MS) return
        lastWarnAt = now
        log.warn { "${PLATFORM_CN_NAME}要求安全验证（${state.url?.substringBefore('?')}），脚本会一直等待。请在虚拟机中手动完成验证并登录" }
    }

    private fun onLoginScreen(state: LoginState, now: Long) {
        val account = ConfigUtil.getString(ConfigEnum.PLATFORM_ACCOUNT).trim()
        val password = ConfigUtil.getString(ConfigEnum.PLATFORM_PASSWORD)
        val reason = when {
            password.isEmpty() -> "未配置${PLATFORM_CN_NAME}密码"
            state.page == LoginPage.EMAIL && account.isEmpty() -> "未配置${PLATFORM_CN_NAME}账号（邮箱或手机号）"
            state.page == LoginPage.OTHER -> "${PLATFORM_CN_NAME}需要额外验证（安全令、验证码等）"
            failedAttempts >= MAX_FAILED_ATTEMPTS && failedCredentials == credentialsKey(account, password) ->
                "自动登录已失败${failedAttempts}次，修改账号或密码后会重新尝试"

            now - lastAttemptAt < RETRY_INTERVAL_MS -> return
            else -> null
        }
        if (reason != null) {
            if (now - lastWarnAt >= WARN_INTERVAL_MS) {
                lastWarnAt = now
                log.warn { "${PLATFORM_CN_NAME}未登录，$reason。请在虚拟机中手动登录，或在设置/远程控制面板中填写${PLATFORM_CN_NAME}账号和密码" }
            }
            return
        }
        if (!loggingIn.compareAndSet(false, true)) return
        lastAttemptAt = now
        Thread.ofVirtual().name("Battle.net Login VThread").start {
            try {
                val result = logIn(account, password)
                val key = credentialsKey(account, password)
                when (result) {
                    LoginResult.DONE -> failedAttempts = 0
                    LoginResult.NOT_ACCEPTED -> {
                        if (failedCredentials != key) failedAttempts = 0
                        failedCredentials = key
                        failedAttempts++
                    }

                    else -> Unit
                }
            } catch (e: Exception) {
                log.error(e) { "自动登录${PLATFORM_CN_NAME}异常" }
            } finally {
                lastAttemptAt = System.currentTimeMillis()
                cachedAt = 0
                loggingIn.set(false)
            }
        }
    }

    /**
     * 在登录窗口中输入账号和密码。阻塞执行，耗时可达一分钟。
     * 已记住账号时战网直接显示密码页（"Welcome back"），此时不需要账号。
     */
    fun logIn(account: String, password: String): LoginResult {
        closeCrashDialogs()
        var window = loginWindow() ?: return LoginResult.NOT_NEEDED
        var state = loginState()?.takeIf { it.needsLogin } ?: return LoginResult.NOT_NEEDED
        log.info { "${PLATFORM_CN_NAME}显示登录页，开始自动登录" }

        if (state.page == LoginPage.EMAIL) {
            if (account.isEmpty()) return LoginResult.NO_ACCOUNT
            log.info { "输入${PLATFORM_CN_NAME}账号" }
            if (!typeInto(window, EMAIL_FIELD_Y, account)) return LoginResult.FAILED
            val before = state.events
            state = waitForState(20_000) { it.events > before && it.page != LoginPage.EMAIL && it.loaded }
                ?: run {
                    log.warn { "输入账号后${PLATFORM_CN_NAME}没有进入密码页" }
                    return LoginResult.NOT_ACCEPTED
                }
            window = loginWindow() ?: return LoginResult.DONE
        }

        if (state.page != LoginPage.PASSWORD || !state.needsLogin) {
            log.warn { "${PLATFORM_CN_NAME}登录页不是密码页（${state.url}），需要手动处理" }
            return LoginResult.NEEDS_USER
        }
        if (!state.loaded) {
            state = waitForState(15_000) { it.loaded } ?: return LoginResult.FAILED
        }
        log.info { "输入${PLATFORM_CN_NAME}密码" }
        if (!typeInto(window, PASSWORD_FIELD_Y, password)) return LoginResult.FAILED
        val before = state.events
        // 成功：登录窗口关闭（换成主窗口）或不再需要登录；失败：仍停在密码页
        val done = waitUntil(45_000) {
            loginWindow() == null || loginState()?.let { !it.needsLogin || it.events > before && it.page == LoginPage.OTHER } != false
        }
        val after = loginState()
        return when {
            loginWindow() == null || after?.needsLogin == false -> {
                log.info { "${PLATFORM_CN_NAME}登录成功" }
                LoginResult.DONE
            }

            done && after?.page == LoginPage.OTHER -> {
                log.warn { "${PLATFORM_CN_NAME}要求额外验证（${after.url}），请在虚拟机中手动完成" }
                LoginResult.NEEDS_USER
            }

            else -> {
                log.warn { "${PLATFORM_CN_NAME}没有接受密码，请检查设置中的账号和密码" }
                LoginResult.NOT_ACCEPTED
            }
        }
    }

    private fun waitForState(timeoutMs: Long, predicate: (LoginState) -> Boolean): LoginState? {
        var found: LoginState? = null
        waitUntil(timeoutMs) { loginState()?.takeIf(predicate)?.also { found = it } != null }
        return found
    }

    private fun waitUntil(timeoutMs: Long, pollMs: Long = 500, condition: () -> Boolean): Boolean {
        val deadline = System.currentTimeMillis() + timeoutMs
        while (System.currentTimeMillis() < deadline) {
            if (condition()) return true
            Thread.sleep(pollMs)
        }
        return condition()
    }

    /** 网页区域左上角（窗口客户区坐标）及宽度 */
    private fun webView(window: HWND): Triple<Double, Double, Double> {
        val content = frame(window, content = true)
        val web = MacNativeLib.HsRect()
        if (content != null && lib.hs_window_web_view_frame(window.windowId(), web) && web.width in 200.0..LOGIN_WINDOW_MAX_WIDTH) {
            return Triple(web.x - content.x, web.y - content.y, web.width)
        }
        return Triple(FALLBACK_WEB_X, FALLBACK_WEB_Y, FALLBACK_WEB_WIDTH)
    }

    /**
     * 点击网页中位于 [fieldY] 的输入框，全选后输入 [text] 并回车。
     * 键盘事件发给前台程序，所以输入前确认战网在前台，避免把账号密码输入到别的程序里。
     */
    private fun typeInto(window: HWND, fieldY: Double, text: String): Boolean {
        val wid = window.windowId()
        val pid = lib.hs_window_pid(wid)
        val (webX, webY, webWidth) = webView(window)
        if (!lib.hs_mouse_click(wid, webX + webWidth / 2, webY + fieldY, 0, MouseControlModeEnum.EVENT.code)) {
            log.warn { "点击${PLATFORM_CN_NAME}登录框失败：${MacNativeLib.lastError()}" }
            return false
        }
        Thread.sleep(500)
        fun frontmost(): Boolean = (lib.hs_frontmost_pid() == pid).also {
            if (!it) log.warn { "${PLATFORM_CN_NAME}不在前台，取消输入" }
        }
        if (!frontmost()) return false
        lib.hs_key_tap(0, KEY_A, FLAG_COMMAND)
        Thread.sleep(200)
        if (!frontmost()) return false
        if (!lib.hs_send_text(0, text)) {
            log.warn { "输入失败：${MacNativeLib.lastError()}" }
            return false
        }
        Thread.sleep(300)
        if (!frontmost()) return false
        lib.hs_key_tap(0, KEY_RETURN, 0)
        return true
    }
}
