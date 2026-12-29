package moe.ouom.neriplayer.receipt.core.internal.state

import com.dsh.unzip.ui.her.HerState
import moe.ouom.neriplayer.receipt.core.TrustedAccessRegistry
import moe.ouom.neriplayer.receipt.core.internal.store.HerTrustedStateStore
import moe.ouom.neriplayer.receipt.core.internal.store.PathStateFileSystem
import java.io.File

/**
 * Production State persistence composition for a core-owned authority. Paths
 * are passed by the trusted Bootstrap (normally filesDir/her/state.enc and
 * state_commit.journal); app-api never sees this API or raw State storage.
 */
internal class TrustedStatePersistence(
    stateFile: File,
    journalFile: File,
    cipher: TrustedStateCipher = AndroidKeystoreTrustedStateCipher
) {
    private val store = HerTrustedStateStore(PathStateFileSystem(stateFile, journalFile))
    private val codec = TrustedStateCodec(cipher)

    fun createAuthority(access: TrustedAccessRegistry): TrustedStateAuthority =
        TrustedStateAuthority(
            initialState = HerState(),
            store = store,
            access = access,
            encode = codec::encode,
            decode = codec::decode
        )
}
