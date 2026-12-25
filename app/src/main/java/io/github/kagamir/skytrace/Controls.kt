package io.github.kagamir.skytrace

import android.app.AlertDialog
import android.content.Context
import android.content.Intent
import android.graphics.Paint
import android.net.Uri
import android.provider.Settings
import android.text.InputType
import android.view.View
import android.widget.*
import androidx.core.view.isEmpty

/** Input is WGS84 latitude/longitude, matching LocationManager's native coordinate system. */
internal class Controls(private val activity: MainActivity) {
    private fun Context.field(hintText: String, initial: String?): EditText =
        EditText(this).apply {
            setSingleLine()
            hint = hintText
            inputType = InputType.TYPE_CLASS_NUMBER or InputType.TYPE_NUMBER_FLAG_DECIMAL or
                InputType.TYPE_NUMBER_FLAG_SIGNED
            setText(initial ?: "")
            setSelectAllOnFocus(true)
            setTextColor(WHITE)
            setHintTextColor(SOFT)
            textSize = 16f
        }

    private fun EditText.value(range: ClosedFloatingPointRange<Double>): Double? {
        val number = text.toString().trim().replace(',', '.').toDoubleOrNull()
        if (number != null && number in range) return number
        error = "范围 ${range.start} 至 ${range.endInclusive}"
        requestFocus()
        return null
    }

    private fun form(title: String, fields: View, positive: String, alternate: String, other: () -> Unit, submit: () -> Boolean) {
        val d = AlertDialog.Builder(activity)
            .setTitle(title)
            .setView(ScrollView(activity).apply { addView(fields) })
            .setNegativeButton("取消", null)
            .setNeutralButton(alternate) { _, _ -> other() }
            .setPositiveButton(positive, null)
            .show()
        d.getButton(AlertDialog.BUTTON_POSITIVE).setOnClickListener { if (submit()) d.dismiss() }
    }

    fun manual(site: Site?, aim: Aim?, useGps: () -> Unit, apply: (Site, Aim?) -> Unit) = with(activity) {
        val lat = field("纬度（北正南负）", site?.lat?.dec(6))
        val lon = field("经度（东正西负）", site?.lon?.dec(6))
        val height = field("高度（米）", site?.height?.dec(1) ?: "0")
        val az = field("方位角 0–360°", aim?.az?.dec(3))
        val alt = field("仰角（−90° 至 +90°）", aim?.alt?.dec(3))
        val body = stack().apply {
            pad(24, 8)
            put(label("拍摄机位  ·  WGS84", 13, AMBER, true))
            put(lat); put(lon); put(height)
            put(label("目标  ·  从真北顺时针计量", 13, AMBER, true), top = 12)
            put(az); put(alt)
            put(label("清空两个角度即可用相机瞄准。机位和手动角度仅在本次使用中保留。", 13, SOFT), top = 8)
        }
        form("机位与目标", body, "应用", "使用 GPS", useGps) {
            val position = Site(
                lat.value(-90.0..90.0) ?: return@form false,
                lon.value(-180.0..180.0) ?: return@form false,
                height.value(-500.0..9000.0) ?: return@form false
            )
            val direction = if (az.text.isBlank() && alt.text.isBlank()) null else Aim(
                (az.value(0.0..360.0) ?: return@form false) % 360,
                alt.value(ALTITUDE_RANGE) ?: return@form false
            )
            apply(position, direction)
            true
        }
    }

    fun calibrate(raw: Aim?, azOffset: Double, altOffset: Double, apply: (Double, Double) -> Unit) = with(activity) {
        val az = field("方位修正量（°）", azOffset.dec(2))
        val alt = field("仰角修正量（°）", altOffset.dec(2))
        val body = stack().apply {
            pad(24, 8)
            put(label("先远离金属和磁性保护壳，将手机在空中缓慢绕 8 字。用已知方向的地标核对中心准星。", 14, SOFT))
            raw?.let { put(label("原始真北方位 ${it.az.deg()} · 仰角 ${it.alt.deg()}", 14, ICE), top = 12) }
            put(label("修正量 = 已知角度 − 原始读数", 14, AMBER), top = 12)
            put(label("方位修正（°）", 13, SOFT), top = 8)
            put(az)
            put(label("仰角修正（°）", 13, SOFT), top = 8)
            put(alt)
            put(label("仅修正本次实景读数，手动输入的目标角度不受影响。", 13, SOFT), top = 8)
        }
        form("校准准星", body, "应用", "归零", { apply(0.0, 0.0) }) {
            val x = az.value(-180.0..180.0) ?: return@form false
            val y = alt.value(-45.0..45.0) ?: return@form false
            apply(x, y)
            true
        }
    }

