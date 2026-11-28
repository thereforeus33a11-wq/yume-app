package com.opendroid.ai.ui.viewmodel

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.opendroid.ai.core.voice.pack.SupertonicPackStore
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.launch
import javax.inject.Inject

/**
 * Her optional voice pack on the settings card (1.0.26): getting it at his tap (Wi-Fi unless he taps for mobile data
 * too), stopping that, and deleting it. Whether her lines use it is his switch in her settings (personaVoicePack).
 */
@HiltViewModel
class VoicePackViewModel @Inject constructor(private val store: SupertonicPackStore) : ViewModel() {

    var status by mutableStateOf<SupertonicPackStore.Status?>(null)
        private set

    var notice by mutableStateOf("")
        private set

    init {
        viewModelScope.launch { store.status().collect { status = it } }
    }

    fun download() { notice = ""; store.download() }
    fun downloadAnyNetwork() { notice = ""; store.download(anyNetwork = true) }
    fun cancel() = store.cancel()
    fun delete() {
        viewModelScope.launch {
            notice = if (store.deleteAll()) "The voice pack is deleted. Her own voice speaks." else "Not every file of the voice pack could be deleted."
        }
    }
}
