package com.rajdeep.unidoc.core.common.handoff

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

/**
 * In-process hand-off of file URIs between screens:
 *  - [incoming]: files another app shared to / opened with Unidoc, waiting for the user to pick a tool;
 *  - [forTool]: files a tool screen should start with ("Continue with…", or a tool picked for shared files).
 * URIs are strings; read access comes from the sharing app's grant or our own FileProvider.
 */
object FileHandoff {
    data class Incoming(val uris: List<String>, val mimeTypes: List<String>)

    private val _incoming = MutableStateFlow<Incoming?>(null)
    val incoming: StateFlow<Incoming?> = _incoming.asStateFlow()

    private val forTool = HashMap<String, List<String>>()

    fun offer(incoming: Incoming) {
        if (incoming.uris.isNotEmpty()) _incoming.value = incoming
    }

    fun clearIncoming() {
        _incoming.value = null
    }

    @Synchronized
    fun putForTool(toolId: String, uris: List<String>) {
        forTool[toolId] = uris
    }

    @Synchronized
    fun takeForTool(toolId: String): List<String>? = forTool.remove(toolId)
}
