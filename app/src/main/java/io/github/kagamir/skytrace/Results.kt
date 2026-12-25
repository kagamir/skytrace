package io.github.kagamir.skytrace

import android.app.AlertDialog
import android.content.ClipData
import android.content.ClipboardManager
import android.content.Context
import android.graphics.Color
import android.view.Gravity
import android.view.View
import android.view.ViewGroup
import android.widget.*
import androidx.core.graphics.drawable.toDrawable
import androidx.core.view.doOnLayout
import androidx.core.view.isVisible

internal class Results(
    c: Context,
    private val data: SearchResults,
    back: () -> Unit,
    private val preview: (Passage) -> Unit,
    adjust: () -> Unit,
    private val loadYear: (Results, Int) -> Unit
) : LinearLayout(c) {
    val plan get() = data.plan
    private val loadedYears get() = data.loadedYears
    private var loading = false
    private val status = c.label("", 12, ICE)
    private val retry = c.control("计算失败，点此重试") { loadNext() }
    private val chips = mutableListOf<Button>()
    private val empty = c.label("", 15, SOFT)
    private val adapter = Events()
    private val list = ListView(c)
    private val filterBar = HorizontalScrollView(c)
    private var body by data::body
    private var phase by data::phase
    private val phaseFilter = c.control("全部月相 ▾") { choosePhase() }

    init {
        orientation = VERTICAL
        setBackgroundColor(INK)
        with(c) {
            put(row().apply {
                pad(14,8)
                put(control("‹  取景", back), WRAP)
                put(label("经过时刻", 20, WHITE, true).apply { gravity = Gravity.CENTER }, 0, WRAP, 1f)
                put(control("调整", adjust), WRAP)
            })
            put(stack().apply {
                pad(20,6)
                put(label("真北 ${plan.aim.az.deg()}     仰角 ${plan.aim.alt.deg()}     半径 ${plan.radius}°", 15, ICE, true))
                put(label("${plan.format(plan.start,"yyyy.MM.dd")} — ${plan.format(plan.end,"yyyy.MM.dd")}   ·   ${plan.zone.id}", 12, SOFT), top = 6)
            })
            val filters = row().apply {
                pad(14,6)
                listOf(null,TargetBody.SUN,TargetBody.MOON).forEachIndexed { i, b ->
                    val chip = control("") {
                        body = b
                        phase = -1
                        refresh()
                    }.apply { textSize = 13f; pad(10, 6) }
                    chips.add(chip)
                    put(chip, WRAP, left = if (i == 0) 0 else 6)
                }
                phaseFilter.textSize = 13f
                phaseFilter.pad(10,6)
                put(phaseFilter, WRAP, left = 6)
            }
            put(filterBar.apply {
                isHorizontalScrollBarEnabled = false
                addView(filters)
            })
            put(status.apply { pad(20, 4) })
            put(retry.apply { isVisible = data.failed }, WRAP)
            list.apply {
                divider = Color.TRANSPARENT.toDrawable()
                dividerHeight = dp(8)
                clipToPadding = false
                pad(14,8)
                adapter = this@Results.adapter
                setOnItemClickListener { _, _, index, _ -> showDetail(this@Results.adapter.getItem(index)) }
                setOnScrollListener(object : AbsListView.OnScrollListener {
                    override fun onScrollStateChanged(view: AbsListView, state: Int) = Unit

                    override fun onScroll(view: AbsListView, first: Int, visible: Int, total: Int) {
                        if (this@Results.isVisible && !loading && loadedYears < Plan.YEARS &&
                            visible > 0 && first + visible >= total - 2 &&
                            (first > 0 || !view.canScrollVertically(1))) {
                            // Defer until ListView has finished measuring and laying out its rows.
                            val year = loadedYears
                            post { if (year == loadedYears && !retry.isVisible) loadNext() }
                        }
                    }
                })
            }
            empty.apply { gravity = Gravity.CENTER; pad(24) }
            put(empty, MATCH, 0, 1f)
            put(list, MATCH, 0, 1f)
            list.emptyView = empty
        }
        updateStatus()
        refresh(reset = false)
    }

    fun rememberPosition() {
        if (!isVisible) return
        data.filterScroll = filterBar.scrollX
        val row = list.getChildAt(0) ?: return
        data.firstVisible = adapter.items.getOrNull(list.firstVisiblePosition)
        data.topOffset = row.top
    }

    fun restorePosition() {
        isVisible = true
        filterBar.doOnLayout { filterBar.scrollTo(data.filterScroll, 0) }
        // setSelectionFromTop adds ListView's current internal padding, zero before its first layout.
        val position = data.firstVisible?.let { adapter.items.indexOf(it) } ?: -1
        if (position >= 0) list.setSelectionFromTop(position, data.topOffset - list.listPaddingTop)
        if (adapter.isEmpty && !data.failed) loadNext()
    }

    private fun loadNext() {
        if (!isVisible || loading || loadedYears == Plan.YEARS || parent == null) return
        loading = true
        data.failed = false
        retry.isVisible = false
        if (adapter.isEmpty) empty.setText(R.string.search_empty_loading)
        progress(0)
        loadYear(this, loadedYears + 1)
    }

    fun progress(percent: Int) {
        status.text = context.getString(R.string.search_progress, loadedYears + 1, Plan.YEARS, percent)
    }

    fun appendPage(hits: List<Passage>) {
        data.append(hits)
        loading = false
        updateStatus()
        refresh(reset = false)
    }

    private fun updateStatus() {
        status.text = when {
            data.failed -> context.getString(R.string.search_loaded, loadedYears, Plan.YEARS)
            loadedYears == Plan.YEARS -> context.getString(R.string.search_finished)
            else -> context.getString(R.string.search_more, loadedYears, Plan.YEARS)
        }
    }

    fun loadFailed() {
        loading = false
        data.failed = true
        updateStatus()
        retry.isVisible = true
        if (adapter.isEmpty) empty.text = ""
    }

    private fun choosePhase() {
        val labels = arrayOf("全部月相", *(0..7).map { phaseLabel(it * 45.0) }.toTypedArray())
        AlertDialog.Builder(context).setTitle("按月亮盈亏筛选")
            .setSingleChoiceItems(labels, phase + 1) { dialog, i ->
                phase = i - 1
                if (phase != -1) body = TargetBody.MOON
                refresh()
                dialog.dismiss()
            }.show()
    }

    private fun refresh(reset: Boolean = true) {
        val all = data.all
        val suns = all.count { it.body == TargetBody.SUN }
        chips[0].text = context.getString(R.string.count_all, all.size)
        chips[1].text = context.getString(R.string.count_sun, suns)
        chips[2].text = context.getString(R.string.count_moon, all.size - suns)
        chips.forEachIndexed { idx, chip -> chip.selectColor(idx == (body?.ordinal?.plus(1) ?: 0)) }
        phaseFilter.text = if (phase < 0) "全部月相 ▾" else phaseLabel(phase * 45.0) + " ▾"
        phaseFilter.selectColor(phase >= 0)
        empty.text = when {
            retry.isVisible -> ""
            loadedYears < Plan.YEARS -> context.getString(R.string.search_empty_loading)
            all.isEmpty() -> "未来十年没有日月中心经过该范围\n\n点「调整」更改目标角度，或回到取景界面放宽半径。"
            else -> "没有符合筛选条件的时刻\n\n试试「全部」或其他月相。"
        }
        adapter.items = data.filtered()
        adapter.notifyDataSetChanged()
        if (reset) list.setSelection(0)
        // An empty filtered page has no scroll events. Keep searching until there is something to show.
        if (adapter.isEmpty && !retry.isVisible) loadNext()
    }

    private fun showDetail(item: Passage) {
        val title = "${item.bodyName}  ·  ${plan.format(item.timeMs, "yyyy年M月d日")}"
        val info = item.details(plan)
        AlertDialog.Builder(context)
            .setTitle(title).setMessage(info)
            .setNeutralButton("复制计划") { _, _ ->
                context.getSystemService(ClipboardManager::class.java)
                    ?.setPrimaryClip(ClipData.newPlainText("逐曜拍摄计划", "$title\n$info"))
                Toast.makeText(context,"已复制", Toast.LENGTH_SHORT).show()
            }
            .setNegativeButton("关闭", null)
            .setPositiveButton("取景框预览") { _, _ -> preview(item) }
            .show()
    }

    private inner class Events : BaseAdapter() {
        var items: List<Passage> = emptyList()
        override fun getCount() = items.size
        override fun getItem(position: Int) = items[position]
        override fun getItemId(position: Int) = position.toLong()
        override fun getView(position: Int, convertView: View?, parent: ViewGroup): View {
            val card = convertView as? Card ?: Card(parent.context)
            card.bind(getItem(position))
            return card
        }
    }

    private inner class Card(c: Context) : LinearLayout(c) {
        private val disk = DiskView(c)
        private val time = c.label("", 17, WHITE, true)
        private val state = c.label("", 14)
        private val offset = c.label("", 12, SOFT)
        init {
            gravity = Gravity.CENTER_VERTICAL
            background = c.box(PANEL,18,BORDER)
            pad(16,15)
            put(disk, c.dp(34), c.dp(34))
            put(c.stack().apply {
                put(time)
                put(state, top = 6)
                put(offset, top = 5)
            }, 0, WRAP, 1f, left = 14)
            put(c.label("›", 22, SOFT), WRAP, left = 4)
        }

        fun bind(p: Passage) {
            disk.event = p
            time.text = plan.format(p.timeMs, "yyyy.MM.dd  E  HH:mm:ss")
            val solar = p.body == TargetBody.SUN
            state.setTextColor(if (solar) AMBER else ICE)
            state.text = if (solar) "太阳  ·  同期${p.moonInfo}" else "月亮  ·  ${p.moonInfo}  ·  ${p.light()}"
            offset.text = "偏差 ${p.errorDeg.dec(3)}°    方位 ${p.position.az.deg()}    仰角 ${p.position.alt.deg()}"
        }
    }
}