    fun help() = with(activity) {
        val body = stack().apply {
            pad(24, 8)
            put(label("01　站在实际拍摄位置", 16, AMBER, true))
            put(label("允许相机和精确定位，在室外等待卫星定位。左下角定位图标的光弧转动时表示正在搜星。轻点图标可手动输入机位和角度，长按可查看定位状态和精度。", 14, WHITE), top = 6)
            put(label("点取景框左侧的倍率切换后摄。金色为当前选择，1× 为主摄。标有「变焦」的选项由系统控制，可能使用数字裁剪。", 14, ICE), top = 6)
            put(label("02　对准想要的日月中心", 16, AMBER, true), top = 16)
            put(label("浅蓝虚线表示仰角 0°，右侧的「地平线」随它上下移动。在山顶俯拍时，可直接瞄准虚线下方或手动输入负仰角。", 14, ICE), top = 6)
            put(label("顶部罗盘的固定游标显示方位角。「磁」表示磁北，定位后改用真北。底部方位和仰角每半秒更新一次。日月移出画面时，沿边缘箭头转动手机即可找到方向。", 14, ICE), top = 6)
            put(label("向左拖动时间轴可预览稍后的日月位置，向右拖动可回看。预览时点时间轴上方的「回到现在」恢复实时显示。搜索始终从点击搜索的实际时刻开始。", 14, ICE), top = 6)
            put(label("将中央圆点放到塔尖上方，保持稳定。点击搜索会锁定当时的机位与方向。请勿直接对准太阳。", 14), top = 6)
            put(label("03　选择允许偏差", 16, AMBER, true), top = 16)
            put(label("点「半径」拖动滑块，可在 0.1° 到 20° 之间调整。白圈随设置和镜头倍率改变，日月中心进入圈内即符合搜索条件。用 − 和 + 每次微调 0.05°，点「完成」保留设置。", 14), top = 6)
            put(label("0.25° 约等于月亮的视半径。手机罗盘可能偏差数度，可以先扩大搜索范围，再用已知地标校正。", 14, ICE), top = 6)
            put(label("04　挑选拍摄时间", 16, AMBER, true), top = 16)
            put(label("最多搜索未来十年。先显示第一年，上滑到列表末尾自动加载下一年。筛选按钮上的数字只统计已加载的结果。", 14), top = 6)
            put(label("点开结果，选「取景框预览」，即可查看日月在搜索机位、最接近准星时刻的位置。可继续拖动时间轴，点「回到现在」恢复原来的定位方式。", 14, ICE), top = 6)
            put(label("点「返回搜索结果」或按系统返回键，会回到刚才浏览的位置，保留筛选条件和已加载的结果。", 14, ICE), top = 6)
            put(label("结果包含负仰角和白天的月亮。月相图展示盈亏，实际倾角随时间和地点变化。标记和结果未考虑地球、地形或建筑遮挡，请现场确认能否看到。", 14), top = 6)
            put(label("机上计算，无网络权限。相机画面不保存。", 13, ICE), top = 16)
            put(control("开源许可证") { showLicenses() }.apply {
                background = null
                pad(0)
                minHeight = dp(48)
                setTextColor(AMBER)
                paintFlags = paintFlags or Paint.UNDERLINE_TEXT_FLAG
            }, WRAP, top = 4)
        }
        AlertDialog.Builder(this).setTitle("逐曜  ·  使用说明")
            .setView(ScrollView(this).apply { addView(body) })
            .setNeutralButton("权限设置") { _, _ ->
                startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName")))
            }.setPositiveButton("明白了", null).show()
    }

    private fun showLicenses() = with(activity) {
        val body = stack().apply {
            pad(24, 8)
            fun section(projects: String, file: String) {
                put(label(projects, 15, AMBER, true), top = if (isEmpty()) 0 else 22)
                val license = assets.open(file).bufferedReader().use { it.readText().trim() }
                put(label(license, 13, WHITE).apply {
                    setTextIsSelectable(true)
                    setLineSpacing(0f, 1.1f)
                }, top = 6)
            }
            section("Astronomy Engine", "astronomy-license.txt")
            section("libyuv（CameraX）", "libyuv-license.txt")
            section(
                "AndroidX（含 Activity KTX、CameraX）\nKotlin 标准库、kotlinx.coroutines\n" +
                    "JetBrains Annotations\nGuava ListenableFuture\nAuto Value Annotations",
                "apache-license.txt"
            )
        }
        AlertDialog.Builder(this).setTitle("开源许可证")
            .setView(ScrollView(this).apply { addView(body) })
            .setPositiveButton("关闭", null).show()
    }
}
