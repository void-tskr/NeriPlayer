package com.dsh.unzip.ui.her

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/**
 * Bounded per-conversation serial queue. It never creates a job per item;
 * one worker per live conversation drains a capacity-limited channel.
 * Full channels reject the item and leave the durable receipt for recovery.
 */
@OptIn(ExperimentalCoroutinesApi::class)
internal class PrologueHerConversationQueue<T>(
    private val scope: CoroutineScope,
    private val maxConversations: Int = 64,
    private val capacityPerConversation: Int = 32,
    private val worker: suspend (key: String, item: T) -> Unit,
    private val onFailure: suspend (key: String, item: T, error: Throwable) -> Unit = { _, _, _ -> }
) {
    private data class Conversation<T>(
        val channel: Channel<T>,
        var active: Boolean = false,
        var job: Job? = null
    )

    private val mutex = Mutex()
    private val conversations = LinkedHashMap<String, Conversation<T>>()
    private var closed = false

    suspend fun submit(key: String, item: T): Boolean = mutex.withLock {
        if (closed) return@withLock false
        var conversation = conversations[key]
        if (conversation == null) {
            if (conversations.size >= maxConversations) {
                val idle = conversations.entries.firstOrNull { !it.value.active && it.value.channel.isEmpty }
                    ?: return@withLock false
                idle.value.channel.close()
                idle.value.job?.cancel()
                conversations.remove(idle.key)
            }
            val channel = Channel<T>(capacityPerConversation)
            val created = Conversation(channel)
            conversations[key] = created
            created.job = scope.launch { drain(key, created, channel) }
            conversation = created
        } else {
            conversations.remove(key)
            conversations[key] = conversation
        }
        val target = conversation ?: return@withLock false
        target.channel.trySend(item).isSuccess
    }

    private suspend fun drain(
        key: String,
        conversation: Conversation<T>,
        channel: Channel<T>
    ) {
        try {
            for (item in channel) {
                mutex.withLock { conversation.active = true }
                try {
                    worker(key, item)
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Throwable) {
                    runCatching { onFailure(key, item, e) }
                } finally {
                    mutex.withLock {
                        conversation.active = false
                        if (channel.isEmpty) {
                            if (conversations[key] === conversation) conversations.remove(key)
                            channel.close()
                        }
                    }
                }
            }
        } finally {
            mutex.withLock {
                if (conversations[key] === conversation) conversations.remove(key)
                conversation.active = false
                runCatching { channel.close() }
            }
        }
    }

    suspend fun close() {
        mutex.withLock {
            closed = true
            conversations.values.forEach {
                it.channel.close()
                it.job?.cancel()
            }
            conversations.clear()
        }
    }

    suspend fun size(): Int = mutex.withLock { conversations.size }
}
