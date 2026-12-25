package app.gamenative.service

import app.gamenative.BuildConfig
import org.junit.Assert.assertEquals
import org.junit.Test

class SteamOverlayClientSocketTest {

    @Test
    fun socketNameScopesNonUpstreamPackagesWhilePreservingUpstreamName() {
        assertEquals("gamenative-steam-overlay", SteamOverlayClient.socketNameForPackage("app.gamenative"))
        assertEquals("app.vibegn-steam-overlay", SteamOverlayClient.socketNameForPackage("app.vibegn"))
        assertEquals("app.vibegn.gold-steam-overlay", SteamOverlayClient.socketNameForPackage("app.vibegn.gold"))
        assertEquals(
            SteamOverlayClient.socketNameForPackage(BuildConfig.APPLICATION_ID),
            SteamOverlayClient.SOCKET_NAME,
        )
    }
}
