package com.metagemini.live.adapter

import java.util.concurrent.ConcurrentHashMap

/**
 * Holds registered backends and their descriptors. Factories run once; adapters
 * are reused across hot-switches so credential stores and sockets stay isolated.
 */
class AdapterRegistry {

    private val adapters = ConcurrentHashMap<BackendId, AiBackendAdapter>()
    private val descriptors = ConcurrentHashMap<BackendId, BackendDescriptor>()

    fun register(adapter: AiBackendAdapter, descriptor: BackendDescriptor = defaultDescriptor(adapter)) {
        require(adapter.backendId == descriptor.id) {
            "Adapter ${adapter.backendId} does not match descriptor ${descriptor.id}"
        }
        adapters[adapter.backendId] = adapter
        descriptors[adapter.backendId] = descriptor
    }

    fun get(id: BackendId): AiBackendAdapter? = adapters[id]

    fun require(id: BackendId): AiBackendAdapter {
        return adapters[id] ?: error("No adapter registered for ${id.wireValue}")
    }

    fun descriptor(id: BackendId): BackendDescriptor? = descriptors[id]

    fun descriptors(): List<BackendDescriptor> {
        return BackendId.entries.mapNotNull { descriptors[it] }
    }

    fun implementedDescriptors(): List<BackendDescriptor> {
        return descriptors().filter { it.implemented }
    }

    fun releaseAll() {
        adapters.values.forEach { adapter ->
            runCatching { adapter.release() }
        }
        adapters.clear()
        descriptors.clear()
    }

    companion object {
        fun defaultDescriptor(adapter: AiBackendAdapter): BackendDescriptor {
            return BackendDescriptor(
                id = adapter.backendId,
                displayName = adapter.displayName,
                shortLabel = adapter.displayName,
                implemented = adapter.implemented,
                capabilities = adapter.capabilities,
            )
        }

        fun upcomingDescriptors(): List<BackendDescriptor> {
            return listOf(
                BackendDescriptor(
                    id = BackendId.GROK_BOT,
                    displayName = "GrokBot",
                    shortLabel = "Grok",
                    implemented = false,
                    capabilities = BackendCapabilities.STUB_PLACEHOLDER,
                ),
                BackendDescriptor(
                    id = BackendId.OPENAI_REALTIME,
                    displayName = "OpenAI Realtime",
                    shortLabel = "OpenAI",
                    implemented = false,
                    capabilities = BackendCapabilities.STUB_PLACEHOLDER.copy(
                        videoSamplingMode = VideoSamplingMode.ON_DEMAND_KEYFRAMES,
                    ),
                ),
                BackendDescriptor(
                    id = BackendId.QWEN_DOUBAO,
                    displayName = "Qwen / Doubao",
                    shortLabel = "Qwen",
                    implemented = false,
                    capabilities = BackendCapabilities.STUB_PLACEHOLDER,
                ),
            )
        }
    }
}
