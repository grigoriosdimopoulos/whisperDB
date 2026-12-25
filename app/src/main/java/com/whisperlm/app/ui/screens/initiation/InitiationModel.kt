package com.whisperlm.app.ui.screens.initiation

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import com.whisperlm.app.core.settings.AppSettings
import com.whisperlm.app.data.PeopleRepository
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

@HiltViewModel
class InitiationModel @Inject constructor(private val people: PeopleRepository, private val settings: AppSettings) : ViewModel() {
    /** The name that was given in an earlier visit, or null. */
    val name: StateFlow<String?> = people.self.map { it?.name }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    fun saveName(name: String) {
        if (name.isNotBlank()) viewModelScope.launch { people.saveSelf(name) }
    }

    fun finish() {
        viewModelScope.launch { settings.setOnboarded(true) }
    }
}
