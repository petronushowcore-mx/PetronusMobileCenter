/*
 * Ported from FileExplorer by SysAdminDoc, https://github.com/SysAdminDoc/FileExplorer (commit 6492cdc).
 * MIT License. Copyright (c) 2025 SysAdminDoc. Full license text: fm/LICENSE-FileExplorer-MIT.txt
 * (also shown in the app: About / Licences).
 * Any changes by PetronusOperationalCentre are licensed under PolyForm Noncommercial 1.0.0.
 * Changes for MCC: none (as in upstream).
 */
package com.explorer.fileexplorer.core.data

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

class DeleteCapabilitiesTest {
    @Test
    fun localProviderAdvertisesBestEffortOverwrite() {
        assertEquals(SecureDeleteCapability.BEST_EFFORT, DeleteCapabilities.LOCAL_BEST_EFFORT.secureDelete)
        assertTrue(DeleteCapabilities.LOCAL_BEST_EFFORT.secureDeleteDescription.contains("flash"))
    }

    @Test
    fun providerDefaultDoesNotClaimSecureOverwrite() {
        assertEquals(SecureDeleteCapability.UNSUPPORTED, DeleteCapabilities.PROVIDER_DELETE_ONLY.secureDelete)
        assertTrue(DeleteCapabilities.PROVIDER_DELETE_ONLY.supportsPermanentDelete)
    }
}
