package de.kleinabersmart.earloft.ui.layout

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import javax.inject.Inject

@HiltViewModel
class CustomizeLayoutViewModel @Inject constructor(private val settings: LayoutSettings) : ViewModel() {
    /** `null` until read. */
    val layouts: StateFlow<AreaLayouts?> = settings.layouts.stateIn(viewModelScope, SharingStarted.Eagerly, null)

    fun setOrder(list: LayoutList<*>, names: List<String>) {
        viewModelScope.launch { settings.setOrder(list, names) }
    }

    fun setShown(list: LayoutList<*>, name: String, shown: Boolean) {
        viewModelScope.launch { settings.setShown(list, name, shown) }
    }

    fun reset(list: LayoutList<*>) {
        viewModelScope.launch { settings.reset(list) }
    }
}
