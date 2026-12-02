package club.xiaojiawei.hsscript.dll

/**
 * [GSystemDll] 的 macOS 实现：通过通知中心显示通知（不支持按钮）。
 */
object MacGSystemDll : GSystemDll {

    override fun notice(
        appID: ByteArray?, title: ByteArray?, msg: ByteArray?, icoPath: ByteArray?, btnText: ByteArray?,
        btnURL: ByteArray?, appIDLne: Int, titleLen: Int, msgLen: Int, icoPathLen: Int, btnTextLen: Int, btnURLLen: Int,
    ) {
        val app = appID.utf8(appIDLne)
        val text = msg.utf8(msgLen)
        val heading = title.utf8(titleLen).ifBlank { app }
        MacNativeLib.INSTANCE.hs_notify(heading, if (heading == app) "" else app, text)
    }

    private fun ByteArray?.utf8(len: Int): String =
        this?.let { String(it, 0, len.coerceIn(0, it.size), Charsets.UTF_8) }.orEmpty()
}
