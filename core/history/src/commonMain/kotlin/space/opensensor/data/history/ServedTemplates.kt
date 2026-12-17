package space.opensensor.data.history

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.update
import space.opensensor.model.BoardTemplate

/**
 * Board templates the firmware served over `GET_DESCRIPTOR` (#191) or a file footer href named (#260),
 * verified and keyed by their full SHA-256. `BoardDescriptors` in `:core:templates` fills it.
 * [DeviceCapabilities] hands them to the catalog resolver ahead of the bundled ones. Holds at most
 * [limit], the oldest goes first, so a board that keeps serving fresh templates cannot grow it.
 */
class ServedTemplates(
    private val limit: Int = MAX_TEMPLATES,
    /** The metric union each added template joins, so its columns chart and aggregate with no app change. */
    val catalog: MetricCatalog = MetricCatalog(),
) {
    private val _all = MutableStateFlow<List<BoardTemplate>>(emptyList())
    val all: StateFlow<List<BoardTemplate>> = _all.asStateFlow()

    /** Holds [template], the newest of at most [limit], and adds its metrics to [catalog]. */
    fun add(template: BoardTemplate) {
        requireNotNull(template.key.desc) { "a served template carries its desc" }
        _all.update { held -> if (held.any { it.key.desc == template.key.desc }) held else (held + template).takeLast(limit) }
        catalog.adopt(template)
    }

    /** Drops the template whose full desc is [desc], if held. */
    fun remove(desc: String) {
        _all.update { held -> held.filterNot { it.key.desc == desc } }
    }

    companion object {
        /** Most templates held in memory and kept on disk. A real fleet has a handful of boards. */
        const val MAX_TEMPLATES = 16

        /** The app's one set, shared by Android and iOS, growing [MetricCatalog.shared]. */
        val shared = ServedTemplates(catalog = MetricCatalog.shared)
    }
}
