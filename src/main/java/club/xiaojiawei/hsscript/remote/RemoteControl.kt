package club.xiaojiawei.hsscript.remote

import club.xiaojiawei.hsscript.bean.single.WarEx
import club.xiaojiawei.hsscript.consts.LOG_PATH
import club.xiaojiawei.hsscript.enums.ConfigEnum
import club.xiaojiawei.hsscript.listener.WorkTimeListener
import club.xiaojiawei.hsscript.status.DeckStrategyManager
import club.xiaojiawei.hsscript.status.Mode
import club.xiaojiawei.hsscript.status.PauseStatus
import club.xiaojiawei.hsscript.utils.ConfigExUtil
import club.xiaojiawei.hsscript.utils.ConfigUtil
import club.xiaojiawei.hsscript.utils.SystemUtil
import club.xiaojiawei.hsscriptbase.config.log
import club.xiaojiawei.hsscriptbase.enums.RunModeEnum
import club.xiaojiawei.hsscriptcardsdk.bean.Player
import club.xiaojiawei.hsscriptstrategysdk.DeckStrategy
import javafx.application.Platform
import java.io.RandomAccessFile
import java.nio.file.Files
import java.nio.file.Path
import java.util.concurrent.CompletableFuture
import java.util.concurrent.TimeUnit

/**
 * 远程控制的操作与状态快照，由 [RemoteControlServer] 调用。
 *
 * 修改模式/策略时与在主界面下拉框中手动选择完全相同（经由 [uiSelector]），
 * 因此界面、配置文件和运行中的脚本始终一致；修改在下一局生效。
 */
object RemoteControl {

    /** 可以直接返回给调用方的错误（消息为英文，供命令行和网页显示） */
    class RemoteControlException(message: String, val status: Int = 400) : RuntimeException(message)

    /** 由主界面注册：在 UI 线程中选中模式和策略 */
    @Volatile
    var uiSelector: ((RunModeEnum, DeckStrategy) -> Unit)? = null

    const val MAX_DECK_SLOT = 9

    /** 与设置界面“超回合投降”的取值范围一致 */
    const val MAX_SURRENDER_TURN = 99999

    private val ANSI = Regex("\u001B\\[[0-9;]*m")

    fun status(): Map<String, Any?> {
        val strategies = DeckStrategyManager.deckStrategies.toList().sortedBy { it.name() }
        return linkedMapOf(
            "version" to ConfigUtil.getString(ConfigEnum.CURRENT_VERSION),
            "paused" to PauseStatus.isPause,
            "working" to WorkTimeListener.working,
            "screen" to Mode.currMode?.let { mapOf("name" to it.name, "label" to it.comment) },
            "runMode" to DeckStrategyManager.currentRunMode?.let(::modeInfo),
            "strategy" to DeckStrategyManager.currentDeckStrategy?.let(::strategyInfo),
            // 为 true 时当前时间段规则中的模式/策略/卡组位优先于这里的设置
            "scheduleOverrides" to ConfigUtil.getBoolean(ConfigEnum.WORK_TIME_RULE_HIGH_PRIORITY),
            "deckSlots" to ConfigExUtil.getChooseDeckPos(),
            "surrenderTurn" to surrenderTurn(),
            "battleNet" to battleNetInfo(),
            "match" to if (WarEx.inWar) matchInfo() else null,
            "stats" to linkedMapOf(
                "matches" to WarEx.warCount,
                "wins" to WarEx.winCount,
                "winStreak" to WarEx.winStreak,
                "minutes" to WarEx.hangingTime,
                "exp" to WarEx.hangingEXP,
            ),
            "modes" to RunModeEnum.entries.map(::modeInfo),
            "strategies" to strategies.map(::strategyInfo),
        )
    }

    /** 与热键相同：在虚拟线程中切换（开始运行时的监听器可能执行较久） */
    fun setPaused(paused: Boolean): Map<String, Any?> {
        if (PauseStatus.isPause != paused) {
            log.info { if (paused) "远程控制：停止脚本" else "远程控制：开始脚本" }
            Thread.ofVirtual().name(if (paused) "Remote Pause VThread" else "Remote Start VThread").start {
                PauseStatus.isPause = paused
            }.join(java.time.Duration.ofSeconds(3))
        }
        return mapOf("paused" to paused)
    }

