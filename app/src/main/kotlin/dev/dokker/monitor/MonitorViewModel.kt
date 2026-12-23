package dev.dokker.monitor

import android.app.Application
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import dev.dokker.obd.CarState
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch

/** [now] is on the same clock as the times in [car]. It moves on its own, so ages keep counting in silence. */
data class MonitorUiState(val car: CarState = CarState(), val simulated: Boolean = false, val now: Long = 0)

/** Follows the engine while a screen is open. The engine itself may live longer. */
class MonitorViewModel(app: Application) : AndroidViewModel(app) {
    val engine = (app as DokkerApp).engine
    private val tick = MutableStateFlow(engine.clock())

    val ui: StateFlow<MonitorUiState> =
        combine(engine.ui, tick) { ui, now -> ui.copy(now = maxOf(ui.now, now)) }.stateIn(viewModelScope, SharingStarted.Eagerly, engine.ui.value)

    val logSource = LogSource({ engine.log.lastId }, engine.log::entries)

    init {
        engine.screenOpened()
        viewModelScope.launch {
            while (true) {
                tick.value = engine.clock()
                delay(TICK_MS)
            }
        }
    }

    override fun onCleared() = engine.screenClosed()

    private companion object {
        const val TICK_MS = 250L
    }
}
