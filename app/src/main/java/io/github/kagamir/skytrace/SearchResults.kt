package io.github.kagamir.skytrace

/** One search, shared by the list and its previews. Holds no views or activity references. */
internal class SearchResults(val plan: Plan) {
    private val hits = mutableListOf<Passage>()
    val all: List<Passage> get() = hits
    var loadedYears = 0
        private set
    var body: TargetBody? = null
    var phase = -1
    var failed = false

    // Anchor the viewport to the passage, since the next year may add a row before it.
    var firstVisible: Passage? = null
    var topOffset = 0
    var filterScroll = 0

    fun append(page: List<Passage>) {
        hits.addAll(page)
        hits.sortBy { it.timeMs }
        loadedYears++
    }

    fun filtered() = hits.filter {
        (body == null || it.body == body) &&
            (phase < 0 || phaseLabel(it.phaseDeg) == phaseLabel(phase * 45.0))
    }
}
