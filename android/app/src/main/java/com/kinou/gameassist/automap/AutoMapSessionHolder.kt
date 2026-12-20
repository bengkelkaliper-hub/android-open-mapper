package com.kinou.gameassist.automap

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow

object AutoMapSessionHolder {
    private val _pendingResult = MutableStateFlow<AutoMapPendingResult?>(null)
    val pendingResult: StateFlow<AutoMapPendingResult?> = _pendingResult.asStateFlow()

    fun publish(result: AutoMapPendingResult) {
        _pendingResult.value = result
    }

    fun clear() {
        _pendingResult.value = null
    }
}
