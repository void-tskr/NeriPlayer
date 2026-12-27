package com.dsh.unzip.ui.her

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import androidx.test.ext.junit.runners.AndroidJUnit4
import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class PrologueHerHostJournalPathTest {
    @Test
    fun `production runtime points host journal to app private storage`() {
        val context: Context = ApplicationProvider.getApplicationContext()
        PrologueHerRuntime.coordinator(context)
        val path = System.getProperty("moe.ouom.neriplayer.receipt.host.journal.path")
        val expected = File(File(context.filesDir, "her"), "host_journal.bin").absolutePath
        assertEquals(expected, path)
        assertTrue(File(path!!).parentFile!!.absolutePath.startsWith(context.filesDir.absolutePath))
    }
}