    /**
     * 选择模式和/或策略。只给模式时沿用当前策略（需支持该模式）；只给策略时沿用当前模式（不支持则用策略的第一个模式）。
     * @param strategyRef 策略 id 或名称（不区分大小写，可只写名称的一部分，但须唯一）
     */
    fun select(modeName: String?, strategyRef: String?): Map<String, Any?> {
        if (modeName.isNullOrBlank() && strategyRef.isNullOrBlank()) {
            throw RemoteControlException("specify a mode and/or a strategy")
        }
        val mode = modeName?.takeIf { it.isNotBlank() }?.let(::parseMode)
        val requested = strategyRef?.takeIf { it.isNotBlank() }?.let(::findStrategy)
        val currentMode = DeckStrategyManager.currentRunModeProperty.get()
        val currentStrategy = DeckStrategyManager.currentDeckStrategyProperty.get()

        val targetMode = mode
            ?: currentMode?.takeIf { requested != null && it in requested.runModes }
            ?: requested?.runModes?.firstOrNull()
            ?: throw RemoteControlException("strategy '${requested?.name()}' supports no run mode")
        val targetStrategy = requested
            ?: currentStrategy?.takeIf { targetMode in it.runModes }
            ?: throw RemoteControlException(
                "the current strategy '${currentStrategy?.name() ?: "none"}' does not support ${targetMode.name}; " +
                        "also pick a strategy: " + strategiesFor(targetMode).joinToString { it.name() }.ifEmpty { "(none available)" }
            )
        if (targetMode !in targetStrategy.runModes) {
            throw RemoteControlException(
                "strategy '${targetStrategy.name()}' does not support ${targetMode.name} " +
                        "(it supports ${targetStrategy.runModes.joinToString { it.name }})"
            )
        }

        onUiThread {
            // 与主界面一致：把所选模式放到策略模式列表的第一位
            val modes = targetStrategy.runModes
            val i = modes.indexOf(targetMode)
            if (i > 0) {
                modes[i] = modes[0]
                modes[0] = targetMode
            }
            uiSelector?.invoke(targetMode, targetStrategy) ?: run {
                ConfigUtil.putString(ConfigEnum.DEFAULT_RUN_MODE, targetMode.name, true)
                DeckStrategyManager.currentRunMode = targetMode
                DeckStrategyManager.currentDeckStrategy = targetStrategy
            }
        }
        log.info { "远程控制：模式【${targetMode.comment}】，策略【${targetStrategy.name()}】" }
        return linkedMapOf(
            "runMode" to modeInfo(targetMode),
            "strategy" to strategyInfo(targetStrategy),
            "note" to notes().ifEmpty { null },
        )
    }

    fun setDeckSlots(raw: Any?): Map<String, Any?> {
        val slots = (raw as? List<*>)?.map { (it as? Number)?.toInt() ?: (it as? String)?.trim()?.toIntOrNull() }
        if (slots.isNullOrEmpty() || slots.any { it == null || it !in 1..MAX_DECK_SLOT }) {
            throw RemoteControlException("deck slots must be a non-empty list of numbers from 1 to $MAX_DECK_SLOT")
        }
        val sorted = slots.filterNotNull().distinct().sorted()
        ConfigExUtil.storeChooseDeckPos(sorted)
        log.info { "远程控制：卡组位改为$sorted" }
        return linkedMapOf("deckSlots" to sorted, "note" to notes().ifEmpty { null })
    }

