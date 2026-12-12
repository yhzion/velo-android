package io.github.yhzion.velo.ui

import io.github.yhzion.velo.core.VeloCore
import io.github.yhzion.velo.core.checkLocator
import io.github.yhzion.velo.core.locatorSentence

private val incompleteScheme = listOf("https://", "http://", "ssh://")

/** What the address field says while it is empty, on both remote registration screens. */
internal const val ADDRESS_PLACEHOLDER = "Type the address, ssh:// login, or socket path"

/**
 * Why a scanned frame gave no address, as the core's QR rule tells it (`native/src/net/QrCode.zig`, #659):
 * its [wire] value below 0 (`QrCode.wire`), and the [sentence] the field shows.
 */
internal enum class QrRefusal(val wire: Int, val sentence: String) {
    NoAddress(-1, "Scan a QR code that holds an HTTPS address"),
    AppStore(-2, "This is Rex's App Store code. To add this computer, open `rex server tailscale pair` on it and scan that code."),
    Pairing(-3, "Velo cannot pair with this code yet. Use the address code from `rex server tailscale pair`."),
    ;

    companion object {
        fun of(wire: Int): QrRefusal = entries.firstOrNull { it.wire == wire } ?: NoAddress
    }
}

/**
 * A draft used by both remote registration screens: a typed address follows the core's locator
 * rules ([checkLocator]), an `ssh://user@host` login among them. Scans must pass validation
 * before replacing the text: the core takes only an `https://` address from a QR code, and
 * names Rex's App Store code and a pairing link ([QrRefusal]).
 */
internal data class RemoteAddressInput(val text: String = "", private val refusedQr: QrRefusal? = null) {
    private val check = checkLocator(text)
    val acceptedUrl = if (refusedQr != null) null else check.url
    val problem = when {
        refusedQr != null -> refusedQr.sentence
        incompleteScheme.any { text.trim().equals(it, ignoreCase = true) } -> null
        else -> locatorSentence(check)
    }

    /** The same text without the refusal of a scan: what the person left on purpose is not shown again. */
    fun withoutRefusal() = RemoteAddressInput(text)

    fun scan(payloads: List<String>): RemoteAddressInput {
        val pick = VeloCore.qrCodes(payloads.toTypedArray())
        val accepted = payloads.getOrNull(pick)?.let { checkLocator(it).url } ?: return copy(refusedQr = QrRefusal.of(pick))
        return RemoteAddressInput(accepted)
    }
}
