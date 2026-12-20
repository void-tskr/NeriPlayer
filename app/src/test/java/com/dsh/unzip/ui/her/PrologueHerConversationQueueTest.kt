package com.dsh.unzip.ui.her

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class PrologueHerConversationQueueTest {
    @Test
    fun `same conversation is serial while another conversation can progress`() = runTest {
        val gate = CompletableDeferred<Unit>()
        val started = mutableListOf<String>()
        val finished = mutableListOf<String>()
        val queue = PrologueHerConversationQueue<String>(
            scope = this,
            maxConversations = 4,
            capacityPerConversation = 4,
            worker = { _, item ->
                started += item
                if (item == "a1") gate.await()
                finished += item
            }
        )

        assertTrue(queue.submit("a", "a1"))
        assertTrue(queue.submit("a", "a2"))
        assertTrue(queue.submit("b", "b1"))
        runCurrent()

        assertTrue(started.contains("a1"))
        assertEquals(listOf("a1"), started.filter { it.startsWith("a") })
        assertTrue(started.contains("b1"))
        gate.complete(Unit)
        runCurrent()

        assertEquals(listOf("a1", "a2"), started.filter { it.startsWith("a") })
        assertTrue(finished.indexOf("a1") < finished.indexOf("a2"))
        queue.close()
    }

    @Test
    fun `per conversation capacity rejects overflow and retains admission for retry`() = runTest {
        val gate = CompletableDeferred<Unit>()
        val queue = PrologueHerConversationQueue<String>(
            scope = this,
            maxConversations = 2,
            capacityPerConversation = 1,
            worker = { _, item -> if (item == "a1") gate.await() }
        )

        assertTrue(queue.submit("a", "a1"))
        runCurrent()
        assertTrue(queue.submit("a", "a2"))
        assertFalse(queue.submit("a", "a3"))
        gate.complete(Unit)
        runCurrent()
        queue.close()
    }

    @Test
    fun `worker failure is reported and the next item in the same conversation still runs`() = runTest {
        val failures = mutableListOf<String>()
        val processed = mutableListOf<String>()
        val queue = PrologueHerConversationQueue<String>(
            scope = this,
            maxConversations = 2,
            capacityPerConversation = 2,
            worker = { _, item ->
                if (item == "first") error("injected failure")
                processed += item
            },
            onFailure = { _, item, _ -> failures += item }
        )

        assertTrue(queue.submit("a", "first"))
        assertTrue(queue.submit("a", "second"))
        runCurrent()

        assertEquals(listOf("first"), failures)
        assertEquals(listOf("second"), processed)
        queue.close()
    }

    @Test
    fun `max conversation cap rejects a new key until an idle slot exists`() = runTest {
        val gate = CompletableDeferred<Unit>()
        val queue = PrologueHerConversationQueue<String>(
            scope = this,
            maxConversations = 1,
            capacityPerConversation = 1,
            worker = { _, _ -> gate.await() }
        )

        assertTrue(queue.submit("a", "a1"))
        runCurrent()
        assertFalse(queue.submit("b", "b1"))
        gate.complete(Unit)
        runCurrent()
        assertTrue(queue.submit("b", "b1"))
        queue.close()
    }
}