    /**
     * 超回合投降（与设置界面“超回合投降”相同）：我方回合数达到 [raw] 后投降，null 或 -1 表示关闭。
     * 脚本在我方每回合开始时读取该设置，因此对进行中的对局也立即生效。
     */
    fun setSurrenderTurn(raw: Any?): Map<String, Any?> {
        val turn = when (raw) {
            null -> -1
            is Number -> if (raw.toDouble() == raw.toInt().toDouble()) raw.toInt() else null
            is String -> if (raw.trim().equals("off", true)) -1 else raw.trim().toIntOrNull()
            else -> null
        }
        if (turn == null || turn < -1 || turn > MAX_SURRENDER_TURN) {
            throw RemoteControlException("turn must be a whole number from 0 to $MAX_SURRENDER_TURN, or -1/null/\"off\" to turn it off")
        }
        ConfigUtil.putInt(ConfigEnum.OVER_TURN_SURRENDER, turn)
        log.info { if (turn < 0) "远程控制：关闭超回合投降" else "远程控制：超回合投降改为第${turn}回合" }
        val notes = buildList {
            if (WarEx.inWar && turn >= 0) {
                val current = runCatching { WarEx.war.me.turn }.getOrDefault(0)
                add(
                    if (current >= turn) "this match is already at turn $current, so the script concedes at the start of its next turn"
                    else "applies to the current match too (now at turn $current)"
                )
            }
        }
        return linkedMapOf("surrenderTurn" to turn.takeIf { it >= 0 }, "note" to notes.ifEmpty { null })
    }

    /** 战网账号最长 320 个字符（与登录页的输入框相同） */
    private const val MAX_ACCOUNT_LENGTH = 320

    private const val MAX_PASSWORD_LENGTH = 256

    /**
     * 修改自动登录战网用的账号和/或密码（与设置界面“战网账号”“战网密码”相同）。
     * 省略的字段保持不变，空字符串表示清除。密码只写不读：响应和状态中只有是否已保存。
     */
    fun setBattleNetLogin(body: Map<String, Any?>): Map<String, Any?> {
        val account = body["account"]
        val password = body["password"]
        if (account == null && password == null) throw RemoteControlException("give an account and/or a password")
        if (account != null && account !is String) throw RemoteControlException("account must be a string")
        if (password != null && password !is String) throw RemoteControlException("password must be a string")
        account as String?
        password as String?
        if (account != null && (account.trim().length > MAX_ACCOUNT_LENGTH || account.any { it.isISOControl() })) {
            throw RemoteControlException("account must be an email address or phone number (at most $MAX_ACCOUNT_LENGTH characters)")
        }
        if (password != null && (password.length > MAX_PASSWORD_LENGTH || password.any { it.isISOControl() })) {
            throw RemoteControlException("password must be at most $MAX_PASSWORD_LENGTH characters, without control characters")
        }
        account?.let { ConfigUtil.putString(ConfigEnum.PLATFORM_ACCOUNT, it.trim(), false) }
        password?.let { ConfigUtil.putString(ConfigEnum.PLATFORM_PASSWORD, it, false) }
        ConfigUtil.store()
        log.info {
            "远程控制：" + listOfNotNull(
                account?.let { if (it.isBlank()) "清除战网账号" else "修改战网账号" },
                password?.let { if (it.isEmpty()) "清除战网密码" else "修改战网密码" },
            ).joinToString("，")
        }
        return linkedMapOf("battleNet" to battleNetInfo())
    }

    private fun battleNetInfo(): Map<String, Any?> = linkedMapOf(
        "account" to ConfigUtil.getString(ConfigEnum.PLATFORM_ACCOUNT).ifBlank { null },
        "passwordSaved" to ConfigUtil.getString(ConfigEnum.PLATFORM_PASSWORD).isNotEmpty(),
    )

    private fun surrenderTurn(): Int? = ConfigUtil.getInt(ConfigEnum.OVER_TURN_SURRENDER).takeIf { it >= 0 }

    /** 读取脚本日志的最后 [lines] 行（去掉颜色控制符） */
    fun logTail(lines: Int): Map<String, Any?> {
        val file = Path.of(LOG_PATH, "hs_script.log")
        if (!Files.isRegularFile(file)) return mapOf("lines" to emptyList<String>())
        val wanted = lines.coerceIn(1, 2000)
        RandomAccessFile(file.toFile(), "r").use { raf ->
            val length = raf.length()
            val start = (length - 512 * 1024).coerceAtLeast(0)
            raf.seek(start)
            val bytes = ByteArray((length - start).toInt())
            raf.readFully(bytes)
            val text = String(bytes, Charsets.UTF_8).replace(ANSI, "")
            // 从文件中间开始读时第一行不完整
            val all = text.lines().drop(if (start > 0) 1 else 0).filter { it.isNotBlank() }
            return mapOf("lines" to all.takeLast(wanted))
        }
    }

    /** 先返回响应再退出 */
    fun quit(): Map<String, Any?> {
        log.info { "远程控制：关闭软件" }
        Thread.ofVirtual().name("Remote Quit VThread").start {
            Thread.sleep(300)
            SystemUtil.shutdownSoft()
        }
        return mapOf("quitting" to true)
    }

    private fun notes(): List<String> = buildList {
        if (ConfigUtil.getBoolean(ConfigEnum.WORK_TIME_RULE_HIGH_PRIORITY)) {
            add("schedule rules take priority (WORK_TIME_RULE_HIGH_PRIORITY), so the current time rule's settings apply instead")
        }
        if (WarEx.inWar) add("a match is in progress; the change applies from the next match")
    }

    private fun parseMode(name: String): RunModeEnum {
        val mode = RunModeEnum.entries.find { it.name.equals(name.trim(), true) || it.comment == name.trim() }
            ?: throw RemoteControlException(
                "unknown mode '$name'; available: " + RunModeEnum.entries.filter { it.isEnable }.joinToString { it.name }
            )
        if (!mode.isEnable) throw RemoteControlException("mode ${mode.name} is not supported by the script")
        return mode
    }

    private fun findStrategy(ref: String): DeckStrategy {
        val all = DeckStrategyManager.deckStrategies.toList()
        val key = ref.trim()
        all.find { it.id() == key }?.let { return it }
        all.filter { it.name().equals(key, true) }.singleOrNull()?.let { return it }
        val partial = all.filter { it.name().contains(key, true) }
        return when (partial.size) {
            1 -> partial[0]
            0 -> throw RemoteControlException(
                "no strategy matches '$ref'; available: " + all.joinToString { it.name() }.ifEmpty { "(none loaded)" },
                404
            )

            else -> throw RemoteControlException("'$ref' matches several strategies: " + partial.joinToString { it.name() })
        }
    }

    private fun strategiesFor(mode: RunModeEnum) =
        DeckStrategyManager.deckStrategies.filter { mode in it.runModes }.sortedBy { it.name() }

    private fun modeInfo(mode: RunModeEnum) =
        linkedMapOf("name" to mode.name, "label" to mode.comment, "enabled" to mode.isEnable)

    private fun strategyInfo(strategy: DeckStrategy) = linkedMapOf(
        "id" to strategy.id(),
        "name" to strategy.name(),
        "description" to strategy.description().ifBlank { null },
        "modes" to strategy.runModes.map { it.name },
    )

    private fun matchInfo(): Map<String, Any?> = runCatching {
        val war = WarEx.war
        linkedMapOf(
            "opponent" to war.rival.gameId.ifBlank { null },
            "myTurn" to (war.currentPlayer === war.me),
            "turn" to war.me.turn,
            "me" to playerInfo(war.me),
            "rival" to playerInfo(war.rival),
        )
    }.getOrElse { emptyMap() }

    private fun playerInfo(player: Player): Map<String, Any?> {
        val hero = player.playArea.hero
        return linkedMapOf(
            "health" to hero?.let { it.blood() + it.armor },
            "mana" to player.resources,
            "manaUsed" to player.usedResources,
        )
    }

    private fun <T> onUiThread(block: () -> T): T {
        if (Platform.isFxApplicationThread()) return block()
        val future = CompletableFuture<T>()
        Platform.runLater {
            runCatching(block).fold({ future.complete(it) }, { future.completeExceptionally(it) })
        }
        return future.get(5, TimeUnit.SECONDS)
    }
}
